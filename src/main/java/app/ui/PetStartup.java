package app.ui;

import app.reminder.AiCourseScheduleImportConverter;
import app.reminder.CourseScheduleEntry;
import app.reminder.CourseScheduleRepository;
import app.reminder.EventReminderEntry;
import app.reminder.EventReminderRepository;

import javax.swing.SwingUtilities;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** The EDT owns the lifecycle. A late result must be released rather than attached to a closed pet. */
final class PetStartup implements AutoCloseable {
    private final CompletableFuture<Void> painted = new CompletableFuture<>();
    private boolean closed;

    CompletableFuture<Void> firstPaint() {
        return painted.copy();
    }

    void painted() {
        if (!painted.isDone()) painted.complete(null);
    }

    void afterPaint(Runnable start) {
        painted.thenRun(() -> SwingUtilities.invokeLater(() -> {
            if (!closed) start.run();
        }));
    }

    <T> void prepare(Supplier<T> load, Consumer<T> attach, Consumer<T> discard, Runnable failed) {
        afterPaint(() -> CompletableFuture.supplyAsync(load, Thread::startVirtualThread)
                .whenComplete((result, error) -> SwingUtilities.invokeLater(() -> {
                    if (error != null) {
                        if (!closed) failed.run();
                    } else if (closed) {
                        discard.accept(result);
                    } else {
                        attach.accept(result);
                    }
                })));
    }

    @Override public void close() {
        closed = true;
        painted.cancel(false);
    }

    /** One local preference. Serialize rapid toggles off the UI thread. */
    static final class MuteSetting {
        private final Path path;
        private CompletableFuture<Void> writes = CompletableFuture.completedFuture(null);

        MuteSetting(Path path) { this.path = path; }

        boolean read() {
            try {
                return switch (Files.readString(path).strip()) {
                    case "true" -> true;
                    case "false" -> false;
                    default -> throw new IllegalArgumentException("无法识别静音偏好");
                };
            } catch (NoSuchFileException missing) {
                return false;
            } catch (IOException failed) {
                throw new UncheckedIOException(failed);
            }
        }

        CompletableFuture<Void> save(boolean muted) {
            writes = writes.handle((done, error) -> null).thenRunAsync(() -> {
                try {
                    Path dir = Files.createDirectories(path.getParent());
                    Path temp = Files.createTempFile(dir, "mute-", ".tmp");
                    try {
                        Files.writeString(temp, Boolean.toString(muted));
                        Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    } finally {
                        Files.deleteIfExists(temp);
                    }
                } catch (IOException failed) {
                    throw new UncheckedIOException(failed);
                }
            }, Thread::startVirtualThread);
            return writes;
        }

        CompletableFuture<Void> pending() { return writes.copy(); }
    }

    record Reminders(CourseScheduleRepository courses, List<CourseScheduleEntry> schedule,
                     EventReminderRepository events, List<EventReminderEntry> today) {
        static Reminders load() {
            var courses = CourseScheduleRepository.userDefault(AiCourseScheduleImportConverter.fromEnvironment());
            var events = EventReminderRepository.userDefault();
            List<CourseScheduleEntry> schedule;
            List<EventReminderEntry> today;
            try {
                schedule = courses.load();
            } catch (IOException | IllegalArgumentException invalid) {
                System.err.println("课程表读取失败，已保留原文件。");
                schedule = List.of();
            }
            try {
                today = events.loadForDate(LocalDate.now());
            } catch (IOException | IllegalArgumentException invalid) {
                System.err.println("事件提醒读取失败，已保留原文件。");
                today = List.of();
            }
            return new Reminders(courses, schedule, events, today);
        }
    }
}
