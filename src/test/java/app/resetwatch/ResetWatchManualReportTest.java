package app.resetwatch;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static app.resetwatch.ResetFeed.*;
import static app.resetwatch.ResetWatchTest.*;
import static app.resetwatch.ResetWatchPolicyTest.*;
import static org.junit.jupiter.api.Assertions.*;

class ResetWatchManualReportTest {
    @TempDir Path temp;
    static ResetWatch.ManualReport report(Harness h) throws Exception {
        var future = h.watch.checkAndReport(); h.scheduler.runReady(); return future.get(1, TimeUnit.SECONDS);
    }
    @Test void postClockTimeSurvivesCachedManualPlaybackAndIsQualifiedAfterExpiry() throws Exception {
        var time = new Time();
        Path path = temp.resolve("post-time");
        String alert = ResetFeedTest.forecast("active", "null").replace("合成预告", "Next reset tomorrow at 4:05 pm PT.");
        var preview = withForecast(new Snapshot(time.instant(), List.of()), alert, time.instant()).notices().getFirst();
        assertEquals(Timing.POST_AT, preview.timing());
        try (var h = new Harness(path, time)) {
            h.data.set(List.of(preview));
            var fresh = report(h);
            assertEquals("博士，Tibo 预计在北京时间12月3日8点05分重置额度。", fresh.text());
            assertEquals("博士，" + ResetMessages.excerpt(preview, time), fresh.text());
        }
        try (var h = new Harness(path, time)) {
            var cached = report(h);
            assertEquals(0, h.calls.get());
            assertEquals(preview, cached.notice());
            assertEquals("博士，上次消息是：Tibo 预计在北京时间12月3日8点05分重置额度。", cached.text());
            time.now.set(preview.resetAt());
            var expired = report(h);
            assertTrue(expired.text().contains("北京时间12月3日8点05分已过"));
            assertFalse(expired.text().contains("预计"));
            assertTrue(h.announcements.isEmpty());
        }
    }

