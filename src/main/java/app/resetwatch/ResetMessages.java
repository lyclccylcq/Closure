package app.resetwatch;

import java.time.Clock;
import java.time.format.DateTimeFormatter;
import java.util.*;
import static app.resetwatch.ResetFeed.*;

/** Short public-announcement facts shared by the bubble, settings result and voice. */
public final class ResetMessages {
    private ResetMessages() { }
    public enum State { NEW, UNCHANGED, CACHED, FAILED }
    public static String automatic(Notice notice, Clock clock) { return "博士，" + fact(notice, clock, true); }
    public static String manual(Notice notice, Clock clock, State state, boolean current) {
        if (notice == null) return state == State.FAILED ? "博士，这次没查成功。" : "博士，最近还没查到 Tibo 的重要动态。";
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
        var subjects = new ArrayList<String>();
        items.stream().filter(n -> n.kind() == Kind.MODEL).findFirst()
                .ifPresent(n -> subjects.add(("新模型 " + TiboPosts.modelName(n.summary())).strip()));
        items.stream().filter(n -> n.kind() == Kind.TECH).findFirst()
                .ifPresent(n -> {
                    String topic = TiboPosts.technicalTopic(n.summary());
                    subjects.add(topic.isEmpty() ? "技术更新" : topic + "方面的技术更新");
                });
        if (items.stream().anyMatch(n -> n.kind() == Kind.USAGE)) subjects.add("用量调整");
        var reset = items.stream().filter(n -> !n.kind().post()).findFirst();
        StringBuilder text = new StringBuilder(lead(state));
        if (subjects.isEmpty()) {
            text.append("Tibo 有").append(items.size()).append("条额度动态。");
        } else {
            text.append("Tibo 有").append(items.size()).append("条动态，涉及")
                    .append(String.join("、", subjects)).append("。");
        }
        reset.ifPresent(n -> text.append(fact(n, clock, state != State.FAILED)));
        return text.toString();
    }

    public static String excerpt(Notice notice, Clock clock) {
        return notice.kind().post() ? notice.summary() : fact(notice, clock, true);
    }
    private static String fact(Notice notice, Clock clock, boolean current) {
        if (notice.kind() == Kind.PREVIEW) {
            if (notice.resetAt() == null) return "Tibo 有重置预告，日期还没确认。";
            String day = day(notice.resetAt(), clock);
            if (!notice.pendingAt(clock.instant())) return "上次预告的" + day + "已过，暂无新日期。";
            if (!current) return "上次预告最晚" + day + "重置，尚未确认。";
            return "Tibo 预计最晚" + day + "重置额度。";
        }
        return switch (notice.kind()) {
            case MODEL -> {
                String name = TiboPosts.modelName(notice.summary());
                yield name.isBlank() ? "Tibo 有新模型消息。" : "Tibo 介绍了新模型 " + name + "。";
            }
            case TECH -> {
                String topic = TiboPosts.technicalTopic(notice.summary());
                yield topic.isEmpty() ? "Tibo 有一条技术更新，详情在动态里。" : "Tibo 介绍了" + topic + "方面的更新。";
            }
            case USAGE -> "Tibo 说明了用量调整，具体范围请看原帖。";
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
