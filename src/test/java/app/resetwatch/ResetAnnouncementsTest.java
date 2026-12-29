package app.resetwatch;

import app.resetwatch.ResetAnnouncements.Mode;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.*;
import static app.resetwatch.ResetAnnouncements.Topic.*;
import static app.resetwatch.ResetWatchTest.*;
import static app.resetwatch.ResetWatchPolicyTest.Scheduler;
import static org.junit.jupiter.api.Assertions.*;

class ResetAnnouncementsTest {
    private static ResetWatch.ManualReport message(String text) {
        return new ResetWatch.ManualReport(new ResetWatch.Status(true, true, false, null, null, "", null), text, null);
    }
    private static ResetAnnouncements manualQueue(CompletableFuture<?> greeting, Duration pause,
            Function<ResetWatch.ManualReport, CompletableFuture<Void>> deliver, Consumer<Throwable> failed, Scheduler worker) {
        return new ResetAnnouncements(greeting, pause, (topic, allowed) -> fail("No question expected"),
                (report, allowed, mode) -> deliver.apply(report), failed, worker);
    }

    @Test void eachSourceNeedsItsOwnPermissionAfterTheGreetingAndAfterPreviousPlayback() throws Exception {
        var time = new Time(); var scheduler = new Scheduler(time);
        var greeting = new CompletableFuture<Void>();
        var audio = new CompletableFuture<Void>();
        var first = new CompletableFuture<Mode>(); var second = new CompletableFuture<Mode>();
        var asked = new ArrayList<ResetAnnouncements.Topic>(); var spoken = new ArrayList<String>();
        try (var queue = new ResetAnnouncements(greeting, ResetAnnouncements.STARTUP_PAUSE,
                (topic, permit) -> { asked.add(topic); return topic == GITHUB ? first : second; },
                (report, permit, mode) -> { assertEquals(Mode.SPEAK, mode); assertTrue(permit.getAsBoolean()); spoken.add(report.text()); return audio; },
                error -> fail(error), scheduler)) {
            var news = queue.enqueue(message("项目简介"), () -> true, GITHUB, true);
            var reset = queue.enqueue(message("重置时间"), () -> true, TIBO, true);
            scheduler.runReady(); time.advance(90); scheduler.runReady();
            assertTrue(asked.isEmpty()); assertTrue(spoken.isEmpty());
            greeting.complete(null); scheduler.runReady(); time.advance(2); scheduler.runReady();
            assertTrue(asked.isEmpty());
            time.advance(1); scheduler.runReady();
            assertEquals(List.of(GITHUB), asked); assertTrue(spoken.isEmpty());
            assertTrue(first.complete(Mode.SPEAK)); scheduler.runReady();
            assertFalse(first.complete(Mode.SPEAK)); scheduler.runReady();
            assertEquals(List.of("项目简介"), spoken); assertEquals(List.of(GITHUB), asked); assertFalse(news.isDone());
            audio.complete(null); scheduler.runReady(); assertFalse(news.isCompletedExceptionally()); assertTrue(news.isDone());
            assertEquals(List.of(GITHUB, TIBO), asked);
            second.cancel(false); scheduler.runReady();
            assertTrue(reset.isCancelled()); assertEquals(List.of("项目简介"), spoken);
        }
    }

    @Test void unansweredExpiredAndRevokedQuestionsCannotSpeakOrBlockLaterManualPlayback() throws Exception {
        var time = new Time(); var scheduler = new Scheduler(time);
        var answers = new ArrayList<CompletableFuture<Mode>>();
        var valid = new AtomicBoolean(true); var spoken = new ArrayList<String>();
        try (var queue = new ResetAnnouncements(CompletableFuture.completedFuture(null), Duration.ZERO,
                (topic, permit) -> { var answer = new CompletableFuture<Mode>(); answers.add(answer); return answer; },
                (report, permit, mode) -> { spoken.add(report.text()); return CompletableFuture.completedFuture(null); },
                error -> fail(error), scheduler)) {
            var ignored = queue.enqueue(message("忽略"), () -> true, TIBO, true);
            var expired = queue.enqueue(message("过期"), valid::get, GITHUB, true);
            scheduler.runReady();
            time.advance(ResetAnnouncements.QUESTION_LIFETIME.toSeconds()); scheduler.runReady();
            assertEquals(2, answers.size()); assertTrue(ignored.isCancelled());
            assertFalse(answers.getFirst().complete(Mode.SPEAK)); assertTrue(spoken.isEmpty());
            valid.set(false); answers.getLast().complete(Mode.SPEAK); scheduler.runReady();
            assertTrue(expired.isCancelled()); assertTrue(spoken.isEmpty());
            var waiting = queue.enqueue(message("未答"), () -> true, GITHUB, true);
            scheduler.runReady();
            var manual = queue.enqueue(message("明确请求"), () -> true, TIBO, false);
            scheduler.runReady();
            assertTrue(waiting.isCancelled()); assertFalse(answers.getLast().complete(Mode.SPEAK));
            assertTrue(manual.isDone()); assertEquals(List.of("明确请求"), spoken);
        }
    }

