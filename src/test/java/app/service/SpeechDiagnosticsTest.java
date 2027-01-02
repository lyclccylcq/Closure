package app.service;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import static app.service.SpeechDiagnostics.State.*;
import static org.junit.jupiter.api.Assertions.*;

class SpeechDiagnosticsTest {
    private final AtomicLong time = new AtomicLong(100);
    private long nanos() { return TimeUnit.MILLISECONDS.toNanos(time.get()); }
    private final SpeechDiagnostics history = new SpeechDiagnostics(this::nanos);
    private final SpeechTiming playback = SpeechTiming.configured(null, this::nanos, s -> fail("console output"));

    private ChatSpeechTiming begin() {
        return new ChatSpeechTiming(false, this::nanos, line -> fail("console output"), history.begin());
    }

    @Test void usesOneClockAcrossTheValidatedReplyAndFirstPlaybackEvenWithLoggingOff() {
        history.enable(true);
        var chat = begin();
        time.addAndGet(40);
        chat.firstText();
        time.addAndGet(1500);
        chat.firstText();
        chat.replyReady();
        time.addAndGet(10);
        chat.trace().speaking();
        var turn = playback.begin(chat.trace());
        time.addAndGet(20);
        turn.output(true);
        turn.requesting();
        var waiting = history.samples().getFirst();
        time.addAndGet(310);
        assertEquals(310, history.waitingMillis(waiting));
        turn.received();
        assertEquals(-1, history.waitingMillis(waiting));
        time.addAndGet(90);
        turn.received();
        turn.started();
        var sample = history.samples().getFirst();
        assertEquals(PLAYING, sample.state());
        assertEquals(40, sample.firstText());
        assertEquals(1540, sample.ready());
        assertEquals(1550, sample.speech());
        assertEquals(1570, sample.request());
        assertEquals(1880, sample.audio());
        assertEquals(1970, sample.play());
        assertEquals(1930, sample.textWait());
        assertEquals(310, sample.requestWait());
        assertEquals(90, sample.playbackWait());
        assertTrue(sample.pcm());
        time.addAndGet(40);
        turn.stopping();
        time.addAndGet(11);
        turn.stopped(true);
        turn.complete(false);
        var stopped = history.samples().getFirst();
        assertEquals(-1, history.waitingMillis(stopped));
        assertEquals(11, stopped.stopDuration());
        assertEquals(STOPPED, stopped.state());
        System.out.println("SYNTHETIC_FIXTURE " + stopped);
    }

    @Test void overlappingRepliesAndFailuresNeverBorrowAnotherTurnsMilestones() {
        history.enable(true);
        var older = begin();
        older.firstText();
        time.incrementAndGet();
        var recent = begin();
        recent.replyReady();
        recent.trace().speaking();
        var turn = playback.begin(recent.trace());
        turn.received();
        turn.started();
        turn.complete(true);
        time.addAndGet(7);
        recent.firstText();
        older.abandon(true);
        older.replyReady();
        var rows = history.samples();
        assertEquals(DONE, rows.getFirst().state());
        assertEquals(0, rows.getFirst().play());
        assertEquals(7, rows.getFirst().firstText());
        assertEquals(0, rows.getFirst().textWait());
        assertEquals(-1, rows.getFirst().requestWait());
        assertEquals(CHAT_FAILED, rows.getLast().state());
        assertEquals(-1, rows.getLast().textWait());
        var broken = begin();
        broken.replyReady();
        broken.trace().speaking();
        playback.begin(broken.trace()).complete(false);
        assertEquals(SPEECH_FAILED, history.samples().getFirst().state());
        assertEquals(-1, history.samples().getFirst().play());
        var cancelled = begin();
        cancelled.abandon(false);
        assertEquals(STOPPED, history.samples().getFirst().state());
        begin().replyReady();
        assertEquals(TEXT, history.samples().getFirst().state());
    }

    @Test void recordingIsOptInBoundedAndOldCallbacksCannotRepopulateClearedRows() {
        assertNull(new SpeechDiagnostics(() -> fail("disabled clock")).begin());
        history.enable(true);
        var first = begin();
        for (int i = 0; i < SpeechDiagnostics.LIMIT; i++) begin();
        first.firstText();
        assertEquals(SpeechDiagnostics.LIMIT, history.samples().size());
        assertEquals(2, history.samples().getLast().number());
        var stale = begin();
        history.clear();
        assertTrue(history.enabled());
        stale.firstText();
        stale.replyReady();
        assertTrue(history.samples().isEmpty());
        var current = begin();
        history.enable(false);
        history.enable(true);
        current.abandon(true);
        assertTrue(history.samples().isEmpty());
    }

    @Test void temporaryChatDoesNotCreateAPanelEntry() {
        var local = SpeechDiagnostics.local();
        assertFalse(local.enabled());
        try {
            local.enable(true);
            ChatSpeechTiming.forChat(false).replyReady();
            assertTrue(local.samples().isEmpty());
            ChatSpeechTiming.forChat(true).replyReady();
            assertEquals(1, local.samples().size());
        } finally {
            local.enable(false);
        }
    }
}
