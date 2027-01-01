package app.ui;

import app.reminder.CourseReminderType;
import app.reminder.CourseScheduleRepository;
import app.reminder.EventReminderEntry;
import app.reminder.EventReminderRepository;

import java.time.Instant;
import java.util.List;

/** Install the real desktop callbacks with temporary files, without starting any online service. */
public final class PetScheduleFixture {
    private final DesktopSchedule schedule;

    public PetScheduleFixture(PetWindow pet, EventReminderRepository repository, List<EventReminderEntry> entries) {
        var courses = new CourseScheduleRepository(repository.remindersPath().resolveSibling("test-courses.csv"));
        schedule = pet.startReminders(new PetStartup.Reminders(courses, List.of(), repository, entries));
    }

    public void courseDue(CourseReminderType type, String text, Instant due) {
        schedule.courseDue(type, text, due);
    }

    public void eventDue(EventReminderEntry entry) {
        schedule.eventDue(entry);
    }

    public List<EventReminderEntry> entries() {
        return schedule.events();
    }
}