    @Test void onlyExplicitTextOrSpeechDecisionsReachDelivery() throws Exception {
        var scheduler = new Scheduler(new Time());
        var answers = Arrays.asList(null, Mode.MANUAL, Mode.TEXT_ONLY, Mode.SPEAK).iterator();
        var modes = new ArrayList<Mode>();
        try (var queue = new ResetAnnouncements(CompletableFuture.completedFuture(null), Duration.ZERO,
                (topic, permit) -> CompletableFuture.completedFuture(answers.next()),
                (report, permit, mode) -> { modes.add(mode); return CompletableFuture.completedFuture(null); },
                error -> fail(error), scheduler)) {
            for (int i = 0; i < 4; i++) queue.submit(message("重置"), () -> true, true);
            scheduler.runReady();
            assertEquals(List.of(Mode.TEXT_ONLY, Mode.SPEAK), modes);
        }
    }

    @Test void failedApprovalAndCloseAreSilentAndNeverBecomeAnImplicitYes() throws Exception {
        var scheduler = new Scheduler(new Time());
        var late = new CompletableFuture<Mode>();
        var queue = new ResetAnnouncements(CompletableFuture.completedFuture(null), Duration.ZERO,
                (topic, permit) -> topic == TIBO ? late : CompletableFuture.failedFuture(new IllegalStateException()),
                (report, permit, mode) -> fail("unapproved playback"), error -> fail(error), scheduler);
        var error = queue.enqueue(message("界面不可用"), () -> true, GITHUB, true);
        var active = queue.enqueue(message("关闭"), () -> true, TIBO, true);
        scheduler.runReady();
        assertTrue(error.isCancelled()); assertFalse(active.isDone());
        queue.close();
        assertTrue(active.isCancelled()); assertTrue(late.isCancelled()); assertFalse(late.complete(Mode.SPEAK));
    }

