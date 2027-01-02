package app.service;

import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** Opt-in, process-local measurements for Lambda. Never holds messages, session IDs or audio. */
public final class SpeechDiagnostics {
    private static final SpeechDiagnostics LOCAL = new SpeechDiagnostics(System::nanoTime);
    public static final int LIMIT = 20;

    public enum State {
        WAITING("等待答复"), TEXT("仅文字"), PREPARING("准备朗读"), REQUESTED("等待音频"),
        RECEIVED("准备播放"), PLAYING("播放中"), DONE("播放完成"), STOPPED("已停止"),
        CHAT_FAILED("回复失败"), SPEECH_FAILED("朗读失败"), STOP_FAILED("停止失败");
        private final String display;
        State(String display) { this.display = display; }
        public String display() { return display; }
    }

    /** All milestones use the same submission instant. An absent event is -1, zero is a valid time. */
    public record Sample(long number, State state, long firstText, long ready, long speech, long request,
                         long audio, long play, long stopDuration, boolean pcm) {
        public long textWait() { return firstText < 0 || play < 0 ? -1 : Math.max(0, play - firstText); }
        public long requestWait() { return interval(request, audio); }
        public long playbackWait() { return interval(audio, play); }
        private static long interval(long from, long to) { return from < 0 || to < from ? -1 : to - from; }
    }

    private final LongSupplier nanos;
    private final ArrayDeque<Trace> recent = new ArrayDeque<>();
    private long sequence;
    private boolean enabled;

    SpeechDiagnostics(LongSupplier nanos) { this.nanos = nanos; }

    public static SpeechDiagnostics local() { return LOCAL; }
    public synchronized boolean enabled() { return enabled; }
    public synchronized void enable(boolean on) {
        if (!on) clear();
        enabled = on;
    }

    public synchronized void clear() {
        recent.forEach(Trace::detach);
        recent.clear();
    }

    public synchronized List<Sample> samples() {
        return recent.stream().map(Trace::sample).toList();
    }

    /** Duration of the current wait only. Never keep counting a stopped or superseded stage. */
    public synchronized long waitingMillis(Sample row) {
        for (Trace trace : recent) {
            if (trace.number == row.number()) return trace.waitingMillis(row);
        }
        return -1;
    }

    synchronized Trace begin() {
        if (!enabled) return null;
        if (recent.size() == LIMIT) recent.removeLast().detach();
        var trace = new Trace(++sequence);
        recent.addFirst(trace);
        return trace;
    }

    /** Passed down the exact reply's playback path. Out-of-order callbacks cannot update another reply. */
    public final class Trace {
        private final long number;
        private final long start = nanos.getAsLong();
        private long firstText = -1, ready = -1, speech = -1, request = -1, audio = -1, play = -1, stopDuration = -1;
        private State state = State.WAITING;
        private boolean pcm, detached;

        private Trace(long number) { this.number = number; }
        private long elapsed() { return TimeUnit.NANOSECONDS.toMillis(nanos.getAsLong() - start); }
        private synchronized void detach() { detached = true; }
        private synchronized Sample sample() {
            return new Sample(number, state, firstText, ready, speech, request, audio, play, stopDuration, pcm);
        }

        private synchronized long waitingMillis(Sample row) {
            if (detached || state != row.state()) return -1;
            long since = switch (state) {
                case WAITING -> 0;
                case PREPARING -> speech;
                case REQUESTED -> request;
                case RECEIVED -> audio;
                default -> -1;
            };
            return since < 0 ? -1 : elapsed() - since;
        }

        synchronized void firstText() {
            // The typewriter animation may display the first character after audio has already started.
            if (!detached && firstText < 0 && (state == State.WAITING || ready >= 0)) firstText = elapsed();
        }

        synchronized void ready() {
            if (detached || state != State.WAITING) return;
            ready = elapsed();
            state = State.TEXT;
        }

        synchronized void abandon(boolean failed) {
            if (!detached && state == State.WAITING) state = failed ? State.CHAT_FAILED : State.STOPPED;
        }

        synchronized void speaking() {
            if (detached || state != State.TEXT) return;
            speech = elapsed();
            state = State.PREPARING;
        }

        synchronized void requested() {
            if (detached || state != State.PREPARING) return;
            request = elapsed();
            state = State.REQUESTED;
        }

        synchronized void received() {
            if (detached || (state != State.PREPARING && state != State.REQUESTED)) return;
            audio = elapsed();
            state = State.RECEIVED;
        }

        synchronized void started(boolean streaming) {
            if (detached || state != State.RECEIVED) return;
            play = elapsed();
            pcm = streaming;
            state = State.PLAYING;
        }

        synchronized void ended(SpeechTiming.Outcome outcome, long stopMs) {
            if (detached || (state != State.PREPARING && state != State.REQUESTED
                    && state != State.RECEIVED && state != State.PLAYING)) return;
            stopDuration = stopMs;
            state = switch (outcome) {
                case DONE -> State.DONE;
                case FAILED -> State.SPEECH_FAILED;
                case STOPPED -> State.STOPPED;
                case STOP_FAILED -> State.STOP_FAILED;
            };
        }
    }
}
