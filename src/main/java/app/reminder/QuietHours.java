package app.reminder;

import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/** No message contents. Only manual choices are persisted. Workers check tickets before delivery. */
public final class QuietHours {
    public enum Kind { COURSE, DEADLINE, EVENT }
    public enum Delivery {
        NORMAL, TEXT, SKIP;

        /** Keep the more restrictive choice between an event firing and its UI callback. */
        public Delivery limitedBy(Delivery current) {
            if (this == SKIP || current == SKIP) return SKIP;
            return this == TEXT || current == TEXT ? TEXT : NORMAL;
        }
    }
    public static final long UNTIL_RESUMED = Long.MAX_VALUE;
    public static final Duration COOLDOWN = Duration.ofMinutes(2);

    public record Settings(long until, Delivery course, Delivery deadline, Delivery event) {
        public Settings {
            if (until < 0) throw new IllegalArgumentException("免打扰结束时间无效");
            Objects.requireNonNull(course);
            Objects.requireNonNull(deadline);
            Objects.requireNonNull(event);
        }
        public static Settings defaults() {
            return new Settings(0, Delivery.TEXT, Delivery.TEXT, Delivery.TEXT);
        }
        public Settings withUntil(long value) {
            return new Settings(value, course, deadline, event);
        }
        public Delivery choice(Kind kind) {
            return switch (kind) {
                case COURSE -> course;
                case DEADLINE -> deadline;
                case EVENT -> event;
            };
        }
        public Settings withChoice(Kind kind, Delivery value) {
            return switch (kind) {
                case COURSE -> new Settings(until, value, deadline, event);
                case DEADLINE -> new Settings(until, course, value, event);
                case EVENT -> new Settings(until, course, deadline, value);
            };
        }
    }

    private final Clock clock;
    private Settings settings = Settings.defaults();
    private long lastEnd = -1;
    private boolean away;
    private long lastReturn = -1;
    private long generation;

    public QuietHours(Clock clock) { this.clock = Objects.requireNonNull(clock); }

    public synchronized void restore(Settings saved) {
        settings = Objects.requireNonNull(saved);
        generation++;
        lastEnd = -1;
        expire();
    }

    public synchronized Settings settings() {
        expire();
        return settings;
    }

    /** A recent past end time also protects the cooldown across an immediate restart. */
    public synchronized Settings forStorage() {
        expire();
        return settings.until() == 0 && lastEnd > 0 && clock.millis() - lastEnd < COOLDOWN.toMillis()
                ? settings.withUntil(lastEnd) : settings;
    }

    public synchronized void choose(Kind kind, Delivery delivery) {
        settings = settings().withChoice(kind, delivery);
    }

    public synchronized void focus(Duration duration) {
        long millis = duration.toMillis();
        if (millis < 1) throw new IllegalArgumentException("专注时长应大于零");
        restore(settings.withUntil(Math.addExact(clock.millis(), millis)));
    }

    public synchronized void untilResumed() {
        restore(settings.withUntil(UNTIL_RESUMED));
    }

    public synchronized void resume() {
        if (settings().until() != 0) endAt(clock.millis());
    }

    private void endAt(long time) {
        lastEnd = time;
        settings = settings.withUntil(0);
        generation++;
    }

    private void expire() {
        long end = settings.until();
        if (end != 0 && end != UNTIL_RESUMED && clock.millis() >= end) endAt(end);
    }

    public synchronized boolean active() {
        return settings().until() != 0 || away;
    }

    public synchronized boolean away() { return away; }

    /** A session event must never reset a manual timer, or be saved in the preferences. */
    public synchronized void setAway(boolean value) {
        if (away == value) return;
        away = value;
        generation++;
        if (!value) lastReturn = clock.millis();
    }

    /** The cooldown only applies to casual messages. */
    public synchronized Delivery delivery(Kind kind) {
        return active() ? settings.choice(kind) : Delivery.NORMAL;
    }

    public record Route(Delivery delivery, boolean away) {
        public Route limitedBy(Route latest) {
            return new Route(delivery.limitedBy(latest.delivery),away || latest.away);
        }
    }

    public synchronized Route route(Kind kind) {
        return new Route(delivery(kind),away);
    }

    public synchronized boolean everydayAllowed() {
        if (active()) return false;
        long end = Math.max(lastEnd,lastReturn);
        return end < 0 || clock.millis() - end >= COOLDOWN.toMillis();
    }

    /** An old callback stays invalid across entering and leaving quiet, even after the cooldown. */
    public synchronized BooleanSupplier ticket() {
        if (!everydayAllowed()) return () -> false;
        long issued = generation;
        return () -> valid(issued);
    }

    private synchronized boolean valid(long issued) {
        return everydayAllowed() && issued == generation;
    }
}
