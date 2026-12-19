package app.reminder;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EventReminderTest {
    @Test
    void wakeCatchesOnlyElapsedTimesInThisSessionAndDoesNotRepeatSameMinuteNotices() {
        var clock = Clock.fixed(Instant.parse("2026-08-05T14:30:00Z"), ZoneId.of("Australia/Sydney"));
        var now = LocalDateTime.now(clock);
        var old = new EventReminderEntry("过期", now.minusDays(1), "过期");
        var before = new EventReminderEntry("之前", now.minusHours(2), "之前");
        var crossed = new EventReminderEntry("跨午夜", now.minusHours(1), "跨午夜");
        var due = new EventReminderEntry("到点", now, "到点");
        var later = new EventReminderEntry("之后", now.plusSeconds(1), "之后");
        var seen = new ArrayList<EventReminderEntry>();
        var reminder = new EventReminder(List.of(old, before, crossed, crossed, due, due, later), clock, seen::add);
        reminder.checkNow();
        reminder.checkAfterWake(clock.instant().minusSeconds(3600));
        reminder.checkAfterWake(clock.instant().minusSeconds(3600));
        reminder.checkNow();
        assertEquals(List.of(due, crossed), seen);
        reminder.checkAfterWake(clock.instant().minusSeconds(90_000));
        assertEquals(List.of(due, crossed, before), seen);
    }

    @Test
    void findsEntriesInsideReminderWindow() {
        EventReminderEntry entry = new EventReminderEntry(
                "开组会",
                LocalDateTime.of(2026, 8, 5, 14, 30),
                "博士，组会时间到了。"
        );
        EventReminder reminder = new EventReminder(List.of(entry), firedEntry -> {
        });

        assertTrue(reminder.dueEntries(LocalDateTime.of(2026, 8, 5, 14, 29)).isEmpty());
        assertEquals(List.of(entry), reminder.dueEntries(LocalDateTime.of(2026, 8, 5, 14, 30)));
        assertEquals(List.of(entry), reminder.dueEntries(LocalDateTime.of(2026, 8, 5, 14, 30, 59)));
        assertTrue(reminder.dueEntries(LocalDateTime.of(2026, 8, 5, 14, 31)).isEmpty());
    }

    @Test
    void checkNowFiresDueEventOnlyOnce() {
        Clock clock = Clock.fixed(
                Instant.parse("2026-08-05T04:30:00Z"),
                ZoneId.of("Australia/Sydney")
        );
        EventReminderEntry entry = new EventReminderEntry(
                "提交作业",
                LocalDateTime.of(2026, 8, 5, 14, 30),
                "博士，作业提交时间到了，该处理一下了。"
        );
        List<EventReminderEntry> firedEntries = new ArrayList<>();
        EventReminder reminder = new EventReminder(List.of(entry), clock, firedEntries::add);

        reminder.checkNow();
        reminder.checkNow();

        assertEquals(List.of(entry), firedEntries);
    }
}
