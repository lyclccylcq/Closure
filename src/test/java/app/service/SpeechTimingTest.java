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
            turn.requesting(); turn.received(); turn.output(true); turn.started(); turn.downloaded();
            turn.paused(); turn.stopping();
            turn.stopped(true); turn.complete(true);
        }
    }

    @Test void hostedAudioCanBeginBeforeEofAndFailureDoesNotInventAnEnd() {
        var turn = clock.begin();
        time.addAndGet(12); turn.requesting();
        time.addAndGet(70); turn.received(); turn.output(true);
        time.addAndGet(24); turn.started();
        time.addAndGet(200); turn.received(); turn.downloaded();
        time.addAndGet(10); turn.complete(true);
        assertEquals("CLOSURE_SPEECH_TIMING result=DONE output=PCM fragments=2 firstAudioMs=82 "
                + "firstPlayMs=106 gaps=0 longestGapMs=-1 stopMs=-1 totalMs=316 requestMs=12 downloadEndMs=306",
                samples.getFirst().line());
        var failed = clock.begin();
        failed.requesting(); failed.complete(false); failed.downloaded();
        assertEquals(-1, samples.getLast().downloadEndMs());
    }

    @Test void chatMeasuresBothOrdersWithoutTextAndStaysSilentWhenDisabled() {
        var log = new ArrayList<String>();
        for (boolean textFirst : new boolean[]{true, false}) {
            var timing = new ChatSpeechTiming(true, () -> TimeUnit.MILLISECONDS.toNanos(time.get()), log::add);
            time.addAndGet(7);
            if (textFirst) timing.firstText(); else timing.replyReady();
            time.addAndGet(15);
            timing.firstText();
            timing.replyReady();
            timing.firstText();
        }
        assertEquals(List.of("CLOSURE_CHAT_TIMING firstTextMs=7 replyReadyMs=22",
                "CLOSURE_CHAT_TIMING firstTextMs=22 replyReadyMs=7"), log);
        var off = new ChatSpeechTiming(false, () -> fail("clock read"), line -> fail("output"));
        off.firstText(); off.replyReady();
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
