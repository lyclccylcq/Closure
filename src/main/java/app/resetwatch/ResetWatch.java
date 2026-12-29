package app.resetwatch;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import static app.resetwatch.ResetFeed.*;

/** One serialized background owner of polling, durable receipts and notification policy. */
public final class ResetWatch implements AutoCloseable {
    public record Status(boolean loaded, boolean enabled, boolean busy, Instant checkedAt,
                         Instant nextCheck, String message, Notice latest, List<Notice> recent) {
        public Status(boolean loaded, boolean enabled, boolean busy, Instant checkedAt, Instant nextCheck, String message, Notice latest) {
            this(loaded, enabled, busy, checkedAt, nextCheck, message, latest, List.of());
        }
    }
    public record ManualReport(Status status, String text, Notice notice) { }
    private record State(boolean enabled, boolean seeded, List<String> seen, Instant checkedAt, Notice latest, Notice history,
                         List<Notice> recent) { }
    private final Path path;
    private final Source source;
    private final Clock clock;
    private enum Cause { STARTUP, PERIODIC, MANUAL, REPORT, ENABLE }
    private static final Duration INTERVAL = Duration.ofHours(12);
    private final ScheduledExecutorService worker;
    private final CopyOnWriteArrayList<Consumer<Status>> listeners = new CopyOnWriteArrayList<>();
    private final AtomicBoolean started = new AtomicBoolean(), closed = new AtomicBoolean(), enabledGate = new AtomicBoolean(true);
    private final Set<CompletableFuture<?>> operations = ConcurrentHashMap.newKeySet();
    private final AtomicLong controls = new AtomicLong();
    private volatile Consumer<List<Notice>> notification = items -> {};
    private volatile Status status = new Status(false, false, false, null, null, "正在读取提醒设置…", null);
    private State state;
    private ScheduledFuture<?> timer;
    private Instant lastAttempt = Instant.EPOCH, notBefore = Instant.EPOCH;
    private Instant automaticDue;
    private final CompletableFuture<Void> startupChecked = new CompletableFuture<>();

