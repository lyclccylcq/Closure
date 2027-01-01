package app.ui;

import app.reminder.CourseReminderType;
import app.reminder.CourseScheduleRepository;
import app.reminder.EventReminderEntry;
import app.reminder.EventReminderRepository;
import app.reminder.EventReminderTextGenerator;
import app.reminder.QuietHours;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.SwingUtilities;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class DesktopScheduleTest {
    @TempDir Path temp;

    private PetStartup.Reminders saved(List<EventReminderEntry> events) throws Exception {
        var courses = new CourseScheduleRepository(temp.resolve("courses.csv"));
        var file = new EventReminderRepository(temp.resolve("events.csv"));
        file.save(events);
        return new PetStartup.Reminders(courses, List.of(), file, events);
    }

    @Test
    void routesCoursesAndConsumesSimultaneousEventsWithoutOverwritingTheNextOne() throws Exception {
        var at = LocalDateTime.of(2099, 5, 1, 9, 30);
        var first = new EventReminderEntry("first", at, "first message");
        var second = new EventReminderEntry("second", at, "second message");
        var later = new EventReminderEntry("later", at.plusHours(1), "later message");
        var saved = saved(List.of(first, second, later));
        var routes = new ArrayList<QuietHours.Kind>();
        try (var schedule = new DesktopSchedule(saved, (kind, text, due) -> routes.add(kind),
                () -> fail("Receiving reminders must not create a text generator"))) {
            var file = Files.writeString(temp.resolve("synthetic.csv"), "title,start\nLab,2099-05-01 09:30\n");
            var imported = schedule.importCourses(file);
            assertEquals(imported, schedule.courses());
            assertEquals(imported, saved.courses().load());
            SwingUtilities.invokeAndWait(() -> {
                schedule.courseDue(CourseReminderType.CLASS, "lab", Instant.EPOCH);
                schedule.courseDue(CourseReminderType.DEADLINE, "report", Instant.EPOCH);
                schedule.eventDue(first);
                schedule.eventDue(second);
            });
            assertEquals(List.of(QuietHours.Kind.COURSE, QuietHours.Kind.DEADLINE,
                    QuietHours.Kind.EVENT, QuietHours.Kind.EVENT), routes);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (schedule.events().size() > 1 && System.nanoTime() < deadline) Thread.sleep(10);
            assertEquals(List.of(later), schedule.events());
            assertEquals(List.of(later), saved.events().load());
        }
    }

    @Test
    void validatesBeforeLoadingAndDoesNotApplyAQueuedSnapshotAfterClosing() throws Exception {
        var saved = saved(List.of());
        var closes = new AtomicInteger();
        var generator = new EventReminderTextGenerator() {
            @Override public CompletableFuture<String> generateReminderText(String text, LocalDateTime when) {
                assertFalse(SwingUtilities.isEventDispatchThread());
                assertEquals("report", text);
                return CompletableFuture.completedFuture("due");
            }

            @Override public void close() { closes.incrementAndGet(); }
        };
        var loads = new AtomicInteger();
        var schedule = new DesktopSchedule(saved, (kind, text, due) -> fail("Closed owner must stay silent"), () -> {
            assertFalse(SwingUtilities.isEventDispatchThread());
            loads.incrementAndGet();
            return generator;
        });
        assertThrows(CompletionException.class, () -> schedule.createEvent(" ", 23, 59).join());
        assertThrows(CompletionException.class, () -> schedule.createEvent("report", 24, 0).join());
        assertEquals(0, loads.get());

        var created = new AtomicReference<List<EventReminderEntry>>();
        // Keep the EDT occupied just for this synthetic write so the posted snapshot must run after close.
        SwingUtilities.invokeAndWait(() -> {
            try {
                created.set(schedule.createEvent(" report ", 23, 59).orTimeout(5, TimeUnit.SECONDS).join());
            } finally {
                schedule.close();
                schedule.close();
            }
        });
        SwingUtilities.invokeAndWait(schedule::start);
        assertEquals(1, loads.get());
        assertEquals(1, closes.get());
        assertEquals("due", created.get().getFirst().reminderText());
        assertEquals(created.get(), saved.events().load());
        assertTrue(schedule.events().isEmpty());
        assertThrows(CompletionException.class, () -> schedule.createEvent("report", 23, 59).join());
    }

    @Test
    void aGeneratorThatArrivesAfterCloseIsReleasedWithoutSendingAnything() throws Exception {
        var started = new CountDownLatch(1);
        var ready = new CompletableFuture<EventReminderTextGenerator>();
        var released = new CountDownLatch(1);
        var calls = new AtomicInteger();
        var schedule = new DesktopSchedule(saved(List.of()), (kind, text, due) -> fail(), () -> {
            started.countDown();
            return ready.orTimeout(5, TimeUnit.SECONDS).join();
        });
        var result = schedule.createEvent("synthetic", 23, 59);
        assertTrue(started.await(5, TimeUnit.SECONDS));
        schedule.close();
        ready.complete(new EventReminderTextGenerator() {
            @Override public CompletableFuture<String> generateReminderText(String text, LocalDateTime when) {
                calls.incrementAndGet();
                return CompletableFuture.completedFuture("unexpected");
            }
            @Override public void close() { released.countDown(); }
        });
        assertInstanceOf(IllegalStateException.class, assertThrows(CompletionException.class, result::join).getCause());
        assertTrue(released.await(5, TimeUnit.SECONDS));
        assertEquals(0, calls.get());
        assertTrue(schedule.events().isEmpty());
    }
}
