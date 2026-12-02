package app.resetwatch;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;
import static app.resetwatch.ResetFeed.*;

/** One serialized background owner of polling, durable receipts and notification policy. */
public final class ResetWatch implements AutoCloseable {
    public record Status(boolean loaded, boolean enabled, boolean busy, Instant checkedAt,
                         Instant nextCheck, String message, Notice latest) { }
    private record State(boolean enabled, boolean seeded, List<String> seen, Instant checkedAt, Notice latest) { }
    private final Path path;
    private final Source source;
    private final Clock clock;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(task -> {
        var thread = new Thread(task, "closure-reset-watch"); thread.setDaemon(true); return thread;
    });
    private final CopyOnWriteArrayList<Consumer<Status>> listeners = new CopyOnWriteArrayList<>();
    private final AtomicBoolean started = new AtomicBoolean(), closed = new AtomicBoolean(), enabledGate = new AtomicBoolean(true);
    private final Set<CompletableFuture<?>> operations = ConcurrentHashMap.newKeySet();
    private final AtomicLong controls = new AtomicLong();
    private volatile Consumer<Notice> notification = notice -> {};
    private volatile Status status = new Status(false, false, false, null, null, "正在读取提醒设置…", null);
    private State state;
    private ScheduledFuture<?> timer;
    private Instant lastAttempt = Instant.EPOCH, notBefore = Instant.EPOCH;
    private int failures;

