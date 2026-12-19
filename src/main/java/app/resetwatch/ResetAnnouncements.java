package app.resetwatch;

import java.time.Duration;
import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.*;

/** Shared queue for reset reminders and GitHub news. The greeting and pause always come first. */
public final class ResetAnnouncements implements AutoCloseable {
    public static final Duration STARTUP_PAUSE = Duration.ofSeconds(3);
    @FunctionalInterface public interface Delivery {
        CompletableFuture<Void> play(ResetWatch.ManualReport report, BooleanSupplier allowed, boolean automatic);
    }
    private record Entry(ResetWatch.ManualReport report, BooleanSupplier allowed, boolean automatic,
                         CompletableFuture<Void> result) { }
    private final java.util.Set<CompletableFuture<Void>> pending = ConcurrentHashMap.newKeySet();
    private final Queue<Entry> waiting = new ConcurrentLinkedQueue<>();
    private final ScheduledExecutorService worker;
    private final Delivery deliver;
    private final Consumer<Throwable> failed;
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile CompletableFuture<Void> playing;
    private boolean ready;
    private Entry active;

    public ResetAnnouncements(CompletableFuture<?> greeting, Duration pause,
            Function<ResetWatch.ManualReport, CompletableFuture<Void>> deliver, Consumer<Throwable> failed) {
        this(greeting, pause, adapt(deliver), failed);
    }
    private static Delivery adapt(Function<ResetWatch.ManualReport, CompletableFuture<Void>> deliver) {
        Objects.requireNonNull(deliver);
        return (report, allowed, automatic) -> deliver.apply(report);
    }
    public ResetAnnouncements(CompletableFuture<?> greeting, Duration pause, Delivery deliver, Consumer<Throwable> failed) {
        this(greeting, pause, deliver, failed, Executors.newSingleThreadScheduledExecutor(task -> {
            var thread = new Thread(task, "closure-reset-announcements"); thread.setDaemon(true); return thread;
        }));
    }
    ResetAnnouncements(CompletableFuture<?> greeting, Duration pause,
            Function<ResetWatch.ManualReport, CompletableFuture<Void>> deliver, Consumer<Throwable> failed, ScheduledExecutorService worker) {
        this(greeting, pause, adapt(deliver), failed, worker);
    }
    ResetAnnouncements(CompletableFuture<?> greeting, Duration pause, Delivery deliver,
            Consumer<Throwable> failed, ScheduledExecutorService worker) {
        this.worker = Objects.requireNonNull(worker); this.deliver = Objects.requireNonNull(deliver); this.failed = Objects.requireNonNull(failed);
        if (pause.isNegative()) throw new IllegalArgumentException("Invalid pause");
        Objects.requireNonNull(greeting).whenComplete((value, error) -> execute(() -> {
            try { worker.schedule(() -> { ready = true; drain(); }, pause.toMillis(), TimeUnit.MILLISECONDS); }
            catch (RejectedExecutionException ignored) { }
        }));
    }
    public void submit(ResetWatch.ManualReport report, BooleanSupplier allowed) {
        submit(report, allowed, false);
    }
    public void submit(ResetWatch.ManualReport report, BooleanSupplier allowed, boolean automatic) {
        enqueue(report, allowed, automatic).whenComplete((v, error) -> {
            if (error != null && !(error instanceof CancellationException) && !closed.get()) failed.accept(error);
        });
    }

    /** Keep each source's delivery result separate, including a skipped or cancelled item. */
    public CompletableFuture<Void> enqueue(ResetWatch.ManualReport report, BooleanSupplier allowed) {
        return enqueue(report, allowed, false);
    }
    public CompletableFuture<Void> enqueue(ResetWatch.ManualReport report, BooleanSupplier allowed, boolean automatic) {
        Objects.requireNonNull(report); Objects.requireNonNull(allowed);
        var result = new CompletableFuture<Void>();
        pending.add(result);
        result.whenComplete((v, error) -> pending.remove(result));
        if (closed.get()) result.cancel(false);
        else execute(() -> { waiting.add(new Entry(report, allowed, automatic, result)); drain(); });
        return result;
    }
    private void drain() {
        if (!ready || active != null || closed.get()) return;
        Entry entry;
        while ((entry = waiting.poll()) != null) {
            try {
                if (entry.result.isCancelled() || !entry.allowed.getAsBoolean()) {
                    entry.result.cancel(false);
                    continue;
                }
                active = entry;
                playing = Objects.requireNonNull(deliver.play(entry.report, entry.allowed, entry.automatic));
            } catch (RuntimeException error) {
                active = null;
                entry.result.completeExceptionally(error);
                continue;
            }
            if (closed.get()) { playing.cancel(true); return; }
            playing.whenComplete((value, error) -> execute(() -> { complete(error); }));
            return;
        }
    }
    private void complete(Throwable error) {
        var result = active.result;
        playing = null; active = null;
        if (error == null) result.complete(null);
        else result.completeExceptionally(error);
        drain();
    }
    private void execute(Runnable action) {
        if (closed.get()) return;
        try { worker.execute(() -> { if (!closed.get()) action.run(); }); }
        catch (RejectedExecutionException ignored) { }
    }
    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        waiting.clear(); worker.shutdownNow();
        pending.forEach(result -> result.cancel(false));
        var speech = playing; if (speech != null) speech.cancel(true);
    }
}
