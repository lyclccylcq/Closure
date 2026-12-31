package app.ui;

import app.platform.ResumeAssistant.Result;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ResumeMenuItemTest {
    @Test void onlyAClickOpensTheWindowAndASlowCheckCannotBlockOrStartTwice() throws Exception {
        var calls = new AtomicInteger();
        var release = new CountDownLatch(1);
        var started = new CountDownLatch(1);
        var notices = new LinkedBlockingQueue<String>();
        var ready = new LinkedBlockingQueue<Boolean>();
        var item = new AtomicReference<ResumeMenuItem>();
        SwingUtilities.invokeAndWait(() -> {
            var entry = new ResumeMenuItem(() -> {
                if (SwingUtilities.isEventDispatchThread()) throw new IllegalStateException();
                int count = calls.incrementAndGet();
                started.countDown();
                try {
                    if (!release.await(4, TimeUnit.SECONDS)) return Result.FAILED;
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return Result.FAILED;
                }
                return switch (count) {
                    case 1 -> Result.MISSING;
                    case 2 -> throw new IllegalStateException("synthetic");
                    default -> Result.OPENED;
                };
            }, notices::add);
            entry.addPropertyChangeListener("enabled", event -> {
                if (entry.isEnabled()) ready.add(SwingUtilities.isEventDispatchThread());
            });
            item.set(entry);
        });
        assertEquals(0, calls.get());
        SwingUtilities.invokeAndWait(() -> item.get().doClick(0));
        try {
            assertTrue(started.await(3, TimeUnit.SECONDS));
            SwingUtilities.invokeAndWait(() -> {
                assertFalse(item.get().isEnabled());
                item.get().doClick(0);
            });
            assertEquals(1, calls.get());
        } finally {
            release.countDown();
        }
        assertEquals(Boolean.TRUE, ready.poll(3, TimeUnit.SECONDS));
        assertTrue(notices.poll(3, TimeUnit.SECONDS).contains("可露希尔.app"));
        SwingUtilities.invokeAndWait(() -> item.get().doClick(0));
        assertEquals(Boolean.TRUE, ready.poll(3, TimeUnit.SECONDS));
        assertTrue(notices.poll(3, TimeUnit.SECONDS).contains("再试一次"));
        SwingUtilities.invokeAndWait(() -> item.get().doClick(0));
        assertEquals(Boolean.TRUE, ready.poll(3, TimeUnit.SECONDS));
        SwingUtilities.invokeAndWait(() -> assertTrue(item.get().isEnabled()));
        assertEquals(3, calls.get());
        assertTrue(notices.isEmpty());
    }
}
