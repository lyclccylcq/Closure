package app.reminder;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;

/** Local dates and time ranges in spreadsheets and free-form rows. ICS has separate zone rules. */
final class ScheduleTimes {
    private static final DateTimeFormatter[] DATE_TIME_FORMATTERS = {
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"),
            formatter("yyyy-M-d H:mm"),
            formatter("yyyy-M-d H:mm:ss"),
            formatter("yyyy-M-d h:mm a"),
            DateTimeFormatter.ofPattern("yyyy/M/d H:mm"),
            formatter("yyyy/M/d H:mm:ss"),
            formatter("yyyy/M/d h:mm a"),
            DateTimeFormatter.ofPattern("yyyy.M.d H:mm"),
            formatter("yyyy.M.d H:mm:ss"),
            formatter("d/M/yyyy H:mm"),
            formatter("d/M/yyyy H:mm:ss"),
            formatter("d/M/yyyy h:mm a"),
            formatter("d/M/yy H:mm"),
            formatter("d/M/yy H:mm:ss"),
            formatter("d/M/yy h:mm a"),
            DateTimeFormatter.ISO_LOCAL_DATE_TIME
    };
    private static final DateTimeFormatter[] DATE_FORMATTERS = {
            DateTimeFormatter.ISO_LOCAL_DATE,
            formatter("yyyy-M-d"),
            DateTimeFormatter.ofPattern("yyyy/M/d"),
            DateTimeFormatter.ofPattern("yyyy.M.d"),
            formatter("yyyy年M月d日"),
            formatter("d/M/yyyy"),
            formatter("d/M/yy")
    };
    private static final DateTimeFormatter[] TIME_FORMATTERS = {
            formatter("H:mm"),
            formatter("H:mm:ss"),
            formatter("h:mm a")
    };

    private ScheduleTimes() {}

    record Match(LocalDateTime startsAt, LocalDateTime endsAt, List<Integer> usedIndexes) {}

    /** Search split date/time pairs before full timestamps, and date-only deadlines last. */
    static Match find(List<String> columns, int lineNumber) {
        for (int index = 0; index + 1 < columns.size(); index++) {
            LocalDate date = dateOnly(columns.get(index));
            if (date == null) continue;
            String time = columns.get(index + 1);
            LocalTime start = timeOnly(rangeStart(time));
            if (start == null) continue;
            LocalTime end = timeOnly(rangeEnd(time));
            if (end == null && index + 2 < columns.size()) end = timeOnly(columns.get(index + 2));
            return new Match(date.atTime(start), end == null ? null : date.atTime(end), List.of(index, index + 1));
        }

        for (int index = 0; index < columns.size(); index++) {
            String column = columns.get(index);
            if (canParseFullDateTime(column)) {
                LocalDateTime startsAt = parseDateTime(column, lineNumber);
                LocalDateTime endsAt = null;
                if (index + 1 < columns.size() && canParseFullDateTime(columns.get(index + 1))) {
                    endsAt = parseDateTime(columns.get(index + 1), lineNumber);
                }
                return new Match(startsAt, endsAt, List.of(index));
            }
        }

        for (int index = 0; index < columns.size(); index++) {
            LocalDate date = dateOnly(columns.get(index));
            if (date != null) return new Match(date.atTime(23, 59), null, List.of(index));
        }
        return null;
    }

