package app.ui.reminder;

import org.junit.jupiter.api.Test;
import java.awt.desktop.*;
import java.util.ArrayList;
import java.util.List;
import javax.swing.SwingUtilities;

import static org.junit.jupiter.api.Assertions.*;

class AwayMonitorTest {
    private static final class Source implements AwayMonitor.Events {
        int starts,stops;
        boolean unsupported,broken;
        SystemEventListener current;
        @Override public boolean register(SystemEventListener listener) {
            starts++;
            current = listener;
            if (broken) throw new UnsupportedOperationException();
            return !unsupported;
        }
        @Override public void unregister(SystemEventListener listener) {
            assertSame(current,listener);
            stops++;
            if (broken) throw new IllegalStateException();
        }
        void sleep() { ((SystemSleepListener)current).systemAboutToSleep(null); }
        void wake() { ((SystemSleepListener)current).systemAwoke(null); }
        void dark() { ((ScreenSleepListener)current).screenAboutToSleep(null); }
        void light() { ((ScreenSleepListener)current).screenAwoke(null); }
        void leave() { ((UserSessionListener)current).userSessionDeactivated(null); }
        void back() { ((UserSessionListener)current).userSessionActivated(null); }
    }

    @Test void offByDefaultAndAllOverlappingReasonsMustClearBeforeReturning() throws Exception {
        var source = new Source();
        var seen = new ArrayList<Boolean>();
        var monitor = new AwayMonitor(source,value -> {
            assertTrue(SwingUtilities.isEventDispatchThread());
            seen.add(value);
        });
        assertEquals(0,source.starts);
        SwingUtilities.invokeAndWait(() -> {
            assertFalse(monitor.enabled());
            assertTrue(monitor.start());
            assertTrue(monitor.start());
            assertEquals(1,source.starts);
            source.wake();
            source.dark();
            source.dark();
            source.sleep();
            source.leave();
            source.wake();
            source.light();
            assertEquals(List.of(true),seen);
        });
        source.back();
        SwingUtilities.invokeAndWait(() -> {
            assertEquals(List.of(true,false),seen);
            source.back();
            source.sleep();
            monitor.stop();
            monitor.stop();
            assertEquals(1,source.stops);
            assertEquals(List.of(true,false,true,false),seen);
            var old = (ScreenSleepListener)source.current;
            assertTrue(monitor.start());
            old.screenAboutToSleep(null);
            assertEquals(4,seen.size());
            source.leave();
            monitor.close();
            assertFalse(monitor.start());
            assertEquals(2,source.stops);
        });
        source.back();
        SwingUtilities.invokeAndWait(() -> assertEquals(List.of(true,false,true,false,true),seen));
    }

    @Test void unsupportedAndPartialRegistrationDoNotLeaveAnActiveListener() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var source = new Source();
            var monitor = new AwayMonitor(source,value -> fail("Stale registration"));
            source.unsupported = true;
            assertFalse(monitor.start());
            assertFalse(monitor.enabled());
            source.dark();
            source.broken = true;
            assertFalse(monitor.start());
            source.leave();
            assertFalse(monitor.enabled());
            monitor.close();
        });
    }

    @Test void aCallbackAlreadyOnTheEventQueueCannotUndoAnOptOut() throws Exception {
        var seen = new ArrayList<Boolean>();
        var source = new Source();
        var monitor = new AwayMonitor(source,seen::add);
        SwingUtilities.invokeAndWait(() -> {
            assertTrue(monitor.start());
            Thread worker = Thread.startVirtualThread(source::sleep);
            try { worker.join(2000); }
            catch (InterruptedException e) { throw new AssertionError(e); }
            assertFalse(worker.isAlive());
            monitor.stop();
            assertTrue(monitor.start());
        });
        SwingUtilities.invokeAndWait(() -> {
            assertTrue(seen.isEmpty());
            monitor.close();
        });
    }
}
