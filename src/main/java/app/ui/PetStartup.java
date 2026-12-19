package app.ui;

import app.reminder.AiCourseScheduleImportConverter;
import app.reminder.CourseScheduleEntry;
import app.reminder.CourseScheduleRepository;
import app.reminder.EventReminderEntry;
import app.reminder.EventReminderRepository;
import app.reminder.QuietHours;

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

    private abstract static class BooleanSetting extends Preference<Boolean> {
        private final String name;
        BooleanSetting(Path path, String name) {
            super(path);
            this.name = name;
        }
        @Override Boolean missing() { return false; }
        @Override Boolean decode(String content) {
            return switch (content) {
                case "true" -> true;
                case "false" -> false;
                default -> throw new IllegalArgumentException("无法识别" + name + "偏好");
            };
        }
        @Override String encode(Boolean value) { return value.toString(); }
    }

    static final class MuteSetting extends BooleanSetting {
        MuteSetting(Path path) { super(path, "静音"); }
    }

    static final class AwaySetting extends BooleanSetting {
        AwaySetting(Path path) { super(path, "暂离"); }
    }

    static final class QuietSetting extends Preference<QuietHours.Settings> {
        QuietSetting(Path path) { super(path); }

        @Override QuietHours.Settings missing() { return QuietHours.Settings.defaults(); }
        @Override QuietHours.Settings decode(String content) {
            String[] parts = content.split(" ", -1);
            if (parts.length != 5 || !parts[0].equals("v1")) throw new IllegalArgumentException("无法识别免打扰偏好");
            return new QuietHours.Settings(Long.parseLong(parts[1]), QuietHours.Delivery.valueOf(parts[2]),
                    QuietHours.Delivery.valueOf(parts[3]), QuietHours.Delivery.valueOf(parts[4]));
        }
        @Override String encode(QuietHours.Settings s) {
            return "v1 " + s.until() + " " + s.course() + " " + s.deadline() + " " + s.event();
        }
    }

    /** Each preference has its own ordered writes. Never block first paint or overwrite a partial file. */
    private abstract static class Preference<T> {
        private final Path path;
        private CompletableFuture<Void> writes = CompletableFuture.completedFuture(null);

        Preference(Path path) { this.path = path; }
        abstract T missing();
        abstract T decode(String content);
        abstract String encode(T value);

        T read() {
            try {
                return decode(Files.readString(path).strip());
            } catch (NoSuchFileException missing) {
                return missing();
            } catch (IOException failed) {
                throw new UncheckedIOException(failed);
            }
        }

        CompletableFuture<Void> save(T value) {
            writes = writes.handle((done, error) -> null).thenRunAsync(() -> {
                try {
                    Path dir = Files.createDirectories(path.getParent());
                    Path temp = Files.createTempFile(dir, "preference-", ".tmp");
                    try {
                        Files.writeString(temp, encode(value));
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
