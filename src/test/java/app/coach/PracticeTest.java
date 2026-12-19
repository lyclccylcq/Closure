package app.coach;

import org.junit.jupiter.api.Test;
import static app.coach.Practice.Event.*;
import static org.junit.jupiter.api.Assertions.*;

class PracticeTest {
    private final Practice practice = new Practice();

    @Test void enteringAndLeavingQuietNeverLosesAnOutstandingRunOrSubmission() {
        for (var action : new Practice.Event[]{RUN,SUBMIT}) {
            var session = new Practice();
            session.accept(START_SYNC,0);
            session.accept(ACTIVE,1);
            session.accept(action,2);
            session.restartAutomaticClock(3);
            session.restartAutomaticClock(4);
            session.accept(ACCEPTED,5);
            assertEquals(action == SUBMIT,session.completed());
            assertFalse(session.status().contains("等待结果"));
        }
    }

    @Test void quietResetsTheReadingOrEditorClockAndNeverReplaysAPreviousEdit() {
        for (boolean editor : new boolean[]{false,true}) {
            var session = new Practice();
            session.accept(START,0);
            session.accept(ACTIVE,1);
            if (editor) session.accept(EDITOR_FOCUS,2);
            session.restartAutomaticClock(30_000);
            session.restartAutomaticClock(600_000);
            int wait = editor ? 60 : 120;
            assertEquals(wait,session.secondsLeft(600_000));
            assertFalse(session.offer(600_000 + wait * 1000L - 1,true));
            assertTrue(session.offer(600_000 + wait * 1000L,true));
        }
        practice.accept(START_SYNC,0);
        practice.accept(ACTIVE,1);
        practice.accept(EDIT,2);
        practice.restartAutomaticClock(18_000);
        practice.restartAutomaticClock(20_000);
        assertFalse(practice.offer(20_002,true));
        assertFalse(practice.offer(40_000,true));
        practice.accept(EDIT,50_000);
        assertTrue(practice.offer(70_000,true));
    }

    @Test void readingNeedsAnExplicitForegroundAndTwoUninterruptedMinutesInBothModes() {
        for (var start : new Practice.Event[]{START, START_SYNC}) {
            var session = new Practice();
            session.accept(start, 0);
            assertFalse(session.reading());
            assertFalse(session.offer(120_000, true), "The extension popup may still have focus");
            session.accept(ACTIVE, 150_000);
            assertTrue(session.reading());
            assertEquals(120, session.secondsLeft(150_000));
            assertTrue(session.pauseStatus(150_000).contains("120 秒"));
            session.accept(TICK, 190_000);
            session.accept(ACTIVE, 201_000);
            if (start == START_SYNC) session.accept(SOURCE, 260_000);
            assertEquals(1, session.secondsLeft(269_999));
            assertFalse(session.offer(269_999, true));
            assertTrue(session.offer(270_000, true));
            assertFalse(session.reading());
            session.dismiss(271_000, false);
            session.accept(BLUR, 300_000);
            session.accept(ACTIVE, 900_000);
            assertFalse(session.offer(1_020_000, true), "Read-only time cannot generate repeated prompts");
        }
    }

    @Test void editorFocusNeedsOneUninterruptedMinuteWithoutKeystrokes() {
        for (var start : new Practice.Event[]{START, START_SYNC}) {
            var p = new Practice();
            p.accept(start, 0);
            p.accept(EDITOR_FOCUS, 0);
            assertFalse(p.atEditor());
            p.accept(ACTIVE, 1);
            p.accept(EDITOR_FOCUS, 110_000);
            assertTrue(p.atEditor());
            assertTrue(p.status().contains("光标"));
            assertEquals(60, p.secondsLeft(110_000));
            assertFalse(p.offer(120_001, true));
            p.accept(TICK, 125_000);
            p.accept(ACTIVE, 147_000);
            p.accept(EDITOR_FOCUS, 158_000);
            if (start == START_SYNC) p.accept(SOURCE, 163_000);
            assertEquals(1, p.secondsLeft(169_999));
            assertFalse(p.offer(169_999, true));
            assertFalse(p.offer(170_000, false));
            assertTrue(p.offer(171_000, true));
            assertFalse(p.atEditor());
            p.accept(EDITOR_BLUR, 172_000);
            p.accept(EDITOR_FOCUS, 172_001);
            assertTrue(p.offered());
            assertFalse(p.offer(232_001, true));
        }
    }

