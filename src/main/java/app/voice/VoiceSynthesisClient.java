package app.voice;

import app.voice.model.TtsRequest;
import app.voice.model.TtsAudioResult;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * TTS 客户端抽象，方便 SpeechService 在测试中替换真实 GPT-SoVITS HTTP 调用。
 */
public interface VoiceSynthesisClient {
    CompletableFuture<Void> checkAvailable();

    CompletableFuture<Void> initializeModels();

    CompletableFuture<TtsAudioResult> synthesize(TtsRequest request);

    /** Streaming WAV fragments and raw PCM are distinct playback contracts. */
    default boolean supportsStreaming() { return false; }

    @FunctionalInterface
    interface PcmSink {
        /** Takes ownership of complete mono PCM16 little-endian frames, in order. */
        CompletableFuture<Void> append(byte[] samples, int sampleRate);
    }

    default boolean supportsPcmStreaming() { return false; }

    /** Completes at validated network EOF. The player drains separately. */
    default CompletableFuture<Void> synthesizePcm(TtsRequest request, PcmSink sink) {
        return CompletableFuture.failedFuture(new UnsupportedOperationException("PCM streaming unavailable"));
    }

    /** Only a local whole-file backend may opt into multiple sequential requests. */
    default boolean supportsSentenceSynthesis() { return false; }

    /** The consumer owns each delivered fragment, including temporary-file cleanup. */
    default CompletableFuture<Void> synthesizeStream(TtsRequest request, Consumer<TtsAudioResult> consumer) {
        return synthesize(request).thenAccept(consumer);
    }

    /** Only callers with a fixed, public UI phrase opt in to audio reuse. */
    default CompletableFuture<Void> synthesizeFixedPhraseStream(TtsRequest request, Consumer<TtsAudioResult> consumer) {
        return synthesizeStream(request, consumer);
    }
}