    @Test void explicitNewAndSeenReportsDoNotDuplicateAutomaticNotificationsOrMoveTheTimer() throws Exception {
        try (var h = new Harness(temp.resolve("news"), new Time())) {
            h.start(); var due = h.watch.status().nextCheck();
            h.advance(61); var message = notice("10001", Kind.RESET, h.time.instant()); h.data.set(List.of(message));
            var fresh = report(h); assertTrue(fresh.text().contains("Tibo 已在12月2日公告额度重置")); assertFalse(fresh.text().contains(message.summary()));
            assertEquals(message, fresh.notice()); assertTrue(h.announcements.isEmpty()); assertEquals(due, fresh.status().nextCheck());
            h.advance(61); var old = report(h); assertTrue(old.text().contains("暂无新消息"));
            assertTrue(old.text().contains("12月2日")); assertFalse(old.text().contains(message.summary()));
            assertEquals(due, old.status().nextCheck()); assertEquals(3, h.calls.get()); assertTrue(h.announcements.isEmpty());
        }
    }
    @Test void repeatedManualClicksUseTheCachedRecordWithoutExtraRequests() throws Exception {
        try (var h = new Harness(temp.resolve("cache"), new Time())) {
            var message = notice("10001", Kind.RESET, h.time.instant()); h.data.set(List.of(message)); h.start();
            assertEquals(1, h.announcements.size());
            for (int i = 0; i < 2; i++) {
                var cached = report(h); assertTrue(cached.text().contains("上次消息是")); assertEquals(message, cached.notice());
                assertFalse(cached.text().contains(message.summary()));
            }
            assertEquals(1, h.calls.get()); assertEquals(1, h.announcements.size());
        }
    }
    @Test void manualReportingWhilePausedKeepsItPausedAndSilentAutomatically() throws Exception {
        try (var h = new Harness(temp.resolve("paused"), new Time())) {
            h.enable(false); var message = notice("10001", Kind.RESET, h.time.instant()); h.data.set(List.of(message));
            var result = report(h); assertFalse(result.text().contains(message.summary())); assertEquals(message, result.notice());
            assertFalse(result.status().enabled()); assertNull(result.status().nextCheck()); assertTrue(h.announcements.isEmpty());
            h.advance(43200); assertEquals(1, h.calls.get()); assertFalse(h.watch.enabled());
            var repeat = report(h); assertTrue(repeat.text().contains("暂无新消息")); assertEquals(message, repeat.notice());
            assertTrue(h.announcements.isEmpty()); assertNull(repeat.status().nextCheck());
        }
    }
    @Test void sourceFailureUsesTheHistoricalRecordAndIsExplicitAboutTheFailure() throws Exception {
        try (var h = new Harness(temp.resolve("offline"), new Time())) {
            var message = notice("10001", Kind.RESET, h.time.instant()); h.data.set(List.of(message)); h.start();
            var due = h.watch.status().nextCheck(); h.advance(61); h.failure.set(new IOException("synthetic unavailable"));
            var result = report(h); assertTrue(result.text().contains("没查成功")); assertTrue(result.text().contains("上次消息是"));
            assertEquals(message, result.notice()); assertFalse(result.text().contains(message.summary()));
            assertEquals(due, result.status().nextCheck()); assertEquals(1, h.announcements.size());
        }
    }
    @Test void noStoredHistoryIsReportedHonestlyForEmptyOrFailedChecks() throws Exception {
        try (var h = new Harness(temp.resolve("empty"), new Time())) {
            h.start(); h.advance(61); var empty = report(h); assertNull(empty.notice()); assertTrue(empty.text().contains("最近还没查到额度重置消息"));
            assertTrue(h.announcements.isEmpty()); h.advance(61); h.failure.set(new IOException("offline"));
            var failed = report(h); assertNull(failed.notice()); assertTrue(failed.text().contains("没查成功")); assertEquals("博士，这次没查成功。", failed.text()); assertFalse(failed.text().contains("上次消息是"));
        }
    }
    @Test void expiredPreviewRemainsAvailableAsHistoryAcrossFreshRemovalAndRestart() throws Exception {
        var time = new Time(); Path path = temp.resolve("history");
        var preview = pending("10001", time.instant(), time.instant().plusSeconds(3600));
        try (var h = new Harness(path, time)) {
            h.data.set(List.of(preview)); h.start(); h.advance(3601); h.data.set(List.of());
            var old = report(h); assertNull(old.status().latest()); assertEquals(preview, old.notice());
            assertTrue(old.text().contains("已过")); assertTrue(old.text().contains("暂无新日期")); assertEquals(1, h.announcements.size());
        }
        time.advance(61);
        try (var h = new Harness(path, time)) {
            h.start(); assertNull(h.watch.status().latest()); assertTrue(h.announcements.isEmpty());
            var old = report(h); assertEquals(preview, old.notice()); assertTrue(old.text().contains("已过")); assertFalse(old.text().contains(preview.summary()));
        }
    }
    @Test void removedFuturePreviewIsClearlyHistoricalAndCannotTriggerAutomaticReplay() throws Exception {
        try (var h = new Harness(temp.resolve("withdrawn"), new Time())) {
            var preview = pending("10001", h.time.instant(), h.time.instant().plusSeconds(86400));
            h.data.set(List.of(preview)); h.start(); h.advance(61); h.data.set(List.of());
            var historical = report(h); assertEquals(preview, historical.notice());
            assertTrue(historical.text().contains("尚未确认")); assertFalse(historical.text().contains("预计最晚"));
            h.advance(43200 - 61); assertEquals(1, h.announcements.size()); assertNull(h.watch.status().latest());
        }
    }
    @Test void anUnseenOldPostIsReadAsHistoryRatherThanNewNews() throws Exception {
        try (var h = new Harness(temp.resolve("old-post"), new Time())) {
            h.enable(false); var old = notice("10001", Kind.RESET, h.time.instant().minusSeconds(172800));
            h.data.set(List.of(old)); var result = report(h); assertEquals(old, result.notice());
            assertTrue(result.text().contains("暂无新消息")); assertFalse(result.text().contains("新消息是"));
            assertFalse(result.text().contains(old.summary())); assertTrue(h.announcements.isEmpty());
        }
    }
    @Test void manualReportCancellationCompletesQueuedRequestsOnClose() throws Exception {
        var h = new Harness(temp.resolve("closing"), new Time());
        try {
            h.start(); var future = h.watch.checkAndReport(); h.close(); assertTrue(future.isCancelled());
            assertTrue(h.watch.checkAndReport().isCancelled()); assertEquals(1, h.calls.get()); assertTrue(h.announcements.isEmpty());
        } finally { h.close(); }
    }
}
