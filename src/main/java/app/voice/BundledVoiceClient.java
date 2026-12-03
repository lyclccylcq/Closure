package app.voice;

import app.voice.model.FileTtsAudioResult;
import app.voice.model.TtsAudioResult;
import app.voice.model.TtsRequest;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** A finite recording provider. It never synthesizes arbitrary text or accesses a network. */
public final class BundledVoiceClient implements VoiceSynthesisClient {
    private final BundledFixedPhrases phrases = new BundledFixedPhrases();
    private final Throwable dynamicUnavailable;

    public BundledVoiceClient(Throwable dynamicUnavailable) {
        this.dynamicUnavailable = Objects.requireNonNull(dynamicUnavailable, "dynamicUnavailable");
    }

    @Override
    public CompletableFuture<Void> checkAvailable() { return CompletableFuture.completedFuture(null); }

    @Override
    public CompletableFuture<Void> initializeModels() { return CompletableFuture.completedFuture(null); }

    @Override
    public CompletableFuture<TtsAudioResult> synthesize(TtsRequest request) {
        return CompletableFuture.failedFuture(dynamicUnavailable);
    }

    @Override
    public CompletableFuture<Void> synthesizeFixedPhraseStream(TtsRequest request, Consumer<TtsAudioResult> consumer) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(consumer, "consumer");
        if (!phrases.containsText(request.getText())) return CompletableFuture.failedFuture(BundledFixedPhrases.unavailable());
        return deliver(phrases.render(BundledFixedPhrases.identity(request.getText()), null), consumer);
    }

    /** Serializes cancellation with delivery, so a late resource load can never start cancelled playback. */
    static CompletableFuture<Void> deliver(CompletableFuture<TtsAudioResult> rendered,
                                           Consumer<TtsAudioResult> consumer) {
        Object lock = new Object();
        CompletableFuture<Void> delivered = new CompletableFuture<>() {
            @Override public boolean cancel(boolean interrupt) {
                synchronized (lock) { return super.cancel(interrupt); }
            }
        };
        delivered.whenComplete((unused, error) -> { if (error != null) rendered.cancel(true); });
        rendered.whenComplete((audio, error) -> {
            synchronized (lock) {
                if (error != null) delivered.completeExceptionally(error);
                else if (delivered.isDone()) delete(audio);
                else {
                    try {
                        consumer.accept(audio);
                        delivered.complete(null);
                    } catch (RuntimeException | Error exception) {
                        delete(audio);
                        delivered.completeExceptionally(exception);
                    }
                }
            }
        });
        return delivered;
    }

    private static void delete(TtsAudioResult audio) {
        if (audio instanceof FileTtsAudioResult file) BundledFixedPhrases.deleteQuietly(file.getAudioFile());
    }
}
