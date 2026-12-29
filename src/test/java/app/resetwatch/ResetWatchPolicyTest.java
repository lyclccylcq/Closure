package app.resetwatch;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static app.resetwatch.ResetFeed.*;
import static app.resetwatch.ResetWatchTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real service lifecycle/timer paths under virtual time; no network or twelve-hour sleeps. */
class ResetWatchPolicyTest {
    @TempDir Path temp;
    private static final long TWELVE_HOURS = 43200;
    static Notice pending(String id, Instant at, Instant deadline) {
        var value = notice(id, Kind.PREVIEW, at);
        return new Notice(value.id(), value.kind(), value.at(), value.summary(), value.url(), deadline);
    }
    static class Scheduler extends ScheduledThreadPoolExecutor {
        final Time clock;
        final PriorityQueue<Job> jobs = new PriorityQueue<>();
        long sequence;
        Scheduler(Time clock) { super(1); this.clock = clock; }
        final class Job extends FutureTask<Void> implements ScheduledFuture<Void> {
            final Instant due; final long order = sequence++;
            Job(Runnable action, long delay, TimeUnit unit) { super(action, null); due = clock.instant().plusNanos(unit.toNanos(delay)); }
            public long getDelay(TimeUnit unit) { return unit.convert(Duration.between(clock.instant(), due).toNanos(), TimeUnit.NANOSECONDS); }
            public int compareTo(Delayed other) { var job = (Job) other; int c = due.compareTo(job.due); return c == 0 ? Long.compare(order, job.order) : c; }
        }
        @Override public void execute(Runnable action) { schedule(action, 0, TimeUnit.SECONDS); }
        @Override public ScheduledFuture<?> schedule(Runnable action, long delay, TimeUnit unit) {
            if (isShutdown()) throw new RejectedExecutionException();
            var job = new Job(action, delay, unit); jobs.add(job); return job;
        }
        void runReady() throws Exception {
            int count = 0;
            while (!jobs.isEmpty() && !jobs.peek().due.isAfter(clock.instant())) {
                assertTrue(++count < 100, "Unexpected timer loop");
                var job = jobs.remove(); if (!job.isCancelled()) { job.run(); if (!job.isCancelled()) job.get(); }
            }
        }
        @Override public List<Runnable> shutdownNow() { jobs.forEach(job -> job.cancel(false)); jobs.clear(); return super.shutdownNow(); }
    }
    static class Harness implements AutoCloseable {
        final Time time; final Scheduler scheduler; final ResetWatch watch;
        final AtomicReference<List<Notice>> data = new AtomicReference<>(List.of());
        final AtomicInteger calls = new AtomicInteger(); final List<Notice> announcements = new ArrayList<>();
        final AtomicReference<IOException> failure = new AtomicReference<>();
        Harness(Path path, Time time) {
            this.time = time; scheduler = new Scheduler(time);
            watch = new ResetWatch(path, () -> {
                calls.incrementAndGet(); if (failure.get() != null) throw failure.get();
                return new Snapshot(time.instant(), data.get());
            }, time, scheduler);
            watch.onNotice(announcements::add);
        }
        void start() throws Exception { watch.start(); scheduler.runReady(); }
        void advance(long seconds) throws Exception { time.advance(seconds); scheduler.runReady(); }
        void manual() throws Exception { var future = watch.checkNow(); scheduler.runReady(); future.get(1, TimeUnit.SECONDS); }
        void enable(boolean value) throws Exception { var future = watch.setEnabled(value); scheduler.runReady(); future.get(1, TimeUnit.SECONDS); }
        public void close() { watch.close(); }
    }
    @Test void pendingQuestionsExpireOnTheDeadlineWithdrawalOrEvenABriefDisable() throws Exception {
        try (var h = new Harness(temp.resolve("pending"), new Time())) {
            var forecast = pending("10223", h.time.instant(), h.time.instant().plusSeconds(60));
            h.data.set(List.of(forecast)); h.start();
            var deadline = h.watch.ticket(h.data.get());
            assertTrue(deadline.getAsBoolean());
            h.advance(60);
            assertFalse(deadline.getAsBoolean());
            var next = pending("10224", h.time.instant(), h.time.instant().plusSeconds(3600));
            h.data.set(List.of(next)); h.advance(1); h.manual();
            var removed = h.watch.ticket(h.data.get());
            assertTrue(removed.getAsBoolean());
            h.data.set(List.of()); h.advance(61); h.manual();
            assertFalse(removed.getAsBoolean());
            h.data.set(List.of(next)); h.advance(61); h.manual();
            assertFalse(removed.getAsBoolean());
            var disabled = h.watch.ticket(h.data.get());
            assertTrue(disabled.getAsBoolean());
            h.enable(false); h.enable(true);
            assertFalse(disabled.getAsBoolean());
        }
    }
    @Test void emptyLaunchAndPeriodicChecksAreSilentAndExactlyTwelveHoursApart() throws Exception {
        try (var h = new Harness(temp.resolve("empty"), new Time())) {
            h.start(); h.start(); assertEquals(1, h.calls.get()); assertTrue(h.announcements.isEmpty());
            assertEquals(h.time.instant().plusSeconds(TWELVE_HOURS), h.watch.status().nextCheck());
            h.advance(TWELVE_HOURS - 1); assertEquals(1, h.calls.get());
            h.advance(1); assertEquals(2, h.calls.get()); assertTrue(h.announcements.isEmpty());
            h.advance(TWELVE_HOURS); assertEquals(3, h.calls.get()); assertTrue(h.announcements.isEmpty());
        }
    }
    @Test void startupSpeaksOnceAndOnlyNewPeriodicNewsSpeaks() throws Exception {
        try (var h = new Harness(temp.resolve("news"), new Time())) {
            h.data.set(List.of(notice("10001", Kind.RESET, h.time.instant()))); h.start(); h.start();
            assertEquals(1, h.announcements.size());
            h.advance(TWELVE_HOURS); assertEquals(1, h.announcements.size());
            h.data.set(List.of(notice("10002", Kind.RESET, h.time.instant())));
            h.advance(TWELVE_HOURS); assertEquals(List.of("10001", "10002"), h.announcements.stream().map(Notice::id).toList());
        }
    }
    @Test void futureForecastReplaysPerNewLaunchButNeverPeriodicManualOrAtDeadline() throws Exception {
        var time = new Time(); Path path = temp.resolve("forecast");
        var preview = pending("10001", time.instant(), time.instant().plusSeconds(TWELVE_HOURS * 3));
        try (var h = new Harness(path, time)) {
            h.data.set(List.of(preview)); h.start(); assertEquals(List.of(preview), h.announcements);
            h.advance(61); h.manual(); h.advance(TWELVE_HOURS - 61);
            assertEquals(3, h.calls.get()); assertEquals(1, h.announcements.size());
        }
        time.advance(61);
        try (var h = new Harness(path, time)) {
            h.data.set(List.of(preview)); h.start(); h.start(); assertEquals(List.of(preview), h.announcements);
            assertEquals(preview.resetAt(), h.watch.status().latest().resetAt(), "Optional deadline survives state reopening");
        }
        time.advance(TWELVE_HOURS * 2 - 61); // Exactly the explicit deadline.
        try (var h = new Harness(path, time)) {
            h.data.set(List.of(preview)); h.start(); assertTrue(h.announcements.isEmpty()); assertNull(h.watch.status().latest());
        }
    }
    @Test void vanishedConfirmedAndUntimedForecastsDoNotReplay() throws Exception {
        var time = new Time(); Path path = temp.resolve("removed");
        var preview = pending("10001", time.instant(), time.instant().plusSeconds(21600));
        try (var h = new Harness(path, time)) { h.data.set(List.of(preview)); h.start(); assertEquals(1, h.announcements.size()); }
        time.advance(61);
        try (var h = new Harness(path, time)) { h.start(); assertTrue(h.announcements.isEmpty()); assertNull(h.watch.status().latest()); }
        time.advance(61);
        var completed = notice("10001", Kind.RESET, time.instant());
        try (var h = new Harness(path, time)) { h.data.set(List.of(completed)); h.start(); assertEquals(List.of(completed), h.announcements); }
        time.advance(61);
        try (var h = new Harness(path, time)) { h.data.set(List.of(completed)); h.start(); assertTrue(h.announcements.isEmpty()); }
        time.advance(61);
        var untimed = notice("10002", Kind.PREVIEW, time.instant());
        try (var h = new Harness(path, time)) { h.data.set(List.of(untimed)); h.start(); assertEquals(List.of(untimed), h.announcements); }
        time.advance(61);
        try (var h = new Harness(path, time)) { h.data.set(List.of(untimed)); h.start(); assertTrue(h.announcements.isEmpty()); }
    }
    @Test void stillPendingForecastOutranksRecentCompletionEvenWhenItsPostIsOlderThanADay() throws Exception {
        try (var h = new Harness(temp.resolve("priority"), new Time())) {
            var preview = pending("10001", h.time.instant().minusSeconds(90000), h.time.instant().plusSeconds(3600));
            var completed = notice("10002", Kind.RESET, h.time.instant());
            h.data.set(List.of(completed, preview)); h.start(); assertEquals(List.of(preview), h.announcements);
        }
    }
    @Test void launchRequestFenceDefersOnceAndKeepsFutureReplayEligibility() throws Exception {
        var time = new Time(); Path path = temp.resolve("fenced");
        var preview = pending("10001", time.instant(), time.instant().plusSeconds(21600));
        try (var h = new Harness(path, time)) { h.data.set(List.of(preview)); h.start(); }
        try (var h = new Harness(path, time)) {
            h.data.set(List.of(preview));
            var first = h.watch.start().thenApply(done -> List.copyOf(h.announcements));
            h.start(); assertEquals(0, h.calls.get()); assertFalse(first.isDone());
            h.advance(59); assertEquals(0, h.calls.get()); assertFalse(first.isDone()); h.advance(1);
            assertEquals(List.of(preview), first.get(1, TimeUnit.SECONDS));
            assertEquals(1, h.calls.get()); assertEquals(List.of(preview), h.announcements);
            assertEquals(time.instant().plusSeconds(TWELVE_HOURS), h.watch.status().nextCheck());
        }
    }
    @Test void pausedOfflineAndLongRateLimitAllReleaseNextBriefing() throws Exception {
        var time = new Time();
        for (String state : List.of("offline", "limited", "paused")) {
            Path path = temp.resolve(state);
            try (var first = new Harness(path, time)) {
                if ("paused".equals(state)) first.enable(false);
                else if ("limited".equals(state)) first.failure.set(new FeedException("wait", Duration.ofHours(4)));
                else first.failure.set(new IOException());
                first.start(); assertTrue(first.watch.start().isDone());
            }
            if ("offline".equals(state)) continue;
            try (var retry = new Harness(path, time)) {
                retry.start(); assertTrue(retry.watch.start().isDone()); assertEquals(0, retry.calls.get());
            }
        }
    }

