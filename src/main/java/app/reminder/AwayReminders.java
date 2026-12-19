package app.reminder;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Objects;

/** Short-lived text for explicit review on return. Never written, spoken or sent to chat. */
public final class AwayReminders {
    public static final Duration RETENTION = Duration.ofHours(24);
    private static final int LIMIT = 20;
    private final Clock clock;
    private final ArrayList<Item> items = new ArrayList<>();
    private record Item(Instant at, String text) { }

    public AwayReminders(Clock clock) { this.clock = Objects.requireNonNull(clock); }

    /** Only backfill times actually crossed in this process and inside the same retention bound. */
    static boolean dueDuring(LocalDateTime time, Instant left, Instant returned, Clock clock) {
        Instant at = time.atZone(clock.getZone()).toInstant();
        return !at.isBefore(left) && !at.isAfter(returned) && at.isAfter(returned.minus(RETENTION));
    }

    /** A long deadline lead can still be inside its normal reminder window after retention ends. */
    static boolean expiredDuring(LocalDateTime time, Instant left, Instant returned, Clock clock) {
        Instant at = time.atZone(clock.getZone()).toInstant();
        return !at.isBefore(left) && !at.isAfter(returned.minus(RETENTION));
    }

    public void add(Instant due, String text) {
        expire();
        if (text == null || text.isBlank() || !due.isAfter(clock.instant().minus(RETENTION))) return;
        // Bound the preview even for imported titles, and keep complete Unicode code points.
        String line = text.codePointCount(0,text.length()) > 180
                ? text.substring(0,text.offsetByCodePoints(0,180)) + "…" : text;
        items.add(new Item(due, line));
        // Course and event timers resume independently. Retain the latest by due time.
        items.sort(Comparator.comparing(Item::at));
        if (items.size() > LIMIT) items.removeFirst();
    }

    public String take() {
        expire();
        return items.isEmpty() ? "" : items.removeFirst().text();
    }

    public int size() {
        expire();
        return items.size();
    }

    public void clear() { items.clear(); }

    private void expire() {
        if (items.isEmpty()) return;
        Instant floor = clock.instant().minus(RETENTION);
        items.removeIf(item -> !item.at().isAfter(floor));
    }
}