    @Test void editorAndReadingNeverBorrowTimeFromEachOtherOrFromBackground() {
        for (var event : new Practice.Event[]{EDITOR_BLUR, HIDDEN, BLUR, EDIT, RUN, SUBMIT, END}) {
            var p = new Practice();
            p.accept(START, 0);
            p.accept(ACTIVE, 0);
            p.accept(EDITOR_FOCUS, 1_000);
            p.accept(event, 60_999);
            assertFalse(p.atEditor());
            assertFalse(p.offer(61_000, true));
            if (event == EDITOR_BLUR) {
                assertEquals(120, p.secondsLeft(61_000));
                assertTrue(p.offer(180_999, true));
                continue;
            }
            p.accept(EDITOR_FOCUS, 61_001);
            assertFalse(p.atEditor());
            if (event == BLUR || event == HIDDEN) {
                p.accept(ACTIVE, 70_000);
                p.accept(EDITOR_FOCUS, 70_001);
                assertTrue(p.atEditor());
                assertFalse(p.offer(130_000, true));
                assertTrue(p.offer(130_001, true));
            } else {
                assertEquals(event == EDIT, p.offer(80_999, true));
                assertFalse(p.offer(121_001, true));
            }
        }
    }

    @Test void departingBreaksReadingAndEndingOrAskingCancelsIt() {
        for (var interruption : new Practice.Event[]{BLUR, HIDDEN, END}) {
            var session = new Practice();
            session.accept(START_SYNC, 0);
            session.accept(ACTIVE, 10);
            session.accept(interruption, 120_009);
            assertFalse(session.reading());
            assertFalse(session.offer(120_010, true));
            session.accept(ACTIVE, 150_000);
            assertFalse(session.offer(150_000, true));
            assertFalse(session.offer(269_999, true));
            assertEquals(interruption != END, session.offer(270_000, true));
        }
        practice.accept(START, 0);
        practice.accept(ACTIVE, 1);
        practice.dismiss(2_000, false);
        practice.accept(BLUR, 2_001);
        practice.accept(ACTIVE, 2_500);
        assertFalse(practice.offer(122_500, true));
    }

    @Test void firstEditOrAttemptReplacesReadingAndCannotReactivateIt() {
        for (var action : new Practice.Event[]{EDIT, RUN, SUBMIT}) {
            var session = new Practice();
            session.accept(START_SYNC, 0);
            session.accept(ACTIVE, 0);
            session.accept(action, 119_999);
            assertFalse(session.reading());
            assertFalse(session.offer(120_000, true));
            assertFalse(session.offer(139_998, true));
            assertEquals(action == EDIT, session.offer(139_999, true));
            session.accept(BLUR, 140_000);
            session.accept(ACTIVE, 900_000);
            assertFalse(session.offer(1_020_000, true));
        }
    }

    @Test void explicitDeferralKeepsBothAutomaticSlotsButWaitsTenMinutes() {
        practice.accept(START, 0);
        practice.accept(ACTIVE, 1);
        practice.defer(1_000);
        assertTrue(practice.pauseStatus(1_001).contains("暂不打扰"));
        practice.accept(EDIT, 2_000);
        assertFalse(practice.offer(22_000, true));
        practice.accept(EDIT, 580_999);
        assertFalse(practice.offer(600_999, true));
        assertFalse(practice.offer(601_000, true), "No replay at cooldown expiry");
        practice.accept(EDIT, 601_001);
        assertTrue(practice.offer(621_001, true));
        practice.dismiss(621_002, false);
        practice.accept(EDIT, 1_230_000);
        assertTrue(practice.offer(1_250_000, true));
    }

    @Test void readingToleratesBriefBusyPeriodsAndSharesCooldownMuteAndCap() {
        practice.accept(START, 0);
        practice.accept(ACTIVE, 0);
        assertFalse(practice.offer(120_000, false));
        assertTrue(practice.offer(120_500, true));
        practice.dismiss(121_000, false);
        practice.accept(EDIT, 122_000);
        assertFalse(practice.offer(142_000, true));
        practice.accept(EDIT, 701_000);
        assertTrue(practice.offer(721_000, true));
        practice.dismiss(721_100, false);
        practice.accept(EDIT, 1_500_000);
        assertFalse(practice.offer(1_520_000, true));
        for (boolean muted : new boolean[]{true, false}) {
            var session = new Practice();
            session.accept(START, 0);
            session.accept(ACTIVE, 0);
            if (muted) {
                assertTrue(session.offer(120_000, true));
                session.dismiss(120_001, true);
                session.accept(EDIT, 900_000);
                assertFalse(session.offer(920_000, true));
            } else {
                assertFalse(session.offer(120_000, false));
                assertFalse(session.offer(125_001, true));
                assertFalse(session.reading());
            }
        }
    }