    @Test void manualChecksPreserveAutomaticDeadlineAndPausedState() throws Exception {
        try (var h = new Harness(temp.resolve("manual"), new Time())) {
            h.start(); var due = h.watch.status().nextCheck();
            h.advance(3600); h.manual(); assertEquals(due, h.watch.status().nextCheck());
            h.advance(TWELVE_HOURS - 3600 - 1); assertEquals(2, h.calls.get());
            h.advance(1); assertEquals(3, h.calls.get());
            h.enable(false); h.advance(61); h.data.set(List.of(notice("10001", Kind.RESET, h.time.instant()))); h.manual();
            assertFalse(h.watch.enabled()); assertNull(h.watch.status().nextCheck()); assertTrue(h.announcements.isEmpty());
            h.advance(TWELVE_HOURS); assertEquals(4, h.calls.get());
        }
    }
    @Test void failuresUseTwelveHoursAndLongerRetryAfterWithoutSpeech() throws Exception {
        try (var h = new Harness(temp.resolve("failure"), new Time())) {
            h.failure.set(new IOException("offline")); h.start();
            h.advance(300); assertEquals(1, h.calls.get());
            h.advance(TWELVE_HOURS - 300); assertEquals(2, h.calls.get()); assertTrue(h.announcements.isEmpty());
        }
        try (var h = new Harness(temp.resolve("limited"), new Time())) {
            h.failure.set(new FeedException("rate limited", Duration.ofHours(18))); h.start();
            h.advance(TWELVE_HOURS); assertEquals(1, h.calls.get());
            h.advance(21600); assertEquals(2, h.calls.get()); assertTrue(h.announcements.isEmpty());
        }
    }
    @Test void oldVersionOneReceiptsWithoutDeadlineStayCompatible() throws Exception {
        var time = new Time(); Path path = temp.resolve("old");
        var old = notice("10001", Kind.PREVIEW, time.instant());
        Files.writeString(path, "version=1\nenabled=true\nseeded=true\nseen.count=1\nseen.0=10001:PREVIEW\n"
                + "last.id=10001\nlast.kind=PREVIEW\nlast.at=" + time.instant() + "\nlast.summary=synthetic\nlast.url=" + old.url() + "\n");
        try (var h = new Harness(path, time)) {
            h.data.set(List.of(old)); h.start(); assertEquals(1, h.calls.get()); assertTrue(h.watch.status().loaded());
            assertTrue(h.announcements.isEmpty()); assertNull(h.watch.status().latest().resetAt());
        }
    }
}