    public static ResetWatch userDefault() {
        var feed = new ResetFeed();
        return new ResetWatch(Path.of(System.getProperty("user.home"), ".closure", "reset-watch.properties"), feed::fetch, Clock.systemUTC(), feed);
    }
    private final AutoCloseable connection;
    public ResetWatch(Path path, Source source, Clock clock) { this(path, source, clock, () -> {}); }
    private ResetWatch(Path path, Source source, Clock clock, AutoCloseable connection) {
        this.path = path.toAbsolutePath(); this.source = Objects.requireNonNull(source); this.clock = Objects.requireNonNull(clock); this.connection = connection;
    }
    public Status status() { return status; }
    public boolean enabled() { return !closed.get() && status.loaded() && enabledGate.get(); }
    public void onNotice(Consumer<Notice> listener) { notification = Objects.requireNonNull(listener); }
    public Runnable subscribe(Consumer<Status> listener) {
        listeners.add(listener); listener.accept(status); return () -> listeners.remove(listener);
    }
    public void start() {
        if (!closed.get() && started.compareAndSet(false, true)) submit(() -> {
            try { load(); if (enabledGate.get()) poll(); }
            catch (Exception error) { publish(false, false, null, "提醒设置读取失败，未开始监控；可在设置中重试。"); }
            return status;
        });
    }
    public CompletableFuture<Status> setEnabled(boolean enabled) {
        long revision = controls.incrementAndGet(); enabledGate.set(enabled);
        return submit(() -> {
            try {
                load();
                if (revision != controls.get()) throw new CancellationException();
                State next = new State(enabled, enabled && !state.enabled ? false : state.seeded, state.seen, state.checkedAt, state.latest);
                save(next); state = next;
                if (timer != null) timer.cancel(false);
                publish(enabled, false, null, enabled ? "监控已开启，每 5 分钟检查一次。" : "监控已暂停。");
                if (enabled) schedule(Duration.ZERO);
                return status;
            } catch (IOException error) {
                enabledGate.set(state != null && state.enabled);
                publish(enabledGate.get(), false, null, "提醒设置未能保存，请检查本机数据目录后重试。");
                throw error;
            }
        });
    }
    public CompletableFuture<Status> checkNow() {
        return submit(() -> { load(); return poll(true); });
    }
    private void load() throws IOException {
        if (state != null) return;
        state = read();
        if (controls.get() == 0) enabledGate.set(state.enabled);
        publish(enabledGate.get(), false, null, state.enabled ? "监控已开启，等待检查。" : "监控已暂停。");
    }
    private Status poll() { return poll(false); }
    private Status poll(boolean manual) {
        if (closed.get() || (!manual && !enabledGate.get())) return status;
        Instant now = clock.instant();
        Instant allowed = notBefore.isAfter(lastAttempt.plusSeconds(60)) ? notBefore : lastAttempt.plusSeconds(60);
        if (now.isBefore(allowed)) {
            schedule(Duration.between(now, allowed));
            publish(enabledGate.get(), false, enabledGate.get() ? allowed : null, "刚检查过或消息源要求等待，稍后再检查；不会重复请求或播报。");
            return status;
        }
        long revision = controls.get(); lastAttempt = now; notBefore = now.plusSeconds(60);
        publish(enabledGate.get(), true, null, "正在检查 Tibo 的额度消息…");
        Duration nextDelay = Duration.ofMinutes(5);
        try {
            save(state); // Persist the request fence before touching the public server.
            Snapshot snapshot = source.fetch(); now = clock.instant();
            if (closed.get() || (!manual && !enabledGate.get()) || revision != controls.get()) return status;
            if (snapshot.fetchedAt().isBefore(now.minus(Duration.ofMinutes(15))) || snapshot.fetchedAt().isAfter(now.plusSeconds(300)))
                throw new IOException("消息源数据已过期。");
            LinkedHashSet<String> receipts = new LinkedHashSet<>(state.seen);
            Notice alert = null, latest = state.latest;
            for (Notice notice : snapshot.notices().stream().sorted(Comparator.comparing(Notice::at)).toList()) {
                if (notice.at().isAfter(now.plusSeconds(300))) continue;
                if (latest == null || notice.at().compareTo(latest.at()) >= 0) latest = notice;
                boolean unseen = receipts.add(notice.key());
                if (unseen && state.seeded && !notice.at().isBefore(now.minus(Duration.ofHours(24)))) alert = notice;
            }
            while (receipts.size() > 512) receipts.remove(receipts.iterator().next());
            State next = new State(state.enabled, true, List.copyOf(receipts), now, latest);
            save(next); state = next; failures = 0;
            publish(enabledGate.get(), false, enabledGate.get() ? now.plus(nextDelay) : null,
                    enabledGate.get() ? "检查完成，后续新消息会提醒。" : "检查完成，自动监控仍暂停。");
            if (alert != null && !closed.get() && enabledGate.get() && revision == controls.get()) {
                try { notification.accept(alert); }
                catch (RuntimeException error) { publish(true, false, now.plus(nextDelay), "新消息已记录，请在提醒设置中查看。"); }
            }
        } catch (Exception error) {
            if (closed.get() || (!manual && !enabledGate.get()) || revision != controls.get()) return status;
            failures = Math.min(5, failures + 1);
            nextDelay = Duration.ofMinutes(Math.min(60, 5L << (failures - 1)));
            if (error instanceof FeedException limited && limited.retryAfter.compareTo(nextDelay) > 0) nextDelay = limited.retryAfter;
            notBefore = clock.instant().plus(nextDelay);
            try { save(state); } catch (IOException ignored) { /* No receipts were acknowledged. */ }
            publish(enabledGate.get(), false, enabledGate.get() ? notBefore : null,
                    enabledGate.get() ? "检查未成功，已延后重试；保留上次记录，不会把断网当作重置。" : "检查未成功，自动监控仍暂停；稍后可再次手动检查。");
        }
        if (!closed.get() && enabledGate.get() && revision == controls.get()) schedule(nextDelay);
        return status;
    }
    private void schedule(Duration delay) {
        if (closed.get() || !enabledGate.get()) return;
        if (timer != null) timer.cancel(false);
        try { timer = worker.schedule(() -> { poll(false); }, Math.max(0, delay.toMillis()), TimeUnit.MILLISECONDS); }
        catch (RejectedExecutionException ignored) { /* Application disposal won the scheduling race. */ }
    }
    private void publish(boolean enabled, boolean busy, Instant next, String message) {
        if (closed.get()) return;
        status = new Status(state != null, enabled, busy, state == null ? null : state.checkedAt, next, message, state == null ? null : state.latest);
        for (var listener : listeners) try { listener.accept(status); } catch (RuntimeException ignored) { }
    }
    private <T> CompletableFuture<T> submit(Callable<T> action) {
        var result = new CompletableFuture<T>();
        operations.add(result); result.whenComplete((value, error) -> operations.remove(result));
        if (closed.get()) { result.cancel(false); return result; }
        try { worker.execute(() -> {
            if (closed.get()) { result.cancel(false); return; }
            try { result.complete(action.call()); } catch (Exception error) { result.completeExceptionally(error); }
        }); } catch (RejectedExecutionException error) { result.cancel(false); }
        return result;
    }
    private State read() throws IOException {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return new State(true, false, List.of(), null, null);
        if (Files.isSymbolicLink(path) || Files.size(path) > 131072) throw new IOException("无效提醒记录。");
        var properties = new Properties();
        try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) { properties.load(reader); }
        try {
            if (!"1".equals(properties.getProperty("version"))) throw new IllegalArgumentException();
            if (properties.containsKey("attempt")) lastAttempt = Instant.parse(properties.getProperty("attempt"));
            if (properties.containsKey("allowed")) notBefore = Instant.parse(properties.getProperty("allowed"));
            if (lastAttempt.isAfter(clock.instant().plusSeconds(300)) || notBefore.isAfter(clock.instant().plusSeconds(86700))) throw new IllegalArgumentException();
            boolean enabled = bool(properties, "enabled"), seeded = bool(properties, "seeded");
            int count = Integer.parseInt(properties.getProperty("seen.count"));
            if (count < 0 || count > 512) throw new IllegalArgumentException();
            List<String> seen = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                String key = properties.getProperty("seen." + i);
                if (key == null || !key.matches("[A-Za-z0-9._:-]{1,150}")) throw new IllegalArgumentException();
                seen.add(key);
            }
            Instant checked = properties.containsKey("checked") ? Instant.parse(properties.getProperty("checked")) : null;
            Notice latest = properties.containsKey("last.id") ? new Notice(properties.getProperty("last.id"), Kind.valueOf(properties.getProperty("last.kind")),
                    Instant.parse(properties.getProperty("last.at")), properties.getProperty("last.summary"), java.net.URI.create(properties.getProperty("last.url"))) : null;
            return new State(enabled, seeded, List.copyOf(seen), checked, latest);
        } catch (RuntimeException error) { throw new IOException("提醒记录格式无法识别，原文件已保留。"); }
    }
    private static boolean bool(Properties values, String key) {
        String value = values.getProperty(key);
        if (!Set.of("true", "false").contains(Objects.toString(value, ""))) throw new IllegalArgumentException();
        return Boolean.parseBoolean(value);
    }
    private void save(State next) throws IOException {
        var values = new Properties(); values.setProperty("version", "1"); values.setProperty("enabled", "" + next.enabled); values.setProperty("seeded", "" + next.seeded);
        values.setProperty("attempt", lastAttempt.toString()); values.setProperty("allowed", notBefore.toString());
        values.setProperty("seen.count", "" + next.seen.size());
        for (int i = 0; i < next.seen.size(); i++) values.setProperty("seen." + i, next.seen.get(i));
        if (next.checkedAt != null) values.setProperty("checked", next.checkedAt.toString());
        if (next.latest != null) {
            values.setProperty("last.id", next.latest.id()); values.setProperty("last.kind", next.latest.kind().name());
            values.setProperty("last.at", next.latest.at().toString()); values.setProperty("last.summary", next.latest.summary()); values.setProperty("last.url", next.latest.url().toString());
        }
        Path parent = path.getParent(); boolean created = !Files.exists(parent, LinkOption.NOFOLLOW_LINKS);
        Files.createDirectories(parent);
        if (!Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path)) throw new IOException("提醒数据目录不可用。");
        if (created && parent.getFileSystem().supportedFileAttributeViews().contains("posix")) Files.setPosixFilePermissions(parent, PosixFilePermissions.fromString("rwx------"));
        Path temporary = Files.createTempFile(parent, ".reset-watch-", ".tmp");
        try {
            if (parent.getFileSystem().supportedFileAttributeViews().contains("posix")) Files.setPosixFilePermissions(temporary, PosixFilePermissions.fromString("rw-------"));
            try (var writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) { values.store(writer, "Closure public reset reminders; no credentials"); }
            Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temporary); }
    }
    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        enabledGate.set(false); controls.incrementAndGet(); worker.shutdownNow();
        for (var operation : operations) operation.cancel(false);
        listeners.clear(); notification = notice -> {};
        try { connection.close(); } catch (Exception ignored) { }
    }
}
