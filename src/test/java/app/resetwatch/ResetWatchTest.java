package app.resetwatch;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.net.URI;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static app.resetwatch.ResetFeed.*;
import static org.junit.jupiter.api.Assertions.*;

class ResetWatchTest {
    @TempDir Path temp;
    static class Time extends Clock {
        final AtomicReference<Instant> now = new AtomicReference<>(ResetFeedTest.NOW);
        void advance(long seconds) { now.updateAndGet(value -> value.plusSeconds(seconds)); }
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return this; }
        public Instant instant() { return now.get(); }
    }
    static Notice notice(String id, Kind kind, Instant at) { return new Notice(id, kind, at, "合成通知", URI.create("https://x.com/thsottiaux/status/" + id)); }
    static void await(java.util.function.BooleanSupplier condition) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (System.nanoTime() < end && !condition.getAsBoolean()) Thread.sleep(10);
        assertTrue(condition.getAsBoolean());
    }
    @Test void startupNoticeDurableReceiptsAndFreshOfflineCatchUp() throws Exception {
        var clock = new Time(); var data = new AtomicReference<>(List.of(notice("10001", Kind.RESET, clock.instant())));
        var received = new LinkedBlockingQueue<Notice>(); Path file = temp.resolve("data/watch.properties");
        try (var watch = new ResetWatch(file, () -> new Snapshot(clock.instant(), data.get()), clock)) {
            watch.onNotice(received::add); watch.start(); await(() -> watch.status().checkedAt() != null && !watch.status().busy()); assertEquals("10001", received.poll(2, TimeUnit.SECONDS).id()); assertTrue(received.isEmpty());
            clock.advance(61); data.set(List.of(data.get().getFirst(), notice("10002", Kind.RESET, clock.instant()))); watch.checkNow().get();
            assertEquals("10002", received.take().id()); assertTrue(received.isEmpty());
            clock.advance(61); watch.checkNow().get(); assertTrue(received.isEmpty());
        }
        clock.advance(61); data.set(List.of(data.get().getFirst(), notice("10002", Kind.RESET, clock.instant().minusSeconds(122)), notice("10003", Kind.RESET, clock.instant())));
        try (var watch = new ResetWatch(file, () -> new Snapshot(clock.instant(), data.get()), clock)) {
            watch.onNotice(received::add); watch.start(); await(() -> !received.isEmpty()); assertEquals("10003", received.take().id());
            clock.advance(61); watch.checkNow().get(); assertTrue(received.isEmpty());
        }
    }
    @Test void previewCompletionAreDistinctPhasesAndReenableDoesNotReplay() throws Exception {
        var clock = new Time(); var current = new AtomicReference<>(notice("10001", Kind.PREVIEW, clock.instant()));
        var messages = new LinkedBlockingQueue<Notice>(); Path file = temp.resolve("watch.properties");
        try (var watch = new ResetWatch(file, () -> new Snapshot(clock.instant(), List.of(current.get())), clock)) {
            watch.onNotice(messages::add); watch.start(); await(() -> watch.status().checkedAt() != null); assertEquals(Kind.PREVIEW, messages.poll(2, TimeUnit.SECONDS).kind());
            clock.advance(61); current.set(notice("10001", Kind.RESET, clock.instant())); watch.checkNow().get(); assertEquals(Kind.RESET, messages.take().kind());
            watch.setEnabled(false).get(); assertFalse(watch.enabled());
            clock.advance(61); current.set(notice("10002", Kind.RESET, clock.instant())); watch.setEnabled(true).get();
            await(() -> watch.status().latest().id().equals("10002")); assertTrue(messages.isEmpty());
            watch.setEnabled(false).get();
        }
        var calls = new AtomicInteger();
        try (var watch = new ResetWatch(file, () -> { calls.incrementAndGet(); return new Snapshot(clock.instant(), List.of(current.get())); }, clock)) {
            watch.start(); await(() -> watch.status().loaded()); assertFalse(watch.status().enabled()); assertEquals(0, calls.get());
        }
    }
    @Test void writeFailureDoesNotAcknowledgeNewEventAndStaleSnapshotDoesNotAdvanceHistory() throws Exception {
        var clock = new Time(); var current = new AtomicReference<>(notice("10001", Kind.RESET, clock.instant()));
        var stale = new AtomicBoolean(); var messages = new LinkedBlockingQueue<Notice>(); Path file = temp.resolve("watch.properties");
        try (var watch = new ResetWatch(file, () -> new Snapshot(stale.get() ? clock.instant().minusSeconds(3600) : clock.instant(), List.of(current.get())), clock)) {
            watch.onNotice(messages::add); watch.start(); await(() -> watch.status().checkedAt() != null); assertEquals("10001", messages.poll(2, TimeUnit.SECONDS).id());
            Instant before = watch.status().checkedAt(); clock.advance(61); current.set(notice("10002", Kind.RESET, clock.instant())); stale.set(true); watch.checkNow().get();
            assertEquals(before, watch.status().checkedAt()); assertTrue(messages.isEmpty());
            stale.set(false); clock.advance(601); Files.delete(file); Files.createDirectory(file); watch.checkNow().get();
            assertEquals(before, watch.status().checkedAt()); assertTrue(messages.isEmpty());
            Files.delete(file); clock.advance(1201); watch.checkNow().get(); assertEquals("10002", messages.take().id());
        }
    }
    @Test void rateLimitAndMinimumRequestFenceSurviveRestartAndManualRefresh() throws Exception {
        var clock = new Time(); var calls = new AtomicInteger(); Path file = temp.resolve("watch.properties");
        Source limited = () -> { calls.incrementAndGet(); throw new FeedException("限流", Duration.ofHours(1)); };
        try (var watch = new ResetWatch(file, limited, clock)) {
            watch.start(); await(() -> watch.status().nextCheck() != null); clock.advance(61); watch.checkNow().get(); assertEquals(1, calls.get());
            assertFalse(watch.status().nextCheck().isBefore(ResetFeedTest.NOW.plusSeconds(3600)));
        }
        try (var watch = new ResetWatch(file, limited, clock)) {
            watch.start(); await(() -> watch.status().loaded()); watch.checkNow().get(); assertEquals(1, calls.get());
            clock.advance(3601); watch.checkNow().get(); assertEquals(2, calls.get());
        }
    }
    @Test void disableAndCloseSuppressLateResponsesAndCompletePendingOperations() throws Exception {
        var clock = new Time(); var block = new AtomicBoolean(); var entered = new CountDownLatch(1); var release = new CountDownLatch(1); var messages = new AtomicInteger();
        var watch = new ResetWatch(temp.resolve("watch.properties"), () -> {
            if (block.get()) { entered.countDown(); try { release.await(); } catch (InterruptedException error) { throw new IOException("cancelled"); } }
            return new Snapshot(clock.instant(), List.of(notice(block.get() ? "10002" : "10001", Kind.RESET, clock.instant())));
        }, clock);
        try {
            watch.onNotice(value -> messages.incrementAndGet()); watch.start(); await(() -> watch.status().checkedAt() != null); await(() -> messages.get() == 1); messages.set(0);
            clock.advance(61); block.set(true); var query = watch.checkNow(); assertTrue(entered.await(2, TimeUnit.SECONDS));
            var disable = watch.setEnabled(false); assertFalse(watch.enabled()); release.countDown(); query.get(); disable.get(); assertEquals(0, messages.get());
            watch.close(); assertThrows(CancellationException.class, () -> watch.checkNow().join()); assertFalse(watch.enabled());
        } finally { release.countDown(); watch.close(); }
    }
    @Test void closeCancelsQueuedChecksBehindAnInFlightFetch() throws Exception {
        var entered = new CountDownLatch(1); var clock = new Time();
        var watch = new ResetWatch(temp.resolve("closing.properties"), () -> {
            entered.countDown();
            try { new CountDownLatch(1).await(); } catch (InterruptedException error) { throw new IOException("cancelled"); }
            return new Snapshot(clock.instant(), List.of());
        }, clock);
        try {
            org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(2),
                    () -> javax.swing.SwingUtilities.invokeAndWait(watch::start));
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            var responsive = new AtomicBoolean();
            org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(2),
                    () -> javax.swing.SwingUtilities.invokeAndWait(() -> responsive.set(true)));
            assertTrue(responsive.get(), "An unfinished public fetch must not block the UI");
            var queued = watch.checkNow(); watch.close(); assertTrue(queued.isDone()); assertTrue(queued.isCancelled());
        } finally { watch.close(); }
    }
    @Test void manualCheckWorksWhilePausedWithoutReenablingOrAlerting() throws Exception {
        var clock = new Time(); var calls = new AtomicInteger(); var messages = new AtomicInteger();
        try (var watch = new ResetWatch(temp.resolve("paused.properties"), () -> {
            calls.incrementAndGet(); return new Snapshot(clock.instant(), List.of(notice("10001", Kind.RESET, clock.instant())));
        }, clock)) {
            watch.setEnabled(false).get(); watch.onNotice(value -> messages.incrementAndGet());
            var checked = watch.checkNow().get(); assertEquals(1, calls.get()); assertFalse(checked.enabled());
            assertNotNull(checked.latest()); assertNull(checked.nextCheck()); assertFalse(watch.enabled()); assertEquals(0, messages.get());
            watch.checkNow().get(); assertEquals(1, calls.get());
        }
    }
    @Test void corruptStateIsPreservedAndOldUnseenEventsDoNotAlert() throws Exception {
        Path bad = temp.resolve("bad.properties"); Files.writeString(bad, "version=99\n"); var calls = new AtomicInteger(); var clock = new Time();
        try (var watch = new ResetWatch(bad, () -> { calls.incrementAndGet(); return new Snapshot(clock.instant(), List.of()); }, clock)) {
            watch.start(); await(() -> watch.status().message().contains("读取失败")); assertEquals(0, calls.get()); assertEquals("version=99\n", Files.readString(bad));
        }
        var current = new AtomicReference<>(List.<Notice>of()); var messages = new AtomicInteger();
        try (var watch = new ResetWatch(temp.resolve("good.properties"), () -> new Snapshot(clock.instant(), current.get()), clock)) {
            watch.onNotice(value -> messages.incrementAndGet()); watch.start(); await(() -> watch.status().checkedAt() != null);
            clock.advance(61); current.set(List.of(notice("10001", Kind.RESET, clock.instant().minusSeconds(86401)))); watch.checkNow().get(); assertEquals(0, messages.get());
        }
    }
}
