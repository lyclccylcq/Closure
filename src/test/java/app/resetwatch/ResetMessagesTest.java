package app.resetwatch;

import org.junit.jupiter.api.Test;
import java.time.*;
import static app.resetwatch.ResetFeed.*;
import static app.resetwatch.ResetWatchTest.notice;
import static org.junit.jupiter.api.Assertions.*;

class ResetMessagesTest {
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-02T10:00:00Z"), ZoneId.of("Asia/Shanghai"));
    private Notice preview(Instant target) {
        var post = notice("10001", Kind.PREVIEW, Instant.parse("2026-12-01T00:00:00Z"));
        return new Notice(post.id(), post.kind(), post.at(), "很长的原文，明天重置，不能当作结构化日期。", post.url(), target);
    }
    @Test void futureSpeechUsesLocalResetDateRatherThanPostingDateOrRawSummary() {
        var value = preview(Instant.parse("2026-12-02T23:00:00Z"));
        assertEquals("博士，Tibo 预计最晚12月3日重置额度。", ResetMessages.automatic(value, clock));
        assertFalse(ResetMessages.automatic(value, clock).contains(value.summary()));
        assertEquals("博士，Tibo 预计最晚12月2日重置额度。", ResetMessages.automatic(value, clock.withZone(ZoneOffset.UTC)));
    }
    @Test void unknownTimeNeverGuessesFromThePostOrNaturalLanguage() {
        assertEquals("博士，Tibo 有重置预告，日期还没确认。", ResetMessages.automatic(preview(null), clock));
    }
    @Test void historicalExpiredAndFailedResultsStayShortAndQualified() {
        var pending = preview(Instant.parse("2026-12-03T00:00:00Z"));
        String historical = ResetMessages.manual(pending, clock, ResetMessages.State.UNCHANGED, false);
        assertTrue(historical.contains("暂无新消息")); assertTrue(historical.contains("12月3日")); assertTrue(historical.contains("尚未确认"));
        assertFalse(historical.contains("Tibo 预计"));
        String failed = ResetMessages.manual(pending, clock, ResetMessages.State.FAILED, true);
        assertTrue(failed.contains("没查成功")); assertTrue(failed.contains("上次")); assertFalse(failed.contains("Tibo 预计"));
        var expired = preview(Instant.parse("2026-12-02T09:00:00Z"));
        assertTrue(ResetMessages.manual(expired, clock, ResetMessages.State.CACHED, false).contains("12月2日已过"));
        for (var state : ResetMessages.State.values()) assertTrue(ResetMessages.manual(pending, clock, state, true).length() < 65);
    }
    @Test void completionAndBankedStatesDoNotInventFuturePromises() {
        var reset = notice("10001", Kind.RESET, clock.instant());
        assertEquals("博士，Tibo 已在12月2日公告额度重置。", ResetMessages.automatic(reset, clock));
        for (var kind : new Kind[]{Kind.BANKED_ANNOUNCED, Kind.BANKED_ARRIVING, Kind.BANKED_AVAILABLE}) {
            String text = ResetMessages.automatic(notice("10001", kind, clock.instant()), clock);
            assertTrue(text.length() < 35); assertFalse(text.contains("最晚")); assertFalse(text.contains("合成通知"));
        }
    }
    @Test void emptyResultsAreHonestAndYearBoundaryUsesTheTargetDay() {
        assertEquals("博士，最近还没查到 Tibo 的重要动态。", ResetMessages.manual(null, clock, ResetMessages.State.UNCHANGED, false));
        assertEquals("博士，这次没查成功。", ResetMessages.manual(null, clock, ResetMessages.State.FAILED, false));
        var post = notice("10001", Kind.PREVIEW, Instant.parse("2026-12-31T10:00:00Z"));
        var value = new Notice(post.id(), post.kind(), post.at(), post.summary(), post.url(), Instant.parse("2026-12-31T23:00:00Z"));
        assertTrue(ResetMessages.automatic(value, Clock.fixed(post.at(), clock.getZone())).contains("1月1日"));
    }
}
