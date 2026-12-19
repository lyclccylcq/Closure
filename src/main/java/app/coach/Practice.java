package app.coach;

import app.util.JsonReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;

/** One explicit practice session. All times are monotonic milliseconds on the desktop. */
public final class Practice {
    public enum Event {
        START, START_SYNC, ACTIVE, BLUR, HIDDEN, EDIT, RUN, SUBMIT, SAMPLE_OK, ACCEPTED,
        WRONG, COMPILE, RUNTIME, LIMIT, UNKNOWN, TICK, END, SOURCE, UNAVAILABLE, TOO_LONG;

        public boolean opens() { return this == START || this == START_SYNC; }
        public boolean snapshot() { return this == SOURCE || this == UNAVAILABLE || this == TOO_LONG; }
    }

    public static final int MAX_CODE = 12_000;

    public record Signal(String problem, Event event, String code) {
        public Signal(String problem, Event event) { this(problem, event, null); }

        public Signal {
            if (!problem.matches("[a-z0-9][a-z0-9-]{0,159}") || event == null
                    || (event == Event.SOURCE) != (code != null)
                    || code != null && (code.length() > MAX_CODE || code.indexOf('\0') >= 0
                         || !StandardCharsets.UTF_8.newEncoder().canEncode(code)))
                throw new IllegalArgumentException("无效的练习事件");
        }

        @Override public String toString() { return "Signal[" + event + "]"; }

        public static Signal parse(String json) {
            var fields = JsonReader.read(json);
            var event = Event.valueOf(JsonReader.string(fields.get("event")));
            boolean hasCode = event == Event.SOURCE;
            if (!fields.keySet().equals(hasCode ? Set.of("problem", "event", "code") : Set.of("problem", "event")))
                throw JsonReader.invalid();
            return new Signal(JsonReader.string(fields.get("problem")), event,
                    hasCode ? JsonReader.string(fields.get("code")) : null);
        }
    }

    private static final long QUIET = Duration.ofSeconds(20).toMillis();
    private static final long COOLDOWN = Duration.ofMinutes(10).toMillis();
    private Event pending, failure;
    private boolean active, edited, muted, completed, offered;
    private int failures, offers;
    private long quietSince, lastOffer;
    private String status = "等你开始练习";

    public boolean active() { return active && !completed; }
    public boolean completed() { return completed; }
    public boolean muted() { return muted; }
    public boolean offered() { return offered; }
    public String status() { return status; }

    public void accept(Event event, long now) {
        if (completed || event == Event.TICK) return;
        switch (event) {
            case ACTIVE, START, START_SYNC -> {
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
                quietSince = now;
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
                quietSince = now;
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

    private boolean armed() {
        return active() && !muted && offers < 2 && !offered && pending == null && (edited || failures >= 3);
    }

    public String pauseStatus(long now) {
        if (muted) return "本题不再主动询问";
        if (offers >= 2) return "本题已提醒两次，可主动求助";
        if (offers > 0 && now - lastOffer < COOLDOWN) return "暂不打扰，可主动求助";
        int left = secondsLeft(now);
        return left > 0 ? "继续停笔 " + left + " 秒后询问" : "";
    }

    /** Countdown after the last edit or qualifying result, never after loading or a heartbeat. */
    public int secondsLeft(long now) {
        if (!armed() || offers > 0 && now - lastOffer < COOLDOWN) return 0;
        return (int) Math.max(0, (QUIET - (now - quietSince) + 999) / 1_000);
    }

    /** Consume an offer once. A missed opportunity is never queued up for later. */
    public boolean offer(long now, boolean available) {
        if (!armed() || now - quietSince < QUIET) return false;
        reset();
        status = "陪练中";
        if (!available || now - quietSince > QUIET + 5_000 ||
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
