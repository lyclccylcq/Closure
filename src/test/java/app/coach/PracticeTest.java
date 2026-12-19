package app.coach;

import org.junit.jupiter.api.Test;
import static app.coach.Practice.Event.*;
import static org.junit.jupiter.api.Assertions.*;

class PracticeTest {
    private final Practice practice = new Practice();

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

    @Test void readingWaitingAndSwitchingAwayNeverTriggerAPausePrompt() {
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
        assertFalse(practice.offer(20_500, true));
        practice.accept(EDIT, 21_000);
        assertFalse(practice.offer(46_001, true));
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
        assertFalse(practice.offer(21_000, true));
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
