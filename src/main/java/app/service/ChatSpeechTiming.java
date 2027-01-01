package app.service;

import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** Time to the first rendered character and to the validated reply, including any chat queue wait. */
public final class ChatSpeechTiming {
    private final LongSupplier nanos;
    private final Consumer<String> sink;
    private final long start;
    private long firstText = -1, replyReady = -1;
    private boolean emitted;

    public static ChatSpeechTiming fromEnvironment() {
        return new ChatSpeechTiming("true".equalsIgnoreCase(System.getenv("CLOSURE_SPEECH_TIMING")),
                System::nanoTime, System.out::println);
    }

    ChatSpeechTiming(boolean enabled, LongSupplier nanos, Consumer<String> sink) {
        this.nanos = nanos;
        this.sink = enabled ? sink : null;
        start = enabled ? nanos.getAsLong() : 0;
    }

    private long elapsed() { return TimeUnit.NANOSECONDS.toMillis(nanos.getAsLong() - start); }

    public synchronized void firstText() {
        if (sink == null || firstText >= 0) return;
        firstText = elapsed();
        emitIfReady();
    }

    public synchronized void replyReady() {
        if (sink == null || replyReady >= 0) return;
        replyReady = elapsed();
        emitIfReady();
    }

    private void emitIfReady() {
        if (emitted || firstText < 0 || replyReady < 0) return;
        emitted = true;
        try { sink.accept("CLOSURE_CHAT_TIMING firstTextMs=" + firstText + " replyReadyMs=" + replyReady); }
        catch (RuntimeException ignored) { /* Timing cannot interrupt a reply. */ }
    }
}