    @Test void noTextOrSpeechBeforeGreetingCompletionAndTheFullPause() throws Exception {
        var time = new Time(); var scheduler = new Scheduler(time); var greeting = new CompletableFuture<Void>(); var delivered = new ArrayList<String>();
        try (var queue = manualQueue(greeting, Duration.ofSeconds(3), report -> { delivered.add(report.text()); return CompletableFuture.completedFuture(null); }, error -> fail(error), scheduler)) {
            queue.submit(message("额度消息"), () -> true, false); scheduler.runReady(); assertTrue(delivered.isEmpty());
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
        try (var queue = new ResetAnnouncements(CompletableFuture.completedFuture(null), Duration.ZERO,
                (topic, valid) -> CompletableFuture.completedFuture(Mode.SPEAK),
                (report, permit, mode) -> {
                    var result = new CompletableFuture<Void>();
                    pending.add(() -> {
                        if (permit.getAsBoolean()) {
                            spoken.add(report.text() + mode);
                            result.complete(null);
                        } else result.cancel(false);
                    });
                    return result;
                },error -> fail(error),scheduler)) {
            var old = queue.enqueue(message("旧动态"), allowed::get, TIBO, true);
            scheduler.runReady();
            var manual = queue.enqueue(message("手动"), () -> true, TIBO, false);
            scheduler.runReady();
            allowed.set(false);
            pending.removeFirst().run();
            scheduler.runReady();
            pending.removeFirst().run();
            scheduler.runReady();
            assertEquals(List.of("手动MANUAL"),spoken);
            assertTrue(old.isCancelled());
            assertTrue(manual.isDone() && !manual.isCompletedExceptionally());
        }
    }

    @Test void eachReportWaitsForActualAudioCompletion() throws Exception {
        var time = new Time(); var scheduler = new Scheduler(time); var firstAudio = new CompletableFuture<Void>(); var delivered = new ArrayList<String>();
        try (var queue = manualQueue(CompletableFuture.completedFuture(null), Duration.ZERO, report -> {
            delivered.add(report.text()); return delivered.size() == 1 ? firstAudio : CompletableFuture.completedFuture(null);
        }, error -> fail(error), scheduler)) {
            var first = queue.enqueue(message("第一次"), () -> true, TIBO, false);
            var second = queue.enqueue(message("第二次"), () -> true, TIBO, false); scheduler.runReady();
            assertFalse(first.isDone()); assertFalse(second.isDone());
            assertEquals(List.of("第一次"), delivered); firstAudio.complete(null); scheduler.runReady(); assertEquals(List.of("第一次", "第二次"), delivered);
            assertNull(first.get(1, TimeUnit.SECONDS)); assertNull(second.get(1, TimeUnit.SECONDS));
        }
    }
    @Test void pausedAutomaticEntryDropsWhileManualEntryCanStillReport() throws Exception {
        var time = new Time(); var scheduler = new Scheduler(time); var greeting = new CompletableFuture<Void>(); var enabled = new AtomicBoolean(true); var delivered = new ArrayList<String>();
        try (var queue = manualQueue(greeting, Duration.ZERO, report -> { delivered.add(report.text()); return CompletableFuture.completedFuture(null); }, error -> fail(error), scheduler)) {
            var skipped = queue.enqueue(message("自动"), enabled::get, GITHUB, true); queue.submit(message("手动"), () -> true, false); scheduler.runReady();
            enabled.set(false); greeting.complete(null); scheduler.runReady(); assertEquals(List.of("手动"), delivered); assertTrue(skipped.isCancelled());
        }
    }
    @Test void errorsAreSurfacedOnceAndDoNotBlockFollowingRequests() throws Exception {
        var time = new Time(); var scheduler = new Scheduler(time); var errors = new ArrayList<Throwable>(); var delivered = new ArrayList<String>();
        try (var queue = manualQueue(CompletableFuture.failedFuture(new IllegalStateException("greeting failed")), Duration.ZERO, report -> {
            delivered.add(report.text()); return delivered.size() == 1 ? CompletableFuture.failedFuture(new IllegalStateException("synthetic voice failure")) : CompletableFuture.completedFuture(null);
        }, errors::add, scheduler)) {
            queue.submit(message("失败"), () -> true, false); queue.submit(message("继续"), () -> true, false); scheduler.runReady();
            assertEquals(List.of("失败", "继续"), delivered); assertEquals(1, errors.size());
        }
    }
    @Test void closeBeforeGreetingOrDuringPausePreventsLateDelivery() throws Exception {
        for (boolean complete : new boolean[]{false, true}) {
            var time = new Time(); var scheduler = new Scheduler(time); var greeting = new CompletableFuture<Void>(); var delivered = new ArrayList<String>();
            var queue = manualQueue(greeting, Duration.ofSeconds(3), report -> { delivered.add(report.text()); return CompletableFuture.completedFuture(null); }, error -> fail(error), scheduler);
            queue.submit(message("不得播出"), () -> true, false); scheduler.runReady(); if (complete) { greeting.complete(null); scheduler.runReady(); }
            queue.close(); greeting.complete(null); time.advance(30); scheduler.runReady(); assertTrue(delivered.isEmpty());
        }
    }
    @Test void closeCancelsOnlyItsCurrentDeliveryAndDropsQueuedReports() throws Exception {
        var time = new Time(); var scheduler = new Scheduler(time); var audio = new CompletableFuture<Void>(); var delivered = new ArrayList<String>(); var errors = new ArrayList<Throwable>();
        var queue = manualQueue(CompletableFuture.completedFuture(null), Duration.ZERO, report -> { delivered.add(report.text()); return audio; }, errors::add, scheduler);
        var playing = queue.enqueue(message("当前"), () -> true, TIBO, false); var pending = queue.enqueue(message("不得播出"), () -> true, TIBO, false);
        scheduler.runReady(); queue.close();
        assertTrue(playing.isCancelled()); assertTrue(pending.isCancelled());
        assertTrue(audio.isCancelled()); assertEquals(List.of("当前"), delivered); assertTrue(errors.isEmpty());
    }
}
