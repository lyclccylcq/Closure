package app.service;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/** No toolkit or sound device. Deliver queued FX actions and callbacks in adversarial orders. */
class AudioPlayerServiceTest {
    static final class Device implements AudioPlayerService.Player {
        final Runnable start, end;
        final Consumer<Throwable> error;
        int plays, disposals, stops;
        boolean throwOnPlay;
        Device(Runnable start, Runnable end, Consumer<Throwable> error) {
            this.start = start;
            this.end = end;
            this.error = error;
        }

        @Override public void play() {
            plays++;
            if (throwOnPlay) throw new IllegalStateException("fixture failed");
        }

        @Override public void close(boolean stop) {
            disposals++;
            if (stop) {
                stops++;
                end.run(); // synchronous media callback caused by stopping
            }
        }
    }

    final ArrayDeque<Runnable> queue = new ArrayDeque<>();
    final List<Device> outputs = new ArrayList<>();
    final List<String> calls = new ArrayList<>();
    final VoiceAudioPlayer.Events events = new VoiceAudioPlayer.Events() {
        @Override public void started() { calls.add("start"); }
        @Override public void paused() { calls.add("end"); }
    };
    final AudioPlayerService player = new AudioPlayerService((path, start, end, error) -> {
        var device = new Device(start, end, error);
        device.throwOnPlay = path.toString().equals("bad");
        outputs.add(device);
        return device;
    }, queue::add);

    @Test void stoppingBeforeFxDispatchNeverOpensTheQueuedMedia() {
        var speech = player.playAndWait(Path.of("never"), events);
        var stop = player.stopAndWait();
        assertFalse(stop.isDone());
        queue.removeFirst().run();
        assertTrue(speech.isCancelled());
        assertTrue(outputs.isEmpty());
        queue.removeFirst().run();
        stop.join();
        assertTrue(calls.isEmpty());
    }

    @Test void lateCallbacksAndAnOldStopCannotClearTheNewPlaybackOrItsCompletion() {
        var first = player.playAndWait(Path.of("one"), events);
        queue.removeFirst().run();
        var old = outputs.getFirst();
        old.start.run();
        var stop = player.stopAndWait();
        var next = player.playAndWait(Path.of("two"), events);
        queue.removeLast().run(); // New direct FX action before an older runLater.
        assertTrue(first.isCancelled());
        assertEquals(1, old.stops);
        var current = outputs.getLast();
        current.start.run();
        queue.removeFirst().run();
        stop.join();
        old.start.run();
        old.error.accept(new IllegalStateException());
        old.end.run();
        assertFalse(next.isDone());
        assertEquals(0, current.disposals);
        var latest = player.stopAndWait();
        assertFalse(latest.isDone());
        queue.removeFirst().run();
        latest.join();
        assertTrue(next.isCancelled());
        assertEquals(1, current.stops);
        assertEquals(1, old.disposals);
        assertEquals(List.of("start", "start"), calls);
    }

    @Test void lateQueuedPlayCannotStopNewerPlaybackAndEachFileFinishesOnce() {
        var early = player.playAndWait(Path.of("early"), events);
        var latest = player.playAndWait(Path.of("latest"), events);
        queue.removeLast().run();
        queue.removeFirst().run();
        assertTrue(early.isCancelled());
        assertEquals(1, outputs.size());
        var device = outputs.getFirst();
        device.start.run();
        device.end.run();
        device.end.run();
        device.error.accept(null);
        latest.join();
        assertEquals(1, device.disposals);
        assertEquals(0, device.stops);
        assertEquals(List.of("start", "end"), calls);
    }

    @Test void synchronousFailureLateErrorAndStreamReplacementRetireOnlyTheirOwner() {
        var bad = player.playAndWait(Path.of("bad"), events);
        queue.removeFirst().run();
        assertThrows(CompletionException.class, bad::join);
        assertEquals(1, outputs.getFirst().disposals);
        var file = player.playAndWait(Path.of("file"), events);
        queue.removeFirst().run();
        outputs.getLast().error.accept(null);
        assertThrows(CompletionException.class, file::join);
        var speech = player.playAndWait(Path.of("replaced"), events);
        queue.removeFirst().run();
        var stream = player.openStream(events);
        queue.removeFirst().run();
        assertTrue(speech.isCancelled());
        var stop = player.stopAndWait();
        assertTrue(queue.isEmpty());
        assertTrue(stop.isDone());
        stop.join();
        assertTrue(stream.finish().isCompletedExceptionally());
        assertTrue(calls.isEmpty());
        assertTrue(outputs.stream().allMatch(output -> output.disposals == 1));
    }
}