    @Test void editsAloneStartAQuietPeriodWithoutFailureOrAutomaticRepeat() {
        practice.accept(START_SYNC, 0);
        practice.accept(SOURCE, 1);
        assertEquals(0, practice.secondsLeft(20_000));
        assertFalse(practice.offer(20_001, true));
        practice.accept(EDIT, 25_000);
        assertEquals(20, practice.secondsLeft(25_000));
        assertEquals(1, practice.secondsLeft(44_001));
        practice.accept(EDIT, 44_999);
        practice.accept(SOURCE, 45_500);
        practice.accept(TICK, 59_000);
        assertFalse(practice.offer(64_998, true));
        assertTrue(practice.offer(64_999, true));
        practice.dismiss(65_099, false);
        practice.accept(EDIT, 65_100);
        assertEquals(0, practice.secondsLeft(65_100));
        assertTrue(practice.pauseStatus(65_100).contains("暂不打扰"));
        assertFalse(practice.offer(85_100, true));
        assertFalse(practice.offer(700_000, true));
        practice.accept(EDIT, 700_001);
        assertTrue(practice.offer(720_001, true));
        assertTrue(practice.pauseStatus(720_001).contains("两次"));
        practice.dismiss(720_002, true);
        practice.accept(EDIT, 1_500_000);
        assertFalse(practice.offer(1_520_000, true));
    }

    @Test void connectionAloneWaitingAndSwitchingAwayNeverTriggerAPausePrompt() {
        for (var event : new Practice.Event[]{RUN, SUBMIT, HIDDEN, BLUR, END}) {
            var session = new Practice();
            session.accept(START, 0);
            assertFalse(session.offer(20_000, true));
            session.accept(EDIT, 21_000);
            session.accept(event, 25_000);
            assertFalse(session.offer(41_000, true));
            session.accept(ACTIVE, 42_000);
            assertFalse(session.offer(62_000, true));
        }
        practice.accept(START, 0);
        practice.accept(EDIT, 1);
        assertFalse(practice.offer(20_001, false));
        assertTrue(practice.offer(20_500, true), "Briefly busy at the deadline");
        practice.dismiss(20_600, false);
        var fresh = new Practice();
        fresh.accept(START, 20_999);
        fresh.accept(EDIT, 21_000);
        assertFalse(fresh.offer(46_001, true));
    }

    private void failures(long now) {
        practice.accept(START, now);
        for (int i = 0; i < 3; i++) {
            practice.accept(EDIT, now);
            practice.accept(SUBMIT, now);
            practice.accept(WRONG, now);
        }
    }

    @Test void noIdleOrDuplicateInference() {
        practice.accept(START, 0);
        assertFalse(practice.offer(999_000, true));
        practice.accept(RUN, 1_000_000);
        for (int i = 0; i < 5; i++) practice.accept(WRONG, 1_000_001);
        assertFalse(practice.offer(1_020_001, true));
        for (int i = 0; i < 5; i++) {
            practice.accept(RUN, 1_030_000);
            practice.accept(WRONG, 1_030_001);
        }
        assertFalse(practice.offer(1_050_001, true));
    }

    @Test void quietCooldownAndCapRequireFreshEvidence() {
        failures(10);
        assertFalse(practice.offer(20_009, true));
        assertTrue(practice.offer(20_010, true));
        assertFalse(practice.offer(20_011, true));
        practice.dismiss(21_000, false);
        failures(31_000);
        assertFalse(practice.offer(51_000, true));
        failures(601_000);
        assertTrue(practice.offer(621_000, true));
        practice.dismiss(622_000, false);
        failures(1_300_000);
        assertFalse(practice.offer(1_320_000, true));
    }

    @Test void backgroundEditingAndWaitingAreNeverStuck() {
        for (var event : new Practice.Event[]{EDIT, RUN, BLUR, HIDDEN}) {
            failures(0);
            practice.accept(event, 18_000);
            assertFalse(practice.offer(20_000, true));
        }
        failures(0);
        assertFalse(practice.offer(20_000, false));
        assertFalse(practice.offer(25_001, true), "Never replay a missed deadline");
        failures(0);
        assertFalse(practice.offer(120_000, true));
        failures(0);
        practice.accept(HIDDEN, 1);
        practice.accept(ACTIVE, 2);
        assertFalse(practice.offer(20_000, true));
        failures(0);
        practice.accept(EDIT, 1);
        practice.accept(SUBMIT, 1);
        practice.accept(COMPILE, 1);
        assertFalse(practice.offer(20_001, true));
    }

    @Test void suppressionDoesNotTransferToNextSession() {
        failures(0);
        assertTrue(practice.offer(20_000, true));
        practice.dismiss(21_000, true);
        failures(900_000);
        assertFalse(practice.offer(920_000, true));
        assertFalse(new Practice().muted());
    }

    @Test void onlyFreshFinalAcceptanceEndsTheProblem() {
        failures(0);
        practice.accept(RUN, 1);
        practice.accept(SAMPLE_OK, 2);
        assertFalse(practice.completed());
        assertFalse(practice.offer(20_000, true));
        practice.accept(SUBMIT, 3);
        practice.accept(EDIT, 4);
        practice.accept(ACCEPTED, 5);
        assertFalse(practice.completed());
        practice.accept(SUBMIT, 6);
        practice.accept(ACCEPTED, 7);
        assertTrue(practice.completed());
        assertFalse(practice.active());
    }
}
