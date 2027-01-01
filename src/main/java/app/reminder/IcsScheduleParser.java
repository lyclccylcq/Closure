package app.reminder;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Collect properties for each VEVENT and preserve the source order of its occurrences. */
final class IcsScheduleParser {
    private IcsScheduleParser() {}

    static List<CourseScheduleEntry> parse(List<String> lines) {
        List<CourseScheduleEntry> entries = new ArrayList<>();
        int eventNumber = 0;
        Event event = null;
        for (String line : IcsProperty.unfold(lines)) {
            IcsProperty property = IcsProperty.parse(line);
            if (property == null) continue;
            if (property.name().equals("BEGIN") && property.value().equalsIgnoreCase("VEVENT")) {
                event = new Event(eventNumber + 1);
            } else if (property.name().equals("END") && property.value().equalsIgnoreCase("VEVENT")) {
                if (event != null) {
                    event.appendTo(entries);
                    eventNumber++;
                    event = null;
                }
            } else if (event != null) {
                event.add(property);
            }
        }
        return entries;
    }

    private static final class Event {
        private final int number;
        private final Map<String, List<IcsProperty>> properties = new HashMap<>();

        Event(int number) {
            this.number = number;
        }

        void add(IcsProperty property) {
            properties.computeIfAbsent(property.name(), ignored -> new ArrayList<>()).add(property);
        }

        private IcsProperty first(String name) {
            var values = properties.get(name);
            return values == null ? null : values.getFirst();
        }

        private String text(String name) {
            var field = first(name);
            return field == null ? "" : field.text();
        }

        void appendTo(List<CourseScheduleEntry> entries) {
            if (text("STATUS").equalsIgnoreCase("CANCELLED")) return;
            String title = text("SUMMARY");
            if (title.isBlank()) title = "课程表事件 " + number;
            String description = text("DESCRIPTION");
            String location = text("LOCATION");
            CourseReminderType type = CourseReminderType.fromText(title + " " + description);
            var start = first("DTSTART");
            if (start == null || start.value().isBlank()) {
                throw new IllegalArgumentException("第 " + number + " 个日历事件缺少 DTSTART");
            }
            LocalDateTime startsAt = start.dateTime(number);
            Duration duration = duration(startsAt);
            var times = new LinkedHashSet<>(IcsRecurrence.starts(startsAt, first("RRULE"), number));
            times.addAll(dates("RDATE"));
            times.removeAll(dates("EXDATE"));

            for (LocalDateTime time : times) {
                entries.add(new CourseScheduleEntry(title, time, duration == null ? null : time.plus(duration),
                        type, CourseScheduleEntry.defaultRemindBefore(type), location, description));
            }
        }

        private Duration duration(LocalDateTime start) {
            var end = first("DTEND");
            LocalDateTime endsAt = end == null || end.value().isBlank() ? null : end.dateTime(number);
            // Validate DURATION even when DTEND takes precedence.
            var field = first("DURATION");
            Duration duration = field == null ? null : parseDuration(field.value(), number);
            if (endsAt == null && duration != null) endsAt = start.plus(duration);
            return endsAt == null ? null : Duration.between(start, endsAt);
        }

        private Set<LocalDateTime> dates(String name) {
            Set<LocalDateTime> dates = new LinkedHashSet<>();
            for (var property : properties.getOrDefault(name, List.of())) {
                for (String token : property.value().split(",")) {
                    String value = token.trim();
                    if (value.isBlank()) continue;
                    // A PERIOD contributes its start, using the same TZID as the other values.
                    int slash = value.indexOf('/');
                    dates.add(property.dateTime(slash < 0 ? value : value.substring(0, slash), number));
                }
            }
            return dates;
        }
    }

    private static Duration parseDuration(String text, int eventNumber) {
        if (text == null || text.isBlank()) {
            return null;
        }

        String normalizedText = text.trim().toUpperCase(Locale.ROOT);
        boolean negative = normalizedText.startsWith("-");
        String unsignedText = normalizedText;
        if (normalizedText.startsWith("+") || normalizedText.startsWith("-")) {
            unsignedText = normalizedText.substring(1);
        }

        try {
            Duration duration;
            if (unsignedText.matches("P\\d+W")) {
                long weeks = Long.parseLong(unsignedText.substring(1, unsignedText.length() - 1));
                duration = Duration.ofDays(weeks * 7);
            } else {
                duration = Duration.parse(unsignedText);
            }

            return negative ? duration.negated() : duration;
        } catch (DateTimeParseException | NumberFormatException exception) {
            throw new IllegalArgumentException("第 " + eventNumber + " 个日历事件持续时间格式无法识别：" + text, exception);
        }
    }
}
