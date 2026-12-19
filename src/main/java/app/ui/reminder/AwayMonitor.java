package app.ui.reminder;

import java.awt.Desktop;
import java.awt.desktop.*;
import java.util.EnumSet;
import java.util.Objects;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;

/** Only AWT presence transitions. Registration is explicit and all state changes run on the EDT. */
public final class AwayMonitor implements AutoCloseable {
    interface Events {
        boolean register(SystemEventListener listener);
        void unregister(SystemEventListener listener);
    }

    private static final class DesktopEvents implements Events {
        private Desktop desktop;

        @Override public boolean register(SystemEventListener listener) {
            if (!Desktop.isDesktopSupported()) return false;
            var d = Desktop.getDesktop();
            if (!d.isSupported(Desktop.Action.APP_EVENT_SYSTEM_SLEEP)
                    && !d.isSupported(Desktop.Action.APP_EVENT_SCREEN_SLEEP)
                    && !d.isSupported(Desktop.Action.APP_EVENT_USER_SESSION)) return false;
            desktop = d;
            d.addAppEventListener(listener);
            return true;
        }

        @Override public void unregister(SystemEventListener listener) {
            if (desktop != null) desktop.removeAppEventListener(listener);
        }
    }

    private enum Cause { SYSTEM, SCREEN, SESSION }

    private static final class Listener implements SystemSleepListener, ScreenSleepListener, UserSessionListener {
        private final EnumSet<Cause> absent = EnumSet.noneOf(Cause.class);
        private Consumer<Boolean> notify;

        Listener(Consumer<Boolean> notify) { this.notify = notify; }

        private void update(Cause cause, boolean away) {
            if (!SwingUtilities.isEventDispatchThread()) {
                SwingUtilities.invokeLater(() -> update(cause,away));
                return;
            }
            if (notify == null) return;
            boolean before = !absent.isEmpty();
            if (away) absent.add(cause); else absent.remove(cause);
            boolean after = !absent.isEmpty();
            if (before != after) notify.accept(after);
        }

        @Override public void systemAboutToSleep(SystemSleepEvent event) { update(Cause.SYSTEM,true); }
        @Override public void systemAwoke(SystemSleepEvent event) { update(Cause.SYSTEM,false); }
        @Override public void screenAboutToSleep(ScreenSleepEvent event) { update(Cause.SCREEN,true); }
        @Override public void screenAwoke(ScreenSleepEvent event) { update(Cause.SCREEN,false); }
        @Override public void userSessionDeactivated(UserSessionEvent event) { update(Cause.SESSION,true); }
        @Override public void userSessionActivated(UserSessionEvent event) { update(Cause.SESSION,false); }
    }

    private final Events events;
    private final Consumer<Boolean> notify;
    private Listener listener;
    private boolean closed;

    public AwayMonitor(Consumer<Boolean> notify) { this(new DesktopEvents(),notify); }
    AwayMonitor(Events events, Consumer<Boolean> notify) {
        this.events = Objects.requireNonNull(events);
        this.notify = Objects.requireNonNull(notify);
    }

    public boolean enabled() { return listener != null; }

    public boolean start() {
        if (closed) return false;
        if (enabled()) return true;
        listener = new Listener(notify);
        try {
            if (events.register(listener)) return true;
        } catch (RuntimeException | LinkageError unsupported) {
            // Registration can be only partially supported by the current desktop.
        }
        stop();
        return false;
    }

    public void stop() {
        Listener old = listener;
        if (old == null) return;
        listener = null;
        old.notify = null; // Also invalidate already queued callbacks and release the owner on removal failure.
        try { events.unregister(old); }
        catch (RuntimeException | LinkageError ignored) { }
        if (!closed && !old.absent.isEmpty()) notify.accept(false);
    }

    @Override public void close() {
        closed = true;
        stop();
    }
}
