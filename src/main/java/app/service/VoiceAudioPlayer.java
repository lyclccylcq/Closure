package app.service;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;

/**
 * 本地音频播放器抽象，方便语音编排测试避开 JavaFX MediaPlayer。
 */
public interface VoiceAudioPlayer {
    /** Actual output callbacks where available. Lack of support is distinct from zero delay. */
    interface Events {
        Events NONE = new Events() { };
        default void started() { }
        default void paused() { }
    }

    void play(Path audioFile);

    CompletableFuture<Void> playAndWait(Path audioFile);

    /** Optional continuous PCM path; simple/test players retain per-file behavior. */
    default VoiceAudioStream openStream(){return null;}

    default CompletableFuture<Void> playAndWait(Path audioFile, Events events) {
        return playAndWait(audioFile);
    }

    default VoiceAudioStream openStream(Events events) { return openStream(); }

    void stop();

    /** Completion means the player has processed the stop, not that a speaker is silent. */
    default CompletableFuture<Void> stopAndWait() {
        stop();
        return CompletableFuture.completedFuture(null);
    }
}
