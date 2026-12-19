package app.resetwatch;

import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static app.resetwatch.ResetWatchTest.*;
import static app.resetwatch.ResetWatchPolicyTest.Scheduler;
import static org.junit.jupiter.api.Assertions.*;

class ResetAnnouncementsTest {
    private static ResetWatch.ManualReport message(String text) {
        return new ResetWatch.ManualReport(new ResetWatch.Status(true, true, false, null, null, "", null), text, null);
    }
    @Test void noTextOrSpeechBeforeGreetingCompletionAndTheFullPause() throws Exception {
        var time = new Time(); var scheduler = new Scheduler(time); var greeting = new CompletableFuture<Void>(); var delivered = new ArrayList<String>();
        try (var queue = new ResetAnnouncements(greeting, Duration.ofSeconds(3), report -> { delivered.add(report.text()); return CompletableFuture.completedFuture(null); }, error -> fail(error), scheduler)) {
            queue.submit(message("额度消息"), () -> true); scheduler.runReady(); assertTrue(delivered.isEmpty());
            time.advance(30); scheduler.runReady(); assertTrue(delivered.isEmpty());
            greeting.complete(null); scheduler.runReady(); time.advance(2); scheduler.runReady(); assertTrue(delivered.isEmpty());
            time.advance(1); scheduler.runReady(); assertEquals(List.of("额度消息"), delivered);
        }
    }
    @Test void permissionIsStillAvailableOnTheFinalUiCallbackAndManualItemsAreIndependent() throws Exception {
        var scheduler = new Scheduler(new Time());
        var allowed = new AtomicBoolean(true);
        var pending = new ArrayList<Runnable>();
        var spoken = new ArrayList<String>();
        try (var queue = new ResetAnnouncements(CompletableFuture.completedFuture(null),Duration.ZERO,
                (report, permit, automatic) -> {
                    var result = new CompletableFuture<Void>();
                    pending.add(() -> {
                        if (permit.getAsBoolean()) {
                            spoken.add(report.text() + automatic);
                            result.complete(null);
                        } else result.cancel(false);
                    });
                    return result;
                },error -> fail(error),scheduler)) {
            var old = queue.enqueue(message("旧动态"),allowed::get,true);
            var manual = queue.enqueue(message("手动"),() -> true,false);
            scheduler.runReady();
            allowed.set(false);
            pending.removeFirst().run();
            scheduler.runReady();
            pending.removeFirst().run();
            scheduler.runReady();
            assertEquals(List.of("手动false"),spoken);
            assertTrue(old.isCancelled());
            assertTrue(manual.isDone() && !manual.isCompletedExceptionally());
        }
    }

    @Test void eachReportWaitsForActualAudioCompletion() throws Exception {
        var time = new Time(); var scheduler = new Scheduler(time); var firstAudio = new CompletableFuture<Void>(); var delivered = new ArrayList<String>();
        try (var queue = new ResetAnnouncements(CompletableFuture.completedFuture(null), Duration.ZERO, report -> {
            delivered.add(report.text()); return delivered.size() == 1 ? firstAudio : CompletableFuture.completedFuture(null);
        }, error -> fail(error), scheduler)) {
            var first = queue.enqueue(message("第一次"), () -> true);
            var second = queue.enqueue(message("第二次"), () -> true); scheduler.runReady();
            assertFalse(first.isDone()); assertFalse(second.isDone());
            assertEquals(List.of("第一次"), delivered); firstAudio.complete(null); scheduler.runReady(); assertEquals(List.of("第一次", "第二次"), delivered);
            assertNull(first.get(1, TimeUnit.SECONDS)); assertNull(second.get(1, TimeUnit.SECONDS));
        }
    }
    @Test void pausedAutomaticEntryDropsWhileManualEntryCanStillReport() throws Exception {
        var time = new Time(); var scheduler = new Scheduler(time); var greeting = new CompletableFuture<Void>(); var enabled = new AtomicBoolean(true); var delivered = new ArrayList<String>();
        try (var queue = new ResetAnnouncements(greeting, Duration.ZERO, report -> { delivered.add(report.text()); return CompletableFuture.completedFuture(null); }, error -> fail(error), scheduler)) {
            var skipped = queue.enqueue(message("自动"), enabled::get); queue.submit(message("手动"), () -> true); scheduler.runReady();
            enabled.set(false); greeting.complete(null); scheduler.runReady(); assertEquals(List.of("手动"), delivered); assertTrue(skipped.isCancelled());
        }
    }
    @Test void errorsAreSurfacedOnceAndDoNotBlockFollowingRequests() throws Exception {
        var time = new Time(); var scheduler = new Scheduler(time); var errors = new ArrayList<Throwable>(); var delivered = new ArrayList<String>();
        try (var queue = new ResetAnnouncements(CompletableFuture.failedFuture(new IllegalStateException("greeting failed")), Duration.ZERO, report -> {
            delivered.add(report.text()); return delivered.size() == 1 ? CompletableFuture.failedFuture(new IllegalStateException("synthetic voice failure")) : CompletableFuture.completedFuture(null);
        }, errors::add, scheduler)) {
            queue.submit(message("失败"), () -> true); queue.submit(message("继续"), () -> true); scheduler.runReady();
            assertEquals(List.of("失败", "继续"), delivered); assertEquals(1, errors.size());
        }
    }
    @Test void closeBeforeGreetingOrDuringPausePreventsLateDelivery() throws Exception {
        for (boolean complete : new boolean[]{false, true}) {
            var time = new Time(); var scheduler = new Scheduler(time); var greeting = new CompletableFuture<Void>(); var delivered = new ArrayList<String>();
            var queue = new ResetAnnouncements(greeting, Duration.ofSeconds(3), report -> { delivered.add(report.text()); return CompletableFuture.completedFuture(null); }, error -> fail(error), scheduler);
            queue.submit(message("不得播出"), () -> true); scheduler.runReady(); if (complete) { greeting.complete(null); scheduler.runReady(); }
            queue.close(); greeting.complete(null); time.advance(30); scheduler.runReady(); assertTrue(delivered.isEmpty());
        }
    }
    @Test void closeCancelsOnlyItsCurrentDeliveryAndDropsQueuedReports() throws Exception {
        var time = new Time(); var scheduler = new Scheduler(time); var audio = new CompletableFuture<Void>(); var delivered = new ArrayList<String>(); var errors = new ArrayList<Throwable>();
        var queue = new ResetAnnouncements(CompletableFuture.completedFuture(null), Duration.ZERO, report -> { delivered.add(report.text()); return audio; }, errors::add, scheduler);
        var playing = queue.enqueue(message("当前"), () -> true); var pending = queue.enqueue(message("不得播出"), () -> true);
        scheduler.runReady(); queue.close();
        assertTrue(playing.isCancelled()); assertTrue(pending.isCancelled());
        assertTrue(audio.isCancelled()); assertEquals(List.of("当前"), delivered); assertTrue(errors.isEmpty());
    }
}
