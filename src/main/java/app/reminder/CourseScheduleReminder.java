package app.reminder;

import javax.swing.Timer;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.BiConsumer;

public final class CourseScheduleReminder {
    private static final int CHECK_INTERVAL_MILLIS = 30_000;

    private final Timer timer;
    private final Clock clock;
    @FunctionalInterface
    public interface TimedListener {
        void accept(CourseReminderType type, String text, Instant due);
    }

    private final TimedListener reminderListener;
    private final Set<String> firedReminderKeys = new HashSet<>();
    private List<CourseScheduleEntry> entries;

    public CourseScheduleReminder(List<CourseScheduleEntry> entries, Consumer<String> reminderListener) {
        this(entries, Clock.systemDefaultZone(), reminderListener);
    }

    CourseScheduleReminder(List<CourseScheduleEntry> entries, Clock clock, Consumer<String> reminderListener) {
        this(clock, entries, (type, text) -> reminderListener.accept(text));
        Objects.requireNonNull(reminderListener, "reminderListener");
    }

    public static CourseScheduleReminder typed(List<CourseScheduleEntry> entries,
                                               BiConsumer<CourseReminderType, String> listener) {
        return new CourseScheduleReminder(Clock.systemDefaultZone(), entries, listener);
    }

    CourseScheduleReminder(Clock clock, List<CourseScheduleEntry> entries, BiConsumer<CourseReminderType, String> listener) {
        this(clock, entries, (kind, text, due) -> listener.accept(kind, text));
        Objects.requireNonNull(listener, "listener");
    }

    public static CourseScheduleReminder timed(List<CourseScheduleEntry> entries, TimedListener listener) {
        return new CourseScheduleReminder(Clock.systemDefaultZone(), entries, listener);
    }

    CourseScheduleReminder(Clock clock, List<CourseScheduleEntry> entries, TimedListener reminderListener) {
        this.entries = new ArrayList<>(Objects.requireNonNull(entries, "entries"));
        this.clock = Objects.requireNonNull(clock, "clock");
        this.reminderListener = Objects.requireNonNull(reminderListener, "reminderListener");
        timer = new Timer(CHECK_INTERVAL_MILLIS, event -> checkNow());
        timer.setRepeats(true);
    }

    public void start() {
        if (!timer.isRunning()) {
            timer.start();
        }
        checkNow();
    }

    public synchronized void setEntries(List<CourseScheduleEntry> newEntries) {
        entries = new ArrayList<>(Objects.requireNonNull(newEntries, "newEntries"));
        firedReminderKeys.retainAll(entries.stream().map(CourseScheduleEntry::stableKey).collect(java.util.stream.Collectors.toSet()));
        checkNow();
    }

    public synchronized List<CourseScheduleEntry> entries() {
        return List.copyOf(entries);
    }

    public void dispose() {
        timer.stop();
    }

    public synchronized void checkNow() {
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), clock.getZone());
        for (CourseScheduleEntry entry : dueEntries(now)) {
            fire(entry, entry.startsAt().minus(entry.remindBefore()));
        }
    }

    /** Called before the pet leaves the away state, while all due items still use silent routing. */
    public synchronized void checkAfterWake(Instant left) {
        Instant now = clock.instant();
        for (var entry : List.copyOf(entries)) {
            LocalDateTime due = entry.startsAt().minus(entry.remindBefore());
            if (AwayReminders.dueDuring(due, left, now, clock)) fire(entry, due);
            else if (AwayReminders.expiredDuring(due, left, now, clock)) firedReminderKeys.add(entry.stableKey());
        }
    }

    private void fire(CourseScheduleEntry entry, LocalDateTime due) {
        if (firedReminderKeys.add(entry.stableKey()))
            reminderListener.accept(entry.type(), formatReminder(entry), due.atZone(clock.getZone()).toInstant());
    }

    synchronized List<CourseScheduleEntry> dueEntries(LocalDateTime now) {
        List<CourseScheduleEntry> dueEntries = new ArrayList<>();
        for (CourseScheduleEntry entry : entries) {
            if (firedReminderKeys.contains(entry.stableKey())) {
                continue;
            }

            LocalDateTime remindAt = entry.startsAt().minus(entry.remindBefore());
            if (!now.isBefore(remindAt) && now.isBefore(entry.startsAt().plus(Duration.ofMinutes(1)))) {
                dueEntries.add(entry);
            }
        }

        return dueEntries;
    }

    private String formatReminder(CourseScheduleEntry entry) {
        String leadText = entry.type() == CourseReminderType.DEADLINE ? "Deadline" : "上课";
        String placeText = entry.location().isBlank() ? "" : "，地点：" + entry.location();
        return "博士，" + leadText + "提醒：" + entry.title() + " 在 " + formatStartTime(entry) + placeText + "。";
    }

    private String formatStartTime(CourseScheduleEntry entry) {
        LocalDateTime startsAt = entry.startsAt();
        return startsAt.getMonthValue() + "月" + startsAt.getDayOfMonth() + "日 "
                + String.format("%02d:%02d", startsAt.getHour(), startsAt.getMinute());
    }
}
