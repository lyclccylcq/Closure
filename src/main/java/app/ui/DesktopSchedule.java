package app.ui;

import app.reminder.AiEventReminderTextGenerator;
import app.reminder.CourseReminderType;
import app.reminder.CourseScheduleEntry;
import app.reminder.CourseScheduleReminder;
import app.reminder.CourseScheduleRepository;
import app.reminder.EventReminder;
import app.reminder.EventReminderEntry;
import app.reminder.EventReminderRepository;
import app.reminder.EventReminderTextGenerator;
import app.reminder.QuietHours;
import app.reminder.TodayReminderTime;

import javax.swing.SwingUtilities;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Supplier;

/** Owns the two reminder timers. The window decides how to present each due item. */
final class DesktopSchedule implements AutoCloseable {
    @FunctionalInterface
    interface Delivery {
        void due(QuietHours.Kind kind, String text, Instant due);
    }

    private final Delivery delivery;
    private final CourseScheduleRepository courseFile;
    private final CourseScheduleReminder courses;
    private final EventReminderRepository eventFile;
    private final EventReminder events;
    private final Supplier<EventReminderTextGenerator> generatorFactory;
    private CompletableFuture<EventReminderTextGenerator> generator;
    private volatile boolean closed;

    DesktopSchedule(PetStartup.Reminders saved, Delivery delivery) {
        this(saved, delivery, AiEventReminderTextGenerator::fromEnvironment);
    }

    DesktopSchedule(PetStartup.Reminders saved, Delivery delivery, Supplier<EventReminderTextGenerator> generatorFactory) {
        this.delivery = delivery;
        this.generatorFactory = generatorFactory;
        courseFile = saved.courses();
        eventFile = saved.events();
        courses = CourseScheduleReminder.timed(saved.schedule(), this::courseDue);
        events = new EventReminder(saved.today(), this::eventDue);
    }

    void start() {
        if (closed) return;
        courses.start();
        if (!closed) events.start();
    }

    void checkAfterWake(Instant leftAt) {
        if (closed) return;
        // The owner keeps away mode active until both timers have checked for missed items.
        courses.checkAfterWake(leftAt);
        events.checkAfterWake(leftAt);
    }

    List<CourseScheduleEntry> courses() { return courses.entries(); }
    List<EventReminderEntry> events() { return events.entries(); }

    void courseDue(CourseReminderType type, String text, Instant due) {
        if (closed) return;
        var kind = type == CourseReminderType.DEADLINE ? QuietHours.Kind.DEADLINE : QuietHours.Kind.COURSE;
        delivery.due(kind, text, due);
    }

    void eventDue(EventReminderEntry entry) {
        if (closed) return;
        delivery.due(QuietHours.Kind.EVENT, entry.reminderText(), entry.remindAt().atZone(ZoneId.systemDefault()).toInstant());
        // A one-shot is consumed even if the current quiet policy suppresses its presentation.
        CompletableFuture.runAsync(() -> remove(entry));
    }

    /** The file chooser calls this on its import worker. Capture the quiet route at detection time. */
    List<CourseScheduleEntry> importCourses(Path path) {
        if (closed) throw new IllegalStateException("日程服务已关闭");
        try {
            List<CourseScheduleEntry> imported = courseFile.importAndSave(path);
            if (!closed) courses.setEntries(imported);
            return imported;
        } catch (IOException | IllegalArgumentException error) {
            throw new IllegalArgumentException(error.getMessage(), error);
        }
    }

    CompletableFuture<List<EventReminderEntry>> createEvent(String text, int hour, int minute) {
        if (text == null || text.isBlank()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("事件内容不能为空"));
        }
        LocalDateTime remindAt;
        try {
            remindAt = TodayReminderTime.atToday(hour, minute);
            if (remindAt.isBefore(LocalDateTime.now().withSecond(0).withNano(0))) {
                throw new IllegalArgumentException("今天这个时间已经过去了");
            }
        } catch (IllegalArgumentException error) {
            return CompletableFuture.failedFuture(error);
        }

        String event = text.trim();
        return generator().thenComposeAsync(client -> {
                    if (closed) throw new IllegalStateException("日程服务已关闭");
                    return client.generateReminderText(event, remindAt);
                })
                .thenApplyAsync(message -> save(new EventReminderEntry(event, remindAt, message)));
    }

    private synchronized CompletableFuture<EventReminderTextGenerator> generator() {
        if (closed) return CompletableFuture.failedFuture(new IllegalStateException("日程服务已关闭"));
        if (generator == null) generator = CompletableFuture.supplyAsync(generatorFactory);
        return generator;
    }

    private List<EventReminderEntry> save(EventReminderEntry entry) {
        try {
            // Queue each snapshot under the same lock as its disk update. This also orders
            // simultaneous due events relative to a newly created event.
            synchronized (eventFile) {
                var saved = eventFile.add(entry);
                SwingUtilities.invokeLater(() -> {
                    if (!closed) events.setEntries(saved);
                });
                return saved;
            }
        } catch (IOException | IllegalArgumentException error) {
            throw new CompletionException("事件提醒保存失败：" + error.getMessage(), error);
        }
    }

    private void remove(EventReminderEntry entry) {
        try {
            synchronized (eventFile) {
                eventFile.remove(entry);
                SwingUtilities.invokeLater(() -> {
                    if (!closed) events.setEntries(events.entries().stream().filter(item -> !item.equals(entry)).toList());
                });
            }
        } catch (IOException | IllegalArgumentException error) {
            System.out.println("事件提醒移除失败：" + error.getMessage());
        }
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        courses.dispose();
        events.dispose();
        if (generator != null) generator.thenAccept(EventReminderTextGenerator::close);
    }
}
