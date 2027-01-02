package app.service;

import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** Opt-in numeric observations of a single utterance. Never accepts text, filenames or errors. */
final class SpeechTiming {
    enum Output { NONE, FILE, PCM }
    enum Outcome { DONE, FAILED, STOPPED, STOP_FAILED }
    record Sample(Outcome result, Output output, int fragments, long firstAudioMs, long firstPlayMs,
                  int gaps, long longestGapMs, long stopMs, long totalMs, long requestMs, long downloadEndMs) {
        Sample(Outcome result, Output output, int fragments, long firstAudioMs, long firstPlayMs,
               int gaps, long longestGapMs, long stopMs, long totalMs) {
            this(result, output, fragments, firstAudioMs, firstPlayMs, gaps, longestGapMs, stopMs, totalMs, -1, -1);
        }

        String line() {
            return "CLOSURE_SPEECH_TIMING result=" + result + " output=" + output
                    + " fragments=" + fragments + " firstAudioMs=" + firstAudioMs + " firstPlayMs=" + firstPlayMs
                    + " gaps=" + gaps + " longestGapMs=" + longestGapMs + " stopMs=" + stopMs + " totalMs=" + totalMs
                    + (requestMs < 0 ? "" : " requestMs=" + requestMs + " downloadEndMs=" + downloadEndMs);
        }
    }

    private final LongSupplier nanos;
    private final Consumer<Sample> sink;

    static SpeechTiming fromEnvironment() {
        return configured(System.getenv("CLOSURE_SPEECH_TIMING"), System::nanoTime,
                sample -> Thread.startVirtualThread(() -> System.out.println(sample.line())));
    }

    static SpeechTiming configured(String setting, LongSupplier nanos, Consumer<Sample> sink) {
        return new SpeechTiming(nanos, "true".equalsIgnoreCase(setting) ? sink : null);
    }

    private SpeechTiming(LongSupplier nanos, Consumer<Sample> sink) {
        this.nanos = nanos;
        this.sink = sink;
    }

    private static long ms(long start, long end) { return TimeUnit.NANOSECONDS.toMillis(end - start); }

    /** Each instance is owned by exactly one playback queue, including its delayed callbacks. */
    final class Turn implements VoiceAudioPlayer.Events {
        private final SpeechDiagnostics.Trace trace;
        private final long start;
        private Output output = Output.NONE;
        private int fragments, gaps;
        private long firstAudio = -1, firstPlay = -1, longestGap = -1;
        private long request = -1, downloadEnd = -1;
        private long pause, stop;
        private boolean paused, stopping, done;

        private Turn(SpeechDiagnostics.Trace trace) {
            this.trace = trace;
            start = now();
        }

        private long now() { return sink == null && trace == null ? 0 : nanos.getAsLong(); }

        private boolean active() { return (sink != null || trace != null) && !done && !stopping; }

        synchronized void requesting() {
            if (!active()) return;
            request = ms(start, now());
            if (trace != null) trace.requested();
        }

        synchronized void downloaded() {
            if (active()) downloadEnd = ms(start, now());
        }

        synchronized void received() {
            if (!active()) return;
            if (++fragments == 1) {
                firstAudio = ms(start, now());
                if (trace != null) trace.received();
            }
        }

        synchronized void output(boolean pcm) {
            if (active()) output = pcm ? Output.PCM : Output.FILE;
        }

        @Override public synchronized void started() {
            if (!active()) return;
            long time = now();
            if (firstPlay < 0) {
                firstPlay = ms(start, time);
                if (trace != null) trace.started(output == Output.PCM);
            }
            if (paused) {
                longestGap = Math.max(longestGap, ms(pause, time));
                gaps++;
                paused = false;
            }
        }

        @Override public synchronized void paused() {
            if (!active() || firstPlay < 0 || paused) return;
            paused = true;
            pause = now();
        }

        synchronized void complete(boolean success) {
            if (active()) emit(success ? Outcome.DONE : Outcome.FAILED);
        }

        synchronized void stopping() {
            if (!active()) return;
            stop = now();
            stopping = true;
        }

        synchronized void stopped(boolean success) {
            if (stopping && !done) emit(success ? Outcome.STOPPED : Outcome.STOP_FAILED);
        }

        private void emit(Outcome result) {
            done = true;
            long end = now();
            var sample = new Sample(result, output, fragments, firstAudio, firstPlay, gaps, longestGap,
                    result == Outcome.STOPPED ? ms(stop, end) : -1, ms(start, end), request, downloadEnd);
            if (trace != null) trace.ended(result, sample.stopMs());
            if (sink == null) return;
            try { sink.accept(sample); }
            catch (RuntimeException ignored) { /* Optional diagnostics cannot fail playback. */ }
        }
    }

    Turn begin() { return begin(null); }
    Turn begin(SpeechDiagnostics.Trace trace) { return new Turn(trace); }
}
