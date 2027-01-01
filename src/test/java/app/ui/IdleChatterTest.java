package app.ui;

import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class IdleChatterTest {
    @Test
    void checksActivityAndAvailabilityAtFireTimeAndNeverRearmsAfterClose() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var timer = new Timer(0, null);
            var now = new AtomicLong();
            var available = new AtomicBoolean();
            var lines = new ArrayList<String>();
            var chatter = new IdleChatter(available::get, lines::add, now::get, timer);
            Runnable fire = () -> timer.getActionListeners()[0].actionPerformed(null);
            try {
                chatter.restart();
                assertFalse(timer.isRunning(), "A settings change must not start services before first paint");
                chatter.start();
                assertFalse(timer.isRepeats());
                assertTrue(timer.getInitialDelay() >= Duration.ofMinutes(8).toMillis());
                assertTrue(timer.getInitialDelay() <= Duration.ofMinutes(18).toMillis());
                now.set(Duration.ofMinutes(8).toMillis());
                fire.run();
                assertTrue(lines.isEmpty());
                available.set(true);
                chatter.activity();
                now.addAndGet(Duration.ofMinutes(5).toMillis() - 1);
                fire.run();
                assertTrue(lines.isEmpty());
                now.incrementAndGet();
                fire.run();
                assertEquals(1, lines.size());
                assertFalse(lines.getFirst().isBlank());
                assertTrue(timer.isRunning());
            } finally {
                chatter.close();
            }
            chatter.start();
            fire.run();
            assertFalse(timer.isRunning());
            assertEquals(1, lines.size());
        });
    }

    @Test
    void closingDuringTheCallbackPreventsTheFinallyBlockFromRestartingTheTimer() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var timer = new Timer(0, null);
            var now = new AtomicLong();
            var owner = new java.util.concurrent.atomic.AtomicReference<IdleChatter>();
            owner.set(new IdleChatter(() -> true, text -> owner.get().close(), now::get, timer));
            owner.get().start();
            now.set(Duration.ofMinutes(10).toMillis());
            timer.getActionListeners()[0].actionPerformed(null);
            assertFalse(timer.isRunning());
        });
    }
}
