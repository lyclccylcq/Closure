package app.coach;

import app.util.JsonReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;

/** One explicit practice session. All times are monotonic milliseconds on the desktop. */
public final class Practice {
    public enum Event {
        START, START_SYNC, ACTIVE, BLUR, HIDDEN, EDITOR_FOCUS, EDITOR_BLUR, EDIT, RUN, SUBMIT, SAMPLE_OK, ACCEPTED,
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

    private enum Reading { OFF, WAITING_FOR_PAGE, TIMING, EDITOR }
    private static final long EDITOR_TIME = Duration.ofMinutes(1).toMillis();
    private static final long READING_TIME = Duration.ofMinutes(2).toMillis();
    private static final long QUIET = Duration.ofSeconds(20).toMillis();
    private static final long GRACE = Duration.ofSeconds(5).toMillis();
    private static final long COOLDOWN = Duration.ofMinutes(10).toMillis();
    private Reading reading = Reading.OFF;
    private Event pending, failure;
    private boolean active, edited, muted, completed, offered;
    private int failures, offers;
    private long quietSince;
    private Long lastOffer;
    private String status = "等你开始练习";

    public boolean active() { return active && !completed; }
    public boolean completed() { return completed; }
    public boolean muted() { return muted; }
    public boolean offered() { return offered; }
    public boolean reading() { return reading == Reading.TIMING || atEditor(); }
    public boolean atEditor() { return reading == Reading.EDITOR; }
    public String status() { return status; }

    public void accept(Event event, long now) {
        if (completed || event == Event.TICK) return;
        switch (event) {
            case START, START_SYNC -> {
                active = true;
                // The extension popup can still own focus when the connection opens.
                reading = Reading.WAITING_FOR_PAGE;
                status = "已连接，回到题页开始读题计时";
            }
            case ACTIVE -> {
                active = true;
                if (reading == Reading.WAITING_FOR_PAGE) {
                    reading = Reading.TIMING;
                    quietSince = now;
                }
                if (reading()) status = atEditor() ? "光标已进入编辑器" : "读题中";
                else if (pending == null) status = "陪练中";
            }
            case EDITOR_FOCUS, EDITOR_BLUR -> {
                if (!active || !reading() || atEditor() == (event == Event.EDITOR_FOCUS)) return;
                // Never carry time from one activity into another. Heartbeats and
                // repeated focus events leave both the clock and a first edit alone.
                reading = event == Event.EDITOR_FOCUS ? Reading.EDITOR : Reading.TIMING;
                quietSince = now;
                status = atEditor() ? "光标已进入编辑器" : "读题中";
            }
            case HIDDEN, BLUR, END -> {
                active = false;
                if (event == Event.END) reading = Reading.OFF;
                else if (reading()) reading = Reading.WAITING_FOR_PAGE;
                reset();
                status = reading == Reading.WAITING_FOR_PAGE ?
                        "读题计时已暂停，回到题页后重新计时" : "已暂停主动询问";
                completed = event == Event.END;
            }
            case EDIT -> {
                if (!active) return;
                reading = Reading.OFF;
                if (pending != null) reset(); // A result for the previous revision cannot diagnose this edit.
                edited = true;
                offered = false;
                quietSince = now;
                status = "正在编辑";
            }
            case RUN, SUBMIT -> {
                if (!active) return;
                reading = Reading.OFF;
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
        return active() && !muted && offers < 2 && !offered && pending == null
                && (reading() || edited || failures >= 3);
    }

    private long delay() { return atEditor() ? EDITOR_TIME : reading() ? READING_TIME : QUIET; }

    private boolean coolingDown(long now) { return lastOffer != null && now - lastOffer < COOLDOWN; }

    public String pauseStatus(long now) {
        if (muted) return "本题不再主动询问";
        if (offers >= 2) return "本题已提醒两次，可主动求助";
        if (coolingDown(now)) return "暂不打扰，可主动求助";
        int left = secondsLeft(now);
        if (reading()) return left > 0 ? left + " 秒后询问是否需要思路" : "等待空闲";
        return left > 0 ? "继续停笔 " + left + " 秒后询问" : "";
    }

    /** Count uninterrupted foreground reading or the quiet period after coding. */
    public int secondsLeft(long now) {
        if (!armed() || coolingDown(now)) return 0;
        return (int) Math.max(0, (delay() - (now - quietSince) + 999) / 1_000);
    }

    /** Allow a short busy spell, without replaying old pauses or interrupting a new edit. */
    public boolean offer(long now, boolean available) {
        if (!armed()) return false;
        long overdue = now - quietSince - delay();
        if (overdue < 0 || !available && overdue <= GRACE) return false;
        reading = Reading.OFF;
        reset();
        status = "陪练中";
        if (!available || overdue > GRACE || coolingDown(now)) return false;
        offered = true;
        offers++;
        lastOffer = now;
        return true;
    }

    /** An explicit "later" also applies to manual help, without consuming an automatic question. */
    public void defer(long now) {
        dismiss(now, false);
        lastOffer = now;
    }

    public void dismiss(long now, boolean forThisProblem) {
        if (offered) lastOffer = now;
        muted |= forThisProblem;
        if (reading != Reading.OFF) status = "陪练中";
        reading = Reading.OFF;
        reset();
    }

    /** Switching desktop focus is not a dismissal, a new edit, or a new submission. */
    public void restartAutomaticClock(long now) {
        if (completed) return;
        if (offered) lastOffer = now;
        clearPause();
        quietSince = now;
        if (pending == null && active && reading == Reading.OFF) status = "陪练中";
    }

    private void clearPause() {
        offered = edited = false;
        failures = 0;
        failure = null;
    }

    private void reset() {
        clearPause();
        pending = null;
    }
}
