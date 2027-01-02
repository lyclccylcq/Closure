package app.service;

import app.voice.model.VoiceProfile;

import java.util.concurrent.CompletableFuture;

/**
 * 聊天朗读只依赖这个小接口，测试时不用启动真实 GPT-SoVITS 或 JavaFX MediaPlayer。
 */
public interface AssistantSpeechService {
    default CompletableFuture<Void> warmUp(VoiceProfile profile) {
        return CompletableFuture.completedFuture(null);
    }

    /** Prevent queued preparation from starting another synthesis after the pet is muted. */
    default void cancelWarmUp() {}

    CompletableFuture<Void> speak(String text, VoiceProfile profile);

    default CompletableFuture<Void> speak(String text, VoiceProfile profile, SpeechDiagnostics.Trace trace) {
        var result = speak(text, profile);
        if (trace != null) result.whenComplete((unused, error) ->
                trace.ended(error == null ? SpeechTiming.Outcome.DONE : SpeechTiming.Outcome.FAILED, -1));
        return result;
    }

    /** Fixed UI phrases may reuse audio; local providers retain ordinary speech behavior. */
    default CompletableFuture<Void> speakFixedPhrase(String text, VoiceProfile profile) {
        return speak(text, profile);
    }

    void stop();
}
