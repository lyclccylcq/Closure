package app.reminder;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CourseScheduleReminderTest {
    @Test void resumeUsesOriginalDueTimesEvenWhenDeadlineIsTomorrowAndIsIdempotent() {
        var clock = Clock.fixed(Instant.parse("2026-12-01T08:45:00Z"), ZoneId.of("Asia/Shanghai"));
        var now = LocalDateTime.now(clock);
        var missed = new CourseScheduleEntry("课", now.minusMinutes(45), null, CourseReminderType.CLASS, null, "", "");
        var due = new CourseScheduleEntry("截止", now.plusHours(23), null, CourseReminderType.DEADLINE, null, "", "");
        var old = new CourseScheduleEntry("过期", now.plusHours(24), null, CourseReminderType.DEADLINE, Duration.ofHours(48), "", "");
        var future = new CourseScheduleEntry("未来", now.plusMinutes(16), null, CourseReminderType.CLASS, null, "", "");
        var seen = new ArrayList<CourseReminderType>();
        var left = clock.instant().minusSeconds(3600);
        var reminder = new CourseScheduleReminder(clock, List.of(missed, missed, due, old, future), (kind, text, instant) -> {
            assertEquals(left, instant);
            seen.add(kind);
        });
        reminder.checkAfterWake(left.minusSeconds(86_400));
        reminder.checkAfterWake(left);
        reminder.checkNow();
        assertEquals(List.of(CourseReminderType.CLASS, CourseReminderType.DEADLINE), seen);
    }

    @Test void typedDispatchKeepsCourseAndDeadlineDistinctWithoutLookingAtTheirText() {
        var clock = Clock.fixed(Instant.parse("2026-12-01T08:45:00Z"),ZoneId.of("UTC"));
        var at = LocalDateTime.now(clock).plusMinutes(15);
        var course = new CourseScheduleEntry("Deadline",at,null,CourseReminderType.CLASS,Duration.ofMinutes(15),"","");
        var due = new CourseScheduleEntry("上课",at,null,CourseReminderType.DEADLINE,Duration.ofMinutes(15),"","");
        var seen = new ArrayList<CourseReminderType>();
        var reminder = new CourseScheduleReminder(clock,List.of(course,due),(kind,text) -> seen.add(kind));
        reminder.checkNow();
        reminder.checkNow();
        assertEquals(List.of(CourseReminderType.CLASS,CourseReminderType.DEADLINE),seen);
    }

    @Test
    void findsEntriesInsideReminderWindow() {
        CourseScheduleEntry entry = new CourseScheduleEntry(
                "操作系统",
                LocalDateTime.of(2026, 8, 7, 9, 0),
                null,
                CourseReminderType.CLASS,
                Duration.ofMinutes(15),
                "A201",
                ""
        );
        CourseScheduleReminder reminder = new CourseScheduleReminder(List.of(entry), message -> {
        });

        assertTrue(reminder.dueEntries(LocalDateTime.of(2026, 8, 7, 8, 44)).isEmpty());
        assertEquals(List.of(entry), reminder.dueEntries(LocalDateTime.of(2026, 8, 7, 8, 45)));
        assertEquals(List.of(entry), reminder.dueEntries(LocalDateTime.of(2026, 8, 7, 9, 0)));
        assertTrue(reminder.dueEntries(LocalDateTime.of(2026, 8, 7, 9, 1)).isEmpty());
    }

    @Test
    void checkNowFiresDueReminderOnlyOnce() {
        Clock clock = Clock.fixed(
                Instant.parse("2026-08-07T08:45:00+10:00"),
                ZoneId.of("Australia/Sydney")
        );
        CourseScheduleEntry entry = new CourseScheduleEntry(
                "测试课程",
                LocalDateTime.of(2026, 8, 7, 9, 0),
                null,
                CourseReminderType.CLASS,
                Duration.ofMinutes(15),
                "测试教室",
                ""
        );
        List<String> messages = new ArrayList<>();
        CourseScheduleReminder reminder = new CourseScheduleReminder(List.of(entry), clock, messages::add);

        reminder.checkNow();
        reminder.checkNow();

        assertEquals(1, messages.size());
        assertEquals("博士，上课提醒：测试课程 在 8月7日 09:00，地点：测试教室。", messages.getFirst());
    }
}
