package app.service;

import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** Time to the first rendered character and to the validated reply, including any chat queue wait. */
public final class ChatSpeechTiming {
    private final LongSupplier nanos;
    private final Consumer<String> sink;
    private final SpeechDiagnostics.Trace trace;
    private final long start;
    private long firstText = -1, replyReady = -1;
    private boolean emitted;

    public static ChatSpeechTiming fromEnvironment() {
        return forChat(false);
    }

    public static ChatSpeechTiming forChat(boolean persistent) {
        return new ChatSpeechTiming("true".equalsIgnoreCase(System.getenv("CLOSURE_SPEECH_TIMING")),
                System::nanoTime, System.out::println, persistent ? SpeechDiagnostics.local().begin() : null);
    }

    ChatSpeechTiming(boolean enabled, LongSupplier nanos, Consumer<String> sink) {
        this(enabled, nanos, sink, null);
    }

    ChatSpeechTiming(boolean enabled, LongSupplier nanos, Consumer<String> sink, SpeechDiagnostics.Trace trace) {
        this.nanos = nanos;
        this.trace = trace;
        this.sink = enabled ? sink : null;
        start = enabled ? nanos.getAsLong() : 0;
    }

    private long elapsed() { return TimeUnit.NANOSECONDS.toMillis(nanos.getAsLong() - start); }

    public synchronized void firstText() {
        if (trace != null) trace.firstText();
        if (sink == null || firstText >= 0) return;
        firstText = elapsed();
        emitIfReady();
    }

    public synchronized void replyReady() {
        if (trace != null) trace.ready();
        if (sink == null || replyReady >= 0) return;
        replyReady = elapsed();
        emitIfReady();
    }

    SpeechDiagnostics.Trace trace() { return trace; }

    public void abandon(boolean failed) {
        if (trace != null) trace.abandon(failed);
    }

    private void emitIfReady() {
        if (emitted || firstText < 0 || replyReady < 0) return;
        emitted = true;
        try { sink.accept("CLOSURE_CHAT_TIMING firstTextMs=" + firstText + " replyReadyMs=" + replyReady); }
        catch (RuntimeException ignored) { /* Timing cannot interrupt a reply. */ }
    }
}
