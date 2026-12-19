package app.service;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static app.service.SpeechTiming.*;
import static org.junit.jupiter.api.Assertions.*;

class SpeechTimingTest {
    final AtomicLong time = new AtomicLong(-10_000);
    final List<Sample> samples = new ArrayList<>();
    final SpeechTiming clock = configured("true", () -> TimeUnit.MILLISECONDS.toNanos(time.get()), samples::add);

    @Test void defaultAndMalformedFlagsHaveNoTimingReadsOrEvents() {
        for (String setting : new String[]{null, "", "false", "1", "maybe"}) {
            var turn = configured(setting, () -> fail("timer read"), sample -> fail("output")).begin();
            turn.received(); turn.output(true); turn.started(); turn.paused(); turn.stopping();
            turn.stopped(true); turn.complete(true);
        }
    }

    @Test void noDeviceSignalMeansUnknownAndRepeatedOrLateEventsAreIgnored() {
        var turn = clock.begin();
        time.addAndGet(8);
        turn.received();
        turn.output(false);
        turn.paused();
        turn.complete(false);
        turn.started(); turn.stopping(); turn.stopped(true); turn.complete(true);
        assertEquals(List.of(new Sample(Outcome.FAILED, Output.FILE, 1, 8, -1, 0, -1, -1, 8)), samples);
    }

    @Test void handlesSeveralInterruptionsAndDoesNotInventAGapForDraining() {
        var turn = clock.begin();
        time.addAndGet(25); turn.received();
        turn.output(true);
        time.addAndGet(80); turn.started();
        time.addAndGet(100); turn.paused();
        time.incrementAndGet(); turn.paused();
        time.addAndGet(11); turn.started();
        time.addAndGet(2); turn.started();
        time.addAndGet(56); turn.paused();
        time.addAndGet(27); turn.started();
        time.addAndGet(60); turn.paused();
        time.addAndGet(80); turn.complete(true);
        assertEquals(new Sample(Outcome.DONE, Output.PCM, 1, 25, 105, 2, 27, -1, 442), samples.getFirst());
    }

    @Test void cleanupFailureHasNoStopDurationAndSinkFailuresCannotChangeOutcome() {
        var turn = clock.begin();
        time.addAndGet(60);
        turn.stopping();
        turn.complete(false);
        assertTrue(samples.isEmpty());
        turn.stopped(false);
        turn.stopped(true);
        assertEquals(List.of(new Sample(Outcome.STOP_FAILED, Output.NONE, 0, -1, -1, 0, -1, -1, 60)), samples);
        assertDoesNotThrow(() -> configured("true", () -> 0, x -> { throw new IllegalStateException(); })
                .begin().complete(true));
    }
}
