package app.resetwatch;

import java.time.Duration;
import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.*;

/** One question or playback at a time. No report contents cross the approval boundary until confirmed. */
public final class ResetAnnouncements implements AutoCloseable {
    public static final Duration STARTUP_PAUSE = Duration.ofSeconds(3);
    public static final Duration QUESTION_LIFETIME = Duration.ofSeconds(30);
    public enum Topic { GITHUB, TIBO }
    public enum Mode { TEXT_ONLY, SPEAK, MANUAL }
    @FunctionalInterface public interface Approval {
        /** Complete with TEXT_ONLY or SPEAK. Cancel to decline or withdraw. */
        CompletableFuture<Mode> ask(Topic topic, BooleanSupplier allowed);
    }
    @FunctionalInterface public interface Delivery {
        CompletableFuture<Void> play(ResetWatch.ManualReport report, BooleanSupplier allowed, Mode mode);
    }
    private record Entry(ResetWatch.ManualReport report, BooleanSupplier allowed, Topic topic, boolean automatic,
                         CompletableFuture<Void> result) {
        boolean valid() { return !result.isDone() && allowed.getAsBoolean(); }
    }

    private final java.util.Set<CompletableFuture<Void>> pending = ConcurrentHashMap.newKeySet();
    private final Queue<Entry> automatic = new ConcurrentLinkedQueue<>();
    private final Queue<Entry> manual = new ConcurrentLinkedQueue<>();
    private final ScheduledExecutorService worker;
    private final Approval approval;
    private final Delivery deliver;
    private final Consumer<Throwable> failed;
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile CompletableFuture<Mode> question;
    private volatile CompletableFuture<Void> playing;
    private boolean ready;
    private Entry active;

    public ResetAnnouncements(CompletableFuture<?> greeting, Duration pause, Approval approval,
            Delivery deliver, Consumer<Throwable> failed) {
        this(greeting, pause, approval, deliver, failed, Executors.newSingleThreadScheduledExecutor(task -> {
            var thread = new Thread(task, "closure-reset-announcements"); thread.setDaemon(true); return thread;
        }));
    }

    ResetAnnouncements(CompletableFuture<?> greeting, Duration pause, Approval approval, Delivery deliver,
            Consumer<Throwable> failed, ScheduledExecutorService worker) {
        this.worker = Objects.requireNonNull(worker);
        this.approval = Objects.requireNonNull(approval);
        this.deliver = Objects.requireNonNull(deliver);
        this.failed = Objects.requireNonNull(failed);
        if (pause.isNegative()) throw new IllegalArgumentException("Invalid pause");
        Objects.requireNonNull(greeting).whenComplete((value, error) -> execute(() -> {
            try { worker.schedule(() -> { ready = true; drain(); }, pause.toMillis(), TimeUnit.MILLISECONDS); }
            catch (RejectedExecutionException ignored) { }
        }));
    }

    public void submit(ResetWatch.ManualReport report, BooleanSupplier allowed, boolean automatic) {
        enqueue(report, allowed, Topic.TIBO, automatic).whenComplete((v, error) -> {
            if (error != null && !(error instanceof CancellationException) && !closed.get()) failed.accept(error);
        });
    }

    public CompletableFuture<Void> enqueue(ResetWatch.ManualReport report, BooleanSupplier allowed,
                                            Topic topic, boolean requiresApproval) {
        Objects.requireNonNull(report); Objects.requireNonNull(allowed); Objects.requireNonNull(topic);
        var result = new CompletableFuture<Void>();
        var entry = new Entry(report, allowed, topic, requiresApproval, result);
        pending.add(result);
        result.whenComplete((v, error) -> pending.remove(result));
        if (closed.get()) result.cancel(false);
        else execute(() -> {
            if (requiresApproval) automatic.add(entry);
            else {
                // A click in settings is itself an explicit request. Never wait behind an unanswered question.
                manual.add(entry);
                withdraw(topic);
                if (question != null) question.cancel(false);
            }
            drain();
        });
        return result;
    }

    public void dismiss(Topic topic) { execute(() -> withdraw(topic)); }

    private void withdraw(Topic topic) {
        automatic.removeIf(entry -> {
            if (entry.topic != topic) return false;
            entry.result.cancel(false);
            return true;
        });
        if (question != null && active.topic == topic) question.cancel(false);
    }

    private void drain() {
        if (!ready || active != null || closed.get()) return;
        Entry entry = manual.poll();
        if (entry == null) entry = automatic.poll();
        if (entry == null) return;
        active = entry;
        try {
            if (!entry.valid()) finish(entry, new CancellationException());
            else if (entry.automatic) ask(entry);
            else play(entry, Mode.MANUAL);
        } catch (RuntimeException error) { finish(entry, error); }
    }

    private void ask(Entry entry) {
        var answer = Objects.requireNonNull(approval.ask(entry.topic, entry::valid));
        question = answer;
        if (closed.get()) { answer.cancel(false); return; }
        var timeout = worker.schedule(() -> { answer.cancel(false); }, QUESTION_LIFETIME.toMillis(), TimeUnit.MILLISECONDS);
        answer.whenComplete((mode, error) -> execute(() -> {
            timeout.cancel(false);
            if (entry != active || answer != question) return;
            question = null;
            try {
                if (error != null || (mode != Mode.SPEAK && mode != Mode.TEXT_ONLY) || !entry.valid()) {
                    finish(entry, new CancellationException());
                } else play(entry, mode);
            } catch (RuntimeException failed) { finish(entry, failed); }
        }));
    }

    private void play(Entry entry, Mode mode) {
        playing = Objects.requireNonNull(deliver.play(entry.report, entry::valid, mode));
        if (closed.get()) { playing.cancel(true); return; }
        playing.whenComplete((value, error) -> execute(() -> finish(entry, error)));
    }

    private void finish(Entry entry, Throwable error) {
        if (active != entry) return;
        playing = null; active = null;
        if (error == null) entry.result.complete(null);
        else entry.result.completeExceptionally(error);
        execute(this::drain);
    }

    private void execute(Runnable action) {
        if (closed.get()) return;
        try { worker.execute(() -> { if (!closed.get()) action.run(); }); }
        catch (RejectedExecutionException ignored) { }
    }
    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        automatic.clear(); manual.clear(); worker.shutdownNow();
        pending.forEach(result -> result.cancel(false));
        var answer = question; if (answer != null) answer.cancel(false);
        var speech = playing; if (speech != null) speech.cancel(true);
    }
}
