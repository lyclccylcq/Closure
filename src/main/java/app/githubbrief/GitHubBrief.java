package app.githubbrief;

import app.githubbrief.GitHubFeed.*;
import java.io.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.*;

/** Single writer for the daily receipt, preference and most recent complete edition. */
public final class GitHubBrief implements AutoCloseable {
    @FunctionalInterface public interface Source { Edition fetch() throws IOException; }
    @FunctionalInterface public interface Presenter {
        CompletableFuture<Void> enqueue(String text, BooleanSupplier allowed, boolean automatic);
    }
    public record Status(boolean loaded, boolean enabled, boolean busy, boolean queued, Instant checkedAt,
                         Edition edition, ProjectIntro intro, LocalDate delivered, String message) { }

    private final Path path;
    private final Source source;
    private final Clock clock;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        var thread = new Thread(r, "closure-github-brief"); thread.setDaemon(true); return thread;
    });
    private volatile Status status = new Status(false, true, false, false, null, null, null, null, "正在读取速报设置…");
    private volatile Consumer<Status> listener = ignored -> {};
    private volatile boolean closed, enabled = true;
    private Presenter presenter;
    private final AtomicLong controls = new AtomicLong();
    private LocalDate delivered;
    private Edition edition;
    private ProjectIntro intro;
    private Instant checked;
    private boolean queued;

    public GitHubBrief(Path path, Source source, Clock clock) {
        this.path = path.toAbsolutePath();
        this.source = Objects.requireNonNull(source);
        this.clock = Objects.requireNonNull(clock);
    }
    public static GitHubBrief userDefault() {
        return new GitHubBrief(Path.of(System.getProperty("user.home"), ".closure", "github-brief.properties"),
                new GitHubFeed(), Clock.systemDefaultZone());
    }
    public Status status() { return status; }
    public void onChange(Consumer<Status> listener) { this.listener = listener; listener.accept(status); }
    private LocalDate day() { return LocalDate.now(clock); }
    private boolean current() { return checked != null && day().equals(checked.atZone(clock.getZone()).toLocalDate()); }

    public synchronized void start(BooleanSupplier startupAllowed, Presenter presenter) {
        if (this.presenter != null) return;
        Objects.requireNonNull(startupAllowed);
        this.presenter = Objects.requireNonNull(presenter);
        long revision = controls.get();
        BooleanSupplier allowed = () -> enabled && controls.get() == revision && startupAllowed.getAsBoolean();
        execute(() -> {
            try { read(); }
            catch (IOException | IllegalArgumentException error) {
                enabled = false;
                publish(false, "无法读取速报设置，已暂停启动询问。");
                return;
            }
            if (!enabled || day().equals(delivered)) { idle(); return; }
            if (!allowed.getAsBoolean()) { skipped(); return; }
            if (!current() && !fetch()) return;
            if (!allowed.getAsBoolean()) { skipped(); return; }
            present(true, allowed);
        });
    }
    public void setEnabled(boolean value) {
        if (!value) controls.incrementAndGet();
        execute(() -> {
            boolean old = enabled;
            enabled = value;
            if (!save()) { enabled = old; publish(false, "设置保存失败，已保留原设置。"); return; }
            idle();
        });
    }
    public void refresh() { execute(() -> { if (!queued && fetch()) idle(); }); }
    public void replay() {
        execute(() -> {
            if (queued) return;
            if (!current() && !fetch()) return;
            present(false, () -> true);
        });
    }
    private boolean fetch() {
        publish(true, "正在获取 GitHub 热点…");
        try {
            var next = Objects.requireNonNull(source.fetch());
            if (closed) return false;
            edition = next;
            intro = next.introduction().orElse(null);
            checked = clock.instant();
            save();
            return true;
        } catch (IOException | RuntimeException error) {
            publish(false, edition == null ? "暂时无法获取完整榜单，请稍后刷新。" : "更新失败，正在显示上次保存的速报。");
            return false;
        }
    }
    private void skipped() {
        queued = false;
        publish(false, "已跳过这次简介，仍可手动播报。");
    }
    private void present(boolean automatic, BooleanSupplier allowed) {
        if (intro == null || !current()) { idle(); return; }
        queued = true;
        publish(false, automatic ? "项目简介已准备好，确认后播报。" : "正在播报项目简介…");
        LocalDate date = checked.atZone(clock.getZone()).toLocalDate();
        try {
            presenter.enqueue(intro.speech(), () -> !closed && day().equals(date) && allowed.getAsBoolean(), automatic)
                    .whenComplete((ok, error) -> execute(() -> {
                        queued = false;
                        if (automatic && (error instanceof CancellationException || !allowed.getAsBoolean())) {
                            skipped(); return;
                        }
                        if (error == null && automatic) {
                            delivered = date;
                            if (!save()) { publish(false, "无法保存播报记录，重启后可能再次询问。"); return; }
                        }
                        if (error == null || error instanceof CancellationException) idle();
                        else publish(false, "语音未播出，可检查语音设置后重播。");
                    }));
        } catch (RuntimeException error) {
            queued = false;
            publish(false, "语音未播出，可稍后重试。");
        }
    }
    private void idle() {
        publish(false, current() && intro == null ? "这期项目的用途还不够明确，暂不播报。可查看原文或刷新。"
                : !enabled ? "启动询问已关闭，仍可手动查看和播报。"
                : queued ? "项目简介已准备好，确认后播报。"
                : day().equals(delivered) ? "今天已介绍过项目，重启不会再询问。"
                : "每天启动时准备一份简介，先询问再播报。");
    }
    private void publish(boolean busy, String message) {
        status = new Status(true, enabled, busy, queued, checked, edition, intro, delivered, message);
        if (!closed) listener.accept(status);
    }
    private void execute(Runnable task) {
        if (closed) return;
        try { worker.execute(() -> { if (!closed) task.run(); }); }
        catch (RejectedExecutionException ignored) { /* Closed during submission. */ }
    }
    private void read() throws IOException {
        if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return;
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > 32768) throw new IOException();
        var data = new Properties();
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) { data.load(input); }
        enabled = Boolean.parseBoolean(data.getProperty("enabled", "true"));
        try {
            if (data.containsKey("delivered")) delivered = LocalDate.parse(data.getProperty("delivered"));
            if (!data.containsKey("checked")) return;
            var at = Instant.parse(data.getProperty("checked"));
            if (at.isAfter(clock.instant())) return;
            var projects = new ArrayList<Project>();
            for (int i = 0; i < 3; i++)
                projects.add(new Project(data.getProperty(i + ".name"), data.getProperty(i + ".description"),
                        data.getProperty(i + ".language"), Integer.parseInt(data.getProperty(i + ".stars"))));
            edition = new Edition(Origin.valueOf(data.getProperty("origin")), projects);
            intro = edition.introduction().orElse(null);
            checked = at;
        } catch (RuntimeException invalid) { /* Discard malformed content independently of the preference. */ }
    }
    private boolean save() {
        if (closed) return false;
        var data = new Properties();
        data.setProperty("enabled", Boolean.toString(enabled));
        if (delivered != null) data.setProperty("delivered", delivered.toString());
        if (edition != null) {
            data.setProperty("checked", checked.toString());
            data.setProperty("origin", edition.origin().name());
            int i = 0;
            for (var project : edition.projects()) {
                data.setProperty(i + ".name", project.name());
                data.setProperty(i + ".description", project.description());
                data.setProperty(i + ".language", project.language());
                data.setProperty(i++ + ".stars", Integer.toString(project.stars()));
            }
        }
        try {
            Path parent = path.getParent();
            boolean created = Files.notExists(parent, LinkOption.NOFOLLOW_LINKS);
            Files.createDirectories(parent);
            if (!Files.isDirectory(path.getParent(), LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path)) return false;
            if (created && parent.getFileSystem().supportedFileAttributeViews().contains("posix"))
                Files.setPosixFilePermissions(parent, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
            var file = Files.createTempFile(parent, "github-", ".tmp");
            try {
                try (var out = Files.newOutputStream(file)) { data.store(out, "Closure GitHub"); }
                Files.move(file, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally { Files.deleteIfExists(file); }
            return true;
        } catch (IOException error) { return false; }
    }
    @Override public void close() { closed = true; worker.shutdownNow(); }
}
