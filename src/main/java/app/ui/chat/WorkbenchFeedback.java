package app.ui.chat;

import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.scene.media.AudioClip;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/** Short, optional UI cues. Account completion is triggered only after its owned speech ends. */
final class WorkbenchFeedback implements AutoCloseable {
    interface Player { void play(String cue); default void stop() {} }
    private final BooleanProperty enabled = new SimpleBooleanProperty(true);
    private final Player player;
    private final LongSupplier clock;
    private long lastClick = -1;
    private boolean closed;

    WorkbenchFeedback() { this(localPlayer(), System::nanoTime); }
    WorkbenchFeedback(Player player, LongSupplier clock) {
        this.player = player; this.clock = clock;
        enabled.addListener((property, before, value) -> { if (!value) player.stop(); });
    }
    BooleanProperty enabledProperty() { return enabled; }
    void click() {
        long now = clock.getAsLong();
        if (lastClick >= 0 && now - lastClick < 150_000_000L) return;
        if (!closed && enabled.get()) { lastClick = now; player.play("click"); }
    }
    void accountFinished() { if (!closed && enabled.get()) player.play("coin"); }
    @Override public void close() { if (!closed) { closed = true; player.stop(); } }

    private static Player localPlayer() {
        return new Player() {
            private final WorkbenchAssets assets = WorkbenchAssets.local();
            private final Map<String, AudioClip> clips = new HashMap<>();
            private final java.util.Set<String> unavailable = new java.util.HashSet<>();
            public void play(String cue) {
                if (Boolean.getBoolean("closure.uiSounds.silent") || unavailable.contains(cue)) return;
                try {
                    AudioClip clip = clips.get(cue);
                    if (clip == null) {
                        var file = assets.path(cue); if (file.isEmpty()) { unavailable.add(cue); return; }
                        clip = new AudioClip(file.get().toUri().toString()); clips.put(cue, clip);
                    }
                    clip.play(cue.equals("click") ? 0.10 : 0.08);
                } catch (RuntimeException | LinkageError unavailableAudio) { unavailable.add(cue); }
            }
            public void stop() { for (AudioClip clip : clips.values()) try { clip.stop(); } catch (RuntimeException ignored) { } }
        };
    }
}
