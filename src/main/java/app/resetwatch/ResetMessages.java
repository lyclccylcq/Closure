package app.resetwatch;

import java.time.Clock;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import static app.resetwatch.ResetFeed.*;

/** Short public-announcement facts shared by the bubble, settings result and voice. */
public final class ResetMessages {
    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter HOUR = DateTimeFormatter.ofPattern("M月d日H点", Locale.CHINA);
    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("M月d日H点mm分", Locale.CHINA);
    private ResetMessages() { }
    public enum State { NEW, UNCHANGED, CACHED, FAILED }
    public static String automatic(Notice notice, Clock clock) { return "博士，" + fact(notice, clock, true); }
    public static String manual(Notice notice, Clock clock, State state, boolean current) {
        if (notice == null) return state == State.FAILED ? "博士，这次没查成功。" : "博士，最近还没查到额度重置消息。";
        return lead(state) + fact(notice, clock, current && state != State.FAILED);
    }
    private static String lead(State state) {
        return switch (state) {
            case NEW -> "博士，";
            case UNCHANGED -> "博士，暂无新消息。";
            case CACHED -> "博士，上次消息是：";
            case FAILED -> "博士，没查成功。上次消息是：";
        };
    }

    /** One short utterance per poll. Never send excerpts, handles or URLs to speech. */
    public static String digest(List<Notice> items, Clock clock, State state) {
        if (items.size() == 1) return manual(items.getFirst(), clock, state, true);
        return lead(state) + "有" + items.size() + "条额度重置消息。" + fact(items.getFirst(), clock, state != State.FAILED);
    }

    public static String excerpt(Notice notice, Clock clock) {
        return fact(notice, clock, true);
    }
    private static String fact(Notice notice, Clock clock, boolean current) {
        if (notice.kind() == Kind.PREVIEW) {
            if (notice.resetAt() == null) return "Tibo 有重置预告，日期还没确认。";
            String when;
            if (notice.timing() == Timing.STANDARD) {
                when = day(notice.resetAt(), clock);
            } else {
                var beijing = notice.resetAt().atZone(BEIJING);
                when = "北京时间" + beijing.format(beijing.getMinute() == 0 ? HOUR : MINUTE);
            }
            if (!notice.pendingAt(clock.instant())) return "上次预告的" + when + "已过，暂无新日期。";
            String by = switch (notice.timing()) {
                case STANDARD -> "最晚";
                case POST_BY -> "最晚在";
                case POST_AT -> "在";
            };
            if (!current) return "上次预告" + by + when + "重置，尚未确认。";
            return "Tibo 预计" + by + when + "重置额度。";
        }
        return switch (notice.kind()) {
            case RESET -> "Tibo 已在" + day(notice.at(), clock) + "公告额度重置。";
            case BANKED_ANNOUNCED -> "Tibo 已公告新的额度补给。";
            case BANKED_ARRIVING -> "Tibo 的额度补给正在发放。";
            case BANKED_AVAILABLE -> "Tibo 的额度补给已上线。";
            default -> throw new IllegalArgumentException();
        };
    }
    public static String day(java.time.Instant instant, Clock clock) {
        return instant.atZone(clock.getZone()).format(DateTimeFormatter.ofPattern("M月d日"));
    }
}
