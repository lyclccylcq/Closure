package app.coach;

import app.ai.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** One explicitly confirmed turn at a time. Call from the UI thread, including the result callback. */
public final class HintSession implements AutoCloseable {
    private final Supplier<AiModelClient> factory;
    private final Executor ui;
    private Attempt current;
    private boolean closed;

    public HintSession(Executor ui) {
        this(ui, () -> new OpenAiCompatibleChatClient(AiModelConfig.fromEnvironment()));
    }

    public HintSession(Executor ui, Supplier<AiModelClient> factory) {
        this.ui = ui;
        this.factory = factory;
    }

    public void confirm(Hint.Material material, Consumer<Hint> show) {
        if (closed) throw new IllegalStateException("本次陪练已结束");
        cancel();
        Attempt attempt = new Attempt();
        current = attempt;
        attempt.response.orTimeout(30, TimeUnit.SECONDS).handle((raw, error) -> {
            attempt.stop();
            if (error == null) {
                try { return material.classify(raw); }
                catch (RuntimeException invalid) { /* No arbitrary text can cross into the UI. */ }
            }
            return material.general();
        }).thenAcceptAsync(hint -> {
            if (current != attempt) return;
            current = null;
            show.accept(hint);
        }, ui);
        Thread.startVirtualThread(() -> attempt.start(factory, material));
    }

    public void cancel() {
        Attempt old = current;
        current = null;
        if (old != null) old.response.cancel(false);
    }

    @Override public void close() {
        closed = true;
        cancel();
    }

    private static final class Attempt implements AiStreamListener {
        final CompletableFuture<String> response = new CompletableFuture<>();
        final StringBuilder raw = new StringBuilder();
        private AiModelClient client;
        private AiStreamCall call;

        void start(Supplier<AiModelClient> factory, Hint.Material material) {
            try {
                if (response.isDone()) return;
                AiModelClient created = factory.get();
                synchronized (this) {
                    if (response.isDone()) { created.close(); return; }
                    client = created;
                }
                if (response.isDone()) return;
                AiStreamCall started = created.streamChatCancellable(material.request(), this);
                synchronized (this) {
                    if (response.isDone()) started.cancel();
                    else call = started;
                }
            } catch (RuntimeException failed) { onError(failed); }
        }

        synchronized void stop() {
            AiStreamCall activeCall = call;
            AiModelClient activeClient = client;
            Thread.startVirtualThread(() -> {
                try { if (activeCall != null) activeCall.cancel(); }
                finally { if (activeClient != null) activeClient.close(); }
            });
        }

        @Override public synchronized void onToken(String token) {
            if (response.isDone()) return;
            if (token == null || token.length() > 256 - raw.length()) {
                response.completeExceptionally(new IllegalArgumentException());
            } else raw.append(token);
        }

        @Override public synchronized void onComplete() { response.complete(raw.toString()); }
        @Override public void onError(Throwable error) { response.completeExceptionally(error); }
    }
}