    public static ResetWatch userDefault() {
        var feed = new ResetFeed();
        return new ResetWatch(Path.of(System.getProperty("user.home"), ".closure", "reset-watch.properties"), feed::fetch, Clock.systemUTC(), feed);
    }
    private final AutoCloseable connection;
    public ResetWatch(Path path, Source source, Clock clock) { this(path, source, clock, () -> {}); }
    private ResetWatch(Path path, Source source, Clock clock, AutoCloseable connection) {
        this(path, source, clock, connection, Executors.newSingleThreadScheduledExecutor(task -> {
            var thread = new Thread(task, "closure-reset-watch"); thread.setDaemon(true); return thread;
        }));
    }
    ResetWatch(Path path, Source source, Clock clock, ScheduledExecutorService worker) { this(path, source, clock, () -> {}, worker); }
    private ResetWatch(Path path, Source source, Clock clock, AutoCloseable connection, ScheduledExecutorService worker) {
        this.worker = Objects.requireNonNull(worker);
        this.path = path.toAbsolutePath(); this.source = Objects.requireNonNull(source); this.clock = Objects.requireNonNull(clock); this.connection = connection;
    }
    public Clock displayClock() { return clock.withZone(ZoneId.systemDefault()); }
    public Status status() { return status; }
    public boolean enabled() { return !closed.get() && status.loaded() && enabledGate.get(); }
    /** A withdrawn forecast or an off/on toggle must invalidate its old question permanently. */
    public BooleanSupplier ticket(List<Notice> notices) {
        long revision = controls.get();
        var items = List.copyOf(notices);
        var checked = status.checkedAt();
        return () -> enabled() && revision == controls.get() && Objects.equals(checked, status.checkedAt())
                && status.recent().containsAll(items)
                && items.stream().allMatch(n -> n.resetAt() == null || n.pendingAt(clock.instant()));
    }
    public void onNotice(Consumer<Notice> listener) { onDigest(items -> listener.accept(items.getFirst())); }
    public void onDigest(Consumer<List<Notice>> listener) { notification = Objects.requireNonNull(listener); }
    public Runnable subscribe(Consumer<Status> listener) {
        listeners.add(listener); listener.accept(status); return () -> listeners.remove(listener);
    }
    /** Completes after the initial check submits any eligible news for approval. */
    public CompletableFuture<Void> start() {
        if (!closed.get() && started.compareAndSet(false, true)) submit(() -> {
            try { load(); if (enabledGate.get()) poll(Cause.STARTUP); else startupChecked.complete(null); }
            catch (Exception error) { startupChecked.complete(null); publish(false, false, null, "提醒设置读取失败，未开始监控；可在设置中重试。"); }
            return status;
        });
        return startupChecked.copy();
    }
    public CompletableFuture<Status> setEnabled(boolean enabled) {
        long revision = controls.incrementAndGet(); enabledGate.set(enabled);
        return submit(() -> {
            try {
                load();
                if (revision != controls.get()) throw new CancellationException();
                State next = new State(enabled, enabled && !state.enabled ? false : state.seeded, state.seen, state.checkedAt, state.latest, state.history, state.recent);
                save(next); state = next;
                if (timer != null) timer.cancel(false);
                automaticDue = null;
                startupChecked.complete(null);
                publish(enabled, false, null, enabled ? "监控已开启，每 12 小时检查一次。" : "监控已暂停。");
                if (enabled) schedule(Duration.ZERO, Cause.ENABLE);
                return status;
            } catch (IOException error) {
                enabledGate.set(state != null && state.enabled);
                publish(enabledGate.get(), false, null, "提醒设置未能保存，请检查本机数据目录后重试。");
                throw error;
            }
        });
    }
    public CompletableFuture<Status> checkNow() {
        return submit(() -> { load(); return poll(Cause.MANUAL); });
    }
    /** Explicit user reporting; automatic checks keep their existing silence/deduplication policy. */
    public CompletableFuture<ManualReport> checkAndReport() {
        return submit(() -> {
            load(); State before = state; Instant attempt = lastAttempt;
            poll(Cause.REPORT);
            if (closed.get()) throw new CancellationException();
            boolean refreshed = state != before;
            var recent = visible();
            var fresh = recent.stream().filter(n -> !before.seen.contains(n.key()) && fresh(n, clock.instant())).toList();
            ResetMessages.State result;
            if (!refreshed && !lastAttempt.equals(attempt)) result = ResetMessages.State.FAILED;
            else if (!refreshed) result = ResetMessages.State.CACHED;
            else result = fresh.isEmpty() ? ResetMessages.State.UNCHANGED : ResetMessages.State.NEW;
            var items = result == ResetMessages.State.NEW ? fresh : recent;
            if (!items.isEmpty())
                return new ManualReport(status, ResetMessages.digest(items, displayClock(), result), items.getFirst());
            Notice past = state.history != null && state.history.kind() == Kind.PREVIEW ? state.history : null;
            return new ManualReport(status, ResetMessages.manual(past, displayClock(), result, false), past);
        });
    }
    private List<Notice> visible() {
        return state == null ? List.of() : TiboDigest.recent(state.recent, clock.instant());
    }
    private static boolean fresh(Notice item, Instant now) {
        return !item.at().isBefore(now.minus(Duration.ofHours(24))) || item.pendingAt(now);
    }
    private void load() throws IOException {
        if (state != null) return;
        state = read();
        if (controls.get() == 0) enabledGate.set(state.enabled);
        publish(enabledGate.get(), false, null, state.enabled ? "监控已开启，等待检查。" : "监控已暂停。");
    }
    private Status poll(Cause cause) {
        boolean manual = cause == Cause.MANUAL || cause == Cause.REPORT;
        if (closed.get() || (!manual && !enabledGate.get())) return status;
        Instant now = clock.instant();
        Instant allowed = notBefore.isAfter(lastAttempt.plusSeconds(60)) ? notBefore : lastAttempt.plusSeconds(60);
        if (now.isBefore(allowed)) {
            if (!manual) schedule(Duration.between(now, allowed), cause);
            // Wait through a quick restart, but never hold another service for a prolonged rate limit.
            if (cause == Cause.STARTUP && allowed.isAfter(now.plusSeconds(60))) startupChecked.complete(null);
            publish(enabledGate.get(), false, nextAutomatic(), cause == Cause.REPORT
                    ? "刚检查过或消息源要求等待，本次使用已保存的记录通报。"
                    : "刚检查过或消息源要求等待，稍后再检查；不会重复请求或播报。");
            return status;
        }
        long revision = controls.get(); lastAttempt = now; notBefore = now.plusSeconds(60);
        publish(enabledGate.get(), true, nextAutomatic(), "正在检查额度重置消息…");
        Duration nextDelay = INTERVAL;
        try {
            save(state); // Persist the request fence before touching the public server.
            Snapshot snapshot = source.fetch(); now = clock.instant();
            if (closed.get() || (!manual && !enabledGate.get()) || revision != controls.get()) return status;
            if (snapshot.fetchedAt().isBefore(now.minus(Duration.ofMinutes(15))) || snapshot.fetchedAt().isAfter(now.plusSeconds(300)))
                throw new IOException("消息源数据已过期。");
            if (snapshot.retryAfter() != null) notBefore = now.plus(snapshot.retryAfter());
            LinkedHashSet<String> receipts = new LinkedHashSet<>(state.seen);
            List<Notice> recent = TiboDigest.recent(snapshot.notices(), now);
            var alerts = new ArrayList<Notice>();
            for (Notice notice : recent) {
                boolean unseen = !receipts.contains(notice.key());
                if (unseen && fresh(notice, now) && (cause == Cause.STARTUP || state.seeded)
                        || cause == Cause.STARTUP && notice.pendingAt(now)) alerts.add(notice);
            }
            // Keep the newest receipts if the feed contains a long historical archive.
            for (Notice notice : recent.reversed()) {
                receipts.remove(notice.key());
                receipts.add(notice.key());
            }
            while (receipts.size() > 512) receipts.remove(receipts.iterator().next());
            Notice latest = recent.isEmpty() ? null : recent.getFirst();
            State next = new State(state.enabled, true, List.copyOf(receipts), now, latest,
                    latest != null ? latest : state.history, recent);
            save(next); state = next;
            if (!manual) schedule(nextDelay, Cause.PERIODIC);
            publish(enabledGate.get(), false, nextAutomatic(), !snapshot.warning().isBlank() ? snapshot.warning()
                    : enabledGate.get() ? "检查完成，后续每 12 小时检查一次。" : "检查完成，自动监控仍暂停。");
            if (cause != Cause.REPORT && !alerts.isEmpty() && !closed.get() && enabledGate.get() && revision == controls.get()) {
                try { notification.accept(List.copyOf(alerts)); }
                catch (RuntimeException error) { publish(true, false, nextAutomatic(), "新消息已记录，请在额度重置中查看。"); }
            }
        } catch (Exception error) {
            if (closed.get() || (!manual && !enabledGate.get()) || revision != controls.get()) return status;
            if (error instanceof FeedException limited && limited.retryAfter != null) notBefore = clock.instant().plus(limited.retryAfter);
            if (notBefore.isAfter(clock.instant().plus(nextDelay))) nextDelay = Duration.between(clock.instant(), notBefore);
            try { save(state); } catch (IOException ignored) { /* No receipts were acknowledged. */ }
            if (!manual) schedule(nextDelay, Cause.PERIODIC);
            publish(enabledGate.get(), false, nextAutomatic(), enabledGate.get()
                    ? "检查失败，保留上次记录。下次自动检查在 12 小时后或限流结束后。"
                    : "检查失败，保留上次记录。自动监控仍暂停。");
        } finally {
            if (cause == Cause.STARTUP) startupChecked.complete(null);
        }
        return status;
    }
    private Instant nextAutomatic() {
        if (!enabledGate.get() || automaticDue == null) return null;
        return notBefore.isAfter(automaticDue) ? notBefore : automaticDue;
    }
    private void schedule(Duration delay, Cause cause) {
        if (closed.get() || !enabledGate.get()) return;
        if (timer != null) timer.cancel(false);
        automaticDue = clock.instant().plus(delay);
        try { timer = worker.schedule(() -> { poll(cause); }, Math.max(0, delay.toMillis()), TimeUnit.MILLISECONDS); }
        catch (RejectedExecutionException ignored) { /* Application disposal won the scheduling race. */ }
    }
    private void publish(boolean enabled, boolean busy, Instant next, String message) {
        if (closed.get()) return;
        status = new Status(state != null, enabled, busy, state == null ? null : state.checkedAt, next, message, state == null ? null : state.latest, visible());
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
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return new State(true, false, List.of(), null, null, null, List.of());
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
            Notice latest = readNotice(properties, "last."), history = readNotice(properties, "history.");
            List<Notice> records = new ArrayList<>();
            if (properties.containsKey("digest.count")) {
                int size = Integer.parseInt(properties.getProperty("digest.count"));
                if (size < 0 || size > TiboDigest.CAPACITY) throw new IllegalArgumentException();
                for (int i = 0; i < size; i++) {
                    String prefix = "digest." + i + ".";
                    // Older releases also cached model, engineering and usage posts.
                    if (Set.of("MODEL", "TECH", "USAGE").contains(properties.getProperty(prefix + "kind", ""))) continue;
                    records.add(Objects.requireNonNull(readNotice(properties, prefix)));
                }
            } else if (latest != null) records.add(latest);
            List<Notice> recent = TiboDigest.recent(records, clock.instant());
            latest = recent.isEmpty() ? null : recent.getFirst();
            return new State(enabled, seeded, List.copyOf(seen), checked, latest, history != null ? history : latest, recent);
        } catch (RuntimeException error) { throw new IOException("提醒记录格式无法识别，原文件已保留。"); }
    }
    private static Notice readNotice(Properties values, String prefix) {
        if (Set.of("MODEL", "TECH", "USAGE").contains(values.getProperty(prefix + "kind", ""))) return null;
        return values.containsKey(prefix + "id") ? new Notice(values.getProperty(prefix + "id"), Kind.valueOf(values.getProperty(prefix + "kind")),
                Instant.parse(values.getProperty(prefix + "at")), values.getProperty(prefix + "summary"), java.net.URI.create(values.getProperty(prefix + "url")),
                values.containsKey(prefix + "reset_at") ? Instant.parse(values.getProperty(prefix + "reset_at")) : null,
                Timing.valueOf(values.getProperty(prefix + "timing", Timing.STANDARD.name()))) : null;
    }
    private static void putNotice(Properties values, String prefix, Notice notice) {
        if (notice == null) return;
        values.setProperty(prefix + "id", notice.id()); values.setProperty(prefix + "kind", notice.kind().name());
        values.setProperty(prefix + "at", notice.at().toString()); values.setProperty(prefix + "summary", notice.summary()); values.setProperty(prefix + "url", notice.url().toString());
        if (notice.resetAt() != null) values.setProperty(prefix + "reset_at", notice.resetAt().toString());
        if (notice.timing() != Timing.STANDARD) values.setProperty(prefix + "timing", notice.timing().name());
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
        // Keep the legacy fields readable to reset-only versions of Closure.
        putNotice(values, "last.", next.latest);
        putNotice(values, "history.", next.history);
        values.setProperty("digest.count", "" + next.recent.size());
        for (int i = 0; i < next.recent.size(); i++) putNotice(values, "digest." + i + ".", next.recent.get(i));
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
        enabledGate.set(false); controls.incrementAndGet(); startupChecked.cancel(false); worker.shutdownNow();
        for (var operation : operations) operation.cancel(false);
        listeners.clear(); notification = notice -> {};
        try { connection.close(); } catch (Exception ignored) { }
    }
}
