package app.service;

import javafx.application.Platform;
import javafx.scene.media.Media;
import javafx.scene.media.MediaPlayer;

import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** JavaFX for a file, or a single continuous PCM output line for a stream. */
public final class AudioPlayerService implements VoiceAudioPlayer {
    private static final Object FX_START_LOCK = new Object();
    private static volatile boolean fxStarted;

    interface Player {
        void play();
        void close(boolean stop);
    }

    @FunctionalInterface
    interface Factory {
        Player create(Path file, Runnable start, Runnable end, Consumer<Throwable> error);
    }

    private final Factory factory;
    private final Consumer<Runnable> dispatch;
    private volatile long generation;
    private PcmAudioStream currentStream;
    private long fileTicket;
    // Confined to the FX thread. Every callback also carries its own FileRun identity.
    private volatile FileRun current;

    public AudioPlayerService() {
        this(AudioPlayerService::createPlayer, AudioPlayerService::runOnFxThread);
    }

    AudioPlayerService(Factory factory, Consumer<Runnable> dispatch) {
        this.factory = factory;
        this.dispatch = dispatch;
    }

    private static Player createPlayer(Path file, Runnable start, Runnable end, Consumer<Throwable> error) {
        var player = new MediaPlayer(new Media(file.toUri().toString()));
        player.setOnPlaying(start);
        player.setOnEndOfMedia(end);
        player.setOnError(() -> error.accept(player.getError()));
        return new Player() {
            public void play() { player.play(); }
            public void close(boolean stop) {
                try { if (stop) player.stop(); }
                finally { player.dispose(); }
            }
        };
    }

    private record Switch(long ticket, PcmAudioStream old, boolean files) { }

    private synchronized Switch replace(PcmAudioStream stream, boolean file) {
        var request = new Switch(++generation, currentStream, fileTicket != 0 || current != null);
        currentStream = stream;
        if (file) fileTicket = generation;
        return request;
    }

    @Override public void play(Path audioFile) { playAndWait(audioFile); }

    @Override public CompletableFuture<Void> playAndWait(Path file) { return playAndWait(file, Events.NONE); }

    @Override public CompletableFuture<Void> playAndWait(Path file, Events events) {
        Objects.requireNonNull(file);
        var request = replace(null, true);
        var run = new FileRun(request.ticket(), events);
        run.result.whenComplete((unused, error) -> {
            synchronized (this) {
                if (fileTicket == run.ticket && current != run) fileTicket = 0;
            }
        });
        try {
            if (request.old() != null) request.old().cancel();
            dispatch.accept(() -> run.open(file));
        } catch (RuntimeException failed) { run.result.completeExceptionally(failed); }
        return run.result;
    }

    @Override public void stop() { stopAndWait(); }

    @Override public CompletableFuture<Void> stopAndWait() { return retire(replace(null, false)); }

    @Override public VoiceAudioStream openStream() { return openStream(Events.NONE); }

    @Override public VoiceAudioStream openStream(Events events) {
        var stream = new PcmAudioStream(events);
        retire(replace(stream, false));
        return stream;
    }

    private CompletableFuture<Void> retire(Switch request) {
        var cleared = new CompletableFuture<Void>();
        try {
            if (request.old() != null) request.old().cancel();
            if (!request.files()) cleared.complete(null);
            else dispatch.accept(() -> {
                try {
                    stopBefore(request.ticket());
                    cleared.complete(null);
                } catch (RuntimeException failure) { cleared.completeExceptionally(failure); }
            });
        } catch (RuntimeException failure) { cleared.completeExceptionally(failure); }
        return cleared;
    }

    private void stopBefore(long ticket) {
        var old = current;
        if (old == null || old.ticket >= ticket) return;
        current = null;
        try { old.player.close(true); }
        finally { old.result.cancel(false); }
    }

    private final class FileRun {
        final long ticket;
        final Events events;
        final CompletableFuture<Void> result = new CompletableFuture<>();
        Player player;

        FileRun(long ticket, Events events) {
            this.ticket = ticket;
            this.events = events;
        }

        void open(Path file) {
            try {
                stopBefore(ticket);
                if (ticket != generation) { result.cancel(false); return; }
                player = factory.create(file, () -> {
                    if (ownsPlayer()) events.started();
                }, () -> finish(null), error -> finish(error != null ? error : new IllegalStateException("语音播放失败")));
                current = this;
                if (ticket != generation) { stopBefore(generation); return; }
                player.play();
            } catch (RuntimeException failure) {
                if (current == this) finish(failure);
                else result.completeExceptionally(failure);
            }
        }

        private boolean ownsPlayer() { return current == this && generation == ticket; }

        private void finish(Throwable failure) {
            if (!ownsPlayer()) return;
            current = null;
            if (failure == null) events.paused();
            try { player.close(false); }
            catch (RuntimeException closing) { if (failure == null) failure = closing; }
            if (failure == null) result.complete(null);
            else result.completeExceptionally(failure);
        }
    }

    private static void runOnFxThread(Runnable action) {
        ensureFxStarted();
        if (Platform.isFxApplicationThread()) {
            action.run();
        } else {
            Platform.runLater(action);
        }
    }

    private static void ensureFxStarted() {
        synchronized (FX_START_LOCK) {
            if (fxStarted) {
                return;
            }

            try {
                Platform.startup(() -> Platform.setImplicitExit(false));
            } catch (IllegalStateException exception) {
                Platform.setImplicitExit(false);
            }

            fxStarted = true;
        }
    }
}