    static LocalDateTime parseDateTime(String text, int lineNumber) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("第 " + lineNumber + " 行缺少时间");
        }

        String trimmedText = ScheduleText.stripByteOrderMark(text).trim();
        String normalizedText = normalizeDateTimeText(text);
        String[] candidates = parseCandidates(normalizedText, trimmedText);
        for (DateTimeFormatter formatter : DATE_TIME_FORMATTERS) {
            for (String candidate : candidates) {
                try {
                    return LocalDateTime.parse(candidate, formatter);
                } catch (DateTimeParseException ignored) {
                    // Try the next supported format.
                }
            }
        }

        LocalDate date = parseNormalizedDate(normalizedText);
        if (date != null) return date.atTime(23, 59);
        throw new IllegalArgumentException("第 " + lineNumber + " 行时间格式无法识别：" + text);
    }

    static boolean canParseDateTime(String text) {
        try {
            parseDateTime(text, 1);
            return true;
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    static boolean canParseFullDateTime(String text) {
        if (text == null || text.isBlank() || dateOnly(text) != null) {
            return false;
        }

        return canParseDateTime(text);
    }

    private static LocalDate dateOnly(String text) {
        return text == null || text.isBlank() ? null : parseNormalizedDate(normalizeDateTimeText(text));
    }

    private static LocalDate parseNormalizedDate(String normalizedText) {
        for (DateTimeFormatter formatter : DATE_FORMATTERS) {
            try {
                return LocalDate.parse(normalizedText, formatter);
            } catch (DateTimeParseException ignored) {
                // Try the next supported format.
            }
        }
        return null;
    }

    private static LocalTime timeOnly(String text) {
        if (text == null || text.isBlank()) return null;
        String normalizedText = normalizeDateTimeText(text);
        for (DateTimeFormatter formatter : TIME_FORMATTERS) {
            try {
                return LocalTime.parse(normalizedText, formatter);
            } catch (DateTimeParseException ignored) {
                // Try the next supported format.
            }
        }
        return null;
    }

    static boolean isTimeRange(String text) {
        return timeOnly(rangeStart(text)) != null;
    }

    static LocalDateTime parseOptionalDateTime(String text, int lineNumber) {
        if (text == null || text.isBlank()) {
            return null;
        }

        return parseDateTime(text, lineNumber);
    }

    static String combineDateAndTime(String date, String time) {
        if (date == null || date.isBlank() || time == null || time.isBlank()) {
            return "";
        }

        return date.trim() + " " + time.trim();
    }

    static String rangeStart(String text) {
        List<String> parts = splitRange(text);
        if (parts.isEmpty()) {
            return "";
        }

        return parts.getFirst();
    }

    static String rangeEnd(String text) {
        List<String> parts = splitRange(text);
        if (parts.size() < 2) {
            return "";
        }

        return parts.get(1);
    }

    static String dateTimeRangeEnd(String text) {
        String start = rangeStart(text);
        String end = rangeEnd(text);
        if (end.isBlank()) {
            return "";
        }
        if (timeOnly(end) == null) {
            return end;
        }

        String datePrefix = datePrefix(start);
        if (datePrefix.isBlank()) {
            return end;
        }

        return datePrefix + " " + end;
    }

    private static List<String> splitRange(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }

        String normalizedText = normalizeDateTimeText(text)
                .replace("—", "-")
                .replace("–", "-")
                .replace("~", "-")
                .replace("至", "-")
                .replace("到", "-");
        int separatorIndex = rangeSeparatorIndex(normalizedText);
        if (separatorIndex < 0) {
            return List.of(normalizedText.trim());
        }

        String first = normalizedText.substring(0, separatorIndex).trim();
        String second = normalizedText.substring(separatorIndex + 1).trim();
        if (endsWithAmPm(second) && !endsWithAmPm(first)) {
            first = first + " " + amPmSuffix(second);
        }

        return List.of(first, second);
    }

    private static int rangeSeparatorIndex(String text) {
        for (int index = 0; index < text.length(); index++) {
            if (text.charAt(index) != '-') {
                continue;
            }

            String before = text.substring(0, index).trim();
            if (looksLikeClockText(before)) {
                return index;
            }
        }

        return -1;
    }

    private static boolean looksLikeClockText(String text) {
        return text.contains(":") || endsWithAmPm(text);
    }

    private static String datePrefix(String dateTimeText) {
        if (dateTimeText == null || dateTimeText.isBlank()) {
            return "";
        }

        String[] parts = dateTimeText.trim().split("\\s+");
        if (parts.length < 2) {
            return "";
        }

        int timePartCount = endsWithAmPm(dateTimeText) && parts.length >= 3 ? 2 : 1;
        return String.join(" ", java.util.Arrays.copyOf(parts, parts.length - timePartCount));
    }

    private static DateTimeFormatter formatter(String pattern) {
        return new DateTimeFormatterBuilder()
                .parseCaseInsensitive()
                .appendPattern(pattern)
                .toFormatter(Locale.ENGLISH);
    }

    private static String[] parseCandidates(String first, String second) {
        if (first.equals(second)) {
            return new String[]{first};
        }

        return new String[]{first, second};
    }

    private static String normalizeDateTimeText(String text) {
        return ScheduleText.stripByteOrderMark(text).trim()
                .replace('T', ' ')
                .replace('：', ':')
                .replace("上午", "AM")
                .replace("下午", "PM")
                .replaceAll("(?i)(\\d)(am|pm)\\b", "$1 $2")
                .replaceAll("(?i)\\bam\\b", "AM")
                .replaceAll("(?i)\\bpm\\b", "PM");
    }

    private static boolean endsWithAmPm(String text) {
        String normalizedText = text.trim().toUpperCase(Locale.ROOT);
        return normalizedText.endsWith(" AM") || normalizedText.endsWith(" PM");
    }

    private static String amPmSuffix(String text) {
        String normalizedText = text.trim().toUpperCase(Locale.ROOT);
        if (normalizedText.endsWith(" AM")) {
            return "AM";
        }
        if (normalizedText.endsWith(" PM")) {
            return "PM";
        }

        return "";
    }
}
