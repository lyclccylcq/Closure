package app.coach;

import app.util.JsonReader;
import java.time.Duration;
import java.util.Set;

/** One explicit practice session. All times are monotonic milliseconds on the desktop. */
public final class Practice {
    public enum Event {
        START, ACTIVE, BLUR, HIDDEN, EDIT, RUN, SUBMIT, SAMPLE_OK, ACCEPTED,
        WRONG, COMPILE, RUNTIME, LIMIT, UNKNOWN, TICK, END
    }

    public record Signal(String problem, Event event) {
        public Signal {
            if (!problem.matches("[a-z0-9][a-z0-9-]{0,159}") || event == null)
                throw new IllegalArgumentException("无效的练习事件");
        }

        public static Signal parse(String json) {
            var fields = JsonReader.read(json);
            if (!fields.keySet().equals(Set.of("problem", "event"))) throw JsonReader.invalid();
            return new Signal(JsonReader.string(fields.get("problem")),
                    Event.valueOf(JsonReader.string(fields.get("event"))));
        }
    }

    private static final long QUIET = Duration.ofSeconds(20).toMillis();
    private static final long COOLDOWN = Duration.ofMinutes(10).toMillis();
    private Event pending, failure;
    private boolean active, edited, muted, completed, offered;
    private int failures, offers;
    private long failedAt, lastOffer;
    private String status = "等你开始练习";

    public boolean active() { return active && !completed; }
    public boolean completed() { return completed; }
    public boolean muted() { return muted; }
    public boolean offered() { return offered; }
    public String status() { return status; }

    public void accept(Event event, long now) {
        if (completed || event == Event.TICK) return;
        switch (event) {
            case ACTIVE, START -> {
                active = true;
                status = "陪练中";
            }
            case HIDDEN, BLUR, END -> {
                active = false;
                reset();
                status = "已暂停主动询问";
                completed = event == Event.END;
            }
            case EDIT -> {
                if (!active) return;
                if (pending != null) reset(); // A result for the previous revision cannot diagnose this edit.
                edited = true;
                offered = false;
                status = "正在编辑";
            }
            case RUN, SUBMIT -> {
                if (!active) return;
                if (pending != null) reset();
                pending = event;
                offered = false;
                status = "等待结果";
            }
            case ACCEPTED, SAMPLE_OK, WRONG, COMPILE, RUNTIME, LIMIT, UNKNOWN -> {
                if (!active || pending == null) return;
                boolean submitted = pending == Event.SUBMIT;
                pending = null;
                if (event == Event.ACCEPTED || event == Event.SAMPLE_OK || event == Event.UNKNOWN) {
                    reset();
                    completed = submitted && event == Event.ACCEPTED;
                    status = completed ? "提交通过，已结束本题" :
                            event == Event.SAMPLE_OK && !submitted ? "样例通过" : "结果待确认";
                    return;
                }
                failures = failure == event && edited ? failures + 1 : 1;
                failure = event;
                edited = false;
                failedAt = now;
                status = switch (event) {
                    case WRONG -> "答案有差异";
                    case COMPILE -> "编译错误";
                    case RUNTIME -> "运行错误";
                    default -> "超出限制";
                };
            }
            default -> { }
        }
    }

    /** Consume an offer once. A missed opportunity is never queued up for later. */
    public boolean offer(long now, boolean available) {
        if (!active() || muted || offers >= 2 || offered || pending != null || edited ||
                failures < 3 || now - failedAt < QUIET) return false;
        reset();
        if (!available || now - failedAt > QUIET + 5_000 ||
                offers > 0 && now - lastOffer < COOLDOWN) return false;
        offered = true;
        offers++;
        lastOffer = now;
        return true;
    }

    public void dismiss(long now, boolean forThisProblem) {
        if (offered) lastOffer = now;
        muted |= forThisProblem;
        reset();
    }

    private void reset() {
        offered = edited = false;
        failures = 0;
        pending = failure = null;
    }
}
