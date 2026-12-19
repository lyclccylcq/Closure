package app.reminder;

import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.concurrent.atomic.AtomicLong;

import static app.reminder.QuietHours.*;
import static org.junit.jupiter.api.Assertions.*;

class QuietHoursTest {
    private final AtomicLong time = new AtomicLong(Instant.parse("2026-12-20T23:55:00Z").toEpochMilli());
    private final Clock clock = new Clock() {
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return Clock.fixed(instant(),zone); }
        public Instant instant() { return Instant.ofEpochMilli(time.get()); }
    };
    private final QuietHours quiet = new QuietHours(clock);

    @Test void presenceChangesNeverPersistTimesOrRevalidateOldChatter() {
        var issued = quiet.ticket();
        var before = quiet.route(Kind.EVENT);
        quiet.setAway(true);
        assertTrue(quiet.active());
        assertEquals(Settings.defaults(), quiet.forStorage());
        var during = quiet.route(Kind.EVENT);
        assertEquals(new Route(Delivery.TEXT, true), before.limitedBy(during));
        quiet.choose(Kind.EVENT, Delivery.SKIP);
        var skipped = quiet.route(Kind.EVENT);
        quiet.setAway(false);
        assertFalse(quiet.active());
        assertEquals(0, quiet.forStorage().until());
        assertEquals(during, during.limitedBy(quiet.route(Kind.EVENT)));
        assertEquals(skipped, skipped.limitedBy(quiet.route(Kind.EVENT)));
        time.addAndGet(COOLDOWN.toMillis() - 1);
        quiet.setAway(false);
        assertFalse(quiet.everydayAllowed());
        time.incrementAndGet();
        assertTrue(quiet.everydayAllowed());
        assertFalse(issued.getAsBoolean());
    }

    @Test void presenceAndManualFocusEndIndependentlyAndCoolDownFromTheLastEnd() {
        quiet.focus(Duration.ofMinutes(25));
        var saved = quiet.settings();
        quiet.setAway(true);
        quiet.setAway(false);
        assertEquals(saved, quiet.forStorage());
        assertTrue(quiet.active());
        quiet.setAway(true);
        time.addAndGet(Duration.ofHours(3).toMillis());
        assertTrue(quiet.active());
        assertEquals(0, quiet.forStorage().until());
        quiet.setAway(false);
        assertFalse(quiet.active());
        assertFalse(quiet.everydayAllowed());
        time.addAndGet(COOLDOWN.toMillis());
        assertTrue(quiet.everydayAllowed());
        quiet.untilResumed();
        quiet.setAway(true);
        quiet.setAway(false);
        assertEquals(UNTIL_RESUMED, quiet.settings().until());
        quiet.setAway(true);
        quiet.resume();
        assertTrue(quiet.active());
        assertTrue(quiet.away());
        quiet.setAway(false);
        assertFalse(quiet.active());
        assertFalse(quiet.everydayAllowed());
    }

    @Test void datedFocusSurvivesRestartAndExpiresAcrossMidnightWithoutALateGreeting() {
        var original = quiet.ticket();
        assertTrue(original.getAsBoolean());
        quiet.focus(Duration.ofMinutes(25));
        var paused = quiet.ticket();
        var saved = quiet.settings();
        assertEquals(time.get() + 25*60_000, saved.until());
        assertFalse(original.getAsBoolean());
        time.set(saved.until()-1);
        var restarted = new QuietHours(clock);
        restarted.restore(saved);
        assertTrue(restarted.active());
        time.incrementAndGet();
        assertFalse(restarted.active());
        assertEquals(0, restarted.settings().until());
        assertFalse(restarted.everydayAllowed());
        assertEquals(Delivery.NORMAL, restarted.delivery(Kind.COURSE));
        time.addAndGet(COOLDOWN.toMillis()-1);
        assertFalse(restarted.everydayAllowed());
        time.incrementAndGet();
        assertTrue(restarted.everydayAllowed());
        assertTrue(quiet.ticket().getAsBoolean());
        assertFalse(original.getAsBoolean());
        assertFalse(paused.getAsBoolean());
        restarted.restore(saved);
        assertFalse(restarted.active());
        assertTrue(restarted.everydayAllowed());
    }

    @Test void meetingsSurviveRestartAndUseIndependentChoicesWithoutAffectingNormalMode() {
        assertFalse(quiet.active());
        for (Kind type : Kind.values()) {
            assertEquals(Delivery.NORMAL,quiet.delivery(type));
            assertEquals(Delivery.TEXT,quiet.settings().choice(type));
        }
        quiet.choose(Kind.DEADLINE,Delivery.NORMAL);
        quiet.choose(Kind.EVENT,Delivery.SKIP);
        assertEquals(Delivery.NORMAL,quiet.delivery(Kind.EVENT));
        quiet.untilResumed();
        time.addAndGet(Duration.ofDays(2).toMillis());
        var restarted = new QuietHours(clock);
        restarted.restore(quiet.settings());
        assertTrue(restarted.active());
        assertEquals(Delivery.TEXT,restarted.delivery(Kind.COURSE));
        assertEquals(Delivery.NORMAL,restarted.delivery(Kind.DEADLINE));
        assertEquals(Delivery.SKIP,restarted.delivery(Kind.EVENT));
        restarted.resume();
        for (Kind type : Kind.values()) assertEquals(Delivery.NORMAL,restarted.delivery(type));
        assertFalse(restarted.everydayAllowed());
        time.addAndGet(COOLDOWN.toMillis());
        assertTrue(restarted.everydayAllowed());
        restarted.focus(Duration.ofHours(1));
        assertEquals(Delivery.SKIP,restarted.delivery(Kind.EVENT));
    }

    @Test void aManualResumeFollowedByRestartOrAPriorityChangeKeepsTheOriginalCooldown() {
        quiet.untilResumed();
        quiet.resume();
        long ended = time.get();
        time.addAndGet(30_000);
        quiet.choose(Kind.COURSE,Delivery.NORMAL);
        assertEquals(ended,quiet.forStorage().until());
        var resumed = new QuietHours(clock);
        resumed.restore(quiet.forStorage());
        assertFalse(resumed.active());
        assertFalse(resumed.everydayAllowed());
        assertEquals(0,resumed.settings().until());
        assertEquals(Delivery.NORMAL,resumed.settings().course());
        time.set(ended + COOLDOWN.toMillis());
        assertTrue(resumed.everydayAllowed());
        assertEquals(0,resumed.forStorage().until());
    }

    @Test void manualResumeNeverRevalidatesEarlierMessagesAndACallbackCannotUpgradeDelivery() {
        var late = quiet.ticket();
        quiet.untilResumed();
        quiet.resume();
        var coolingDown = quiet.ticket();
        time.addAndGet(Duration.ofDays(1).toMillis());
        assertFalse(late.getAsBoolean());
        assertFalse(coolingDown.getAsBoolean());
        var current = quiet.ticket();
        quiet.choose(Kind.COURSE,Delivery.SKIP);
        assertTrue(current.getAsBoolean());
        for (var choice : Delivery.values()) {
            assertEquals(Delivery.SKIP,choice.limitedBy(Delivery.SKIP));
            assertEquals(Delivery.SKIP,Delivery.SKIP.limitedBy(choice));
            assertEquals(choice,Delivery.NORMAL.limitedBy(choice));
            assertEquals(choice,choice.limitedBy(Delivery.NORMAL));
        }
        assertThrows(IllegalArgumentException.class,() -> quiet.focus(Duration.ZERO));
        assertThrows(IllegalArgumentException.class,() -> quiet.settings().withUntil(-1));
    }
}
