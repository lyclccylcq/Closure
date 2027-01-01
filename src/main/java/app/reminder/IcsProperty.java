package app.reminder;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** One unfolded iCalendar property. Parameters belong to every value in the property. */
record IcsProperty(String name, Map<String, String> parameters, String value) {
    private static final DateTimeFormatter[] LOCAL_DATE_TIME_FORMATTERS = {
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss"),
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmm")
    };
    private static final DateTimeFormatter[] OFFSET_DATE_TIME_FORMATTERS = {
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmssX"),
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmssXX"),
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmssXXX"),
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmX"),
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmXX"),
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmXXX")
    };

    static List<String> unfold(List<String> lines) {
        List<String> unfoldedLines = new ArrayList<>();
        StringBuilder current = null;
        for (String line : lines) {
            String cleanLine = ScheduleText.stripByteOrderMark(line);
            if (cleanLine == null || cleanLine.isBlank()) {
                continue;
            }

            if ((cleanLine.startsWith(" ") || cleanLine.startsWith("\t")) && current != null) {
                current.append(cleanLine.substring(1).stripTrailing());
            } else {
                if (current != null) unfoldedLines.add(current.toString());
                current = new StringBuilder(cleanLine.stripTrailing());
            }
        }
        if (current != null) unfoldedLines.add(current.toString());
        return unfoldedLines;
    }

    static IcsProperty parse(String line) {
        if (line == null || line.isBlank()) {
            return null;
        }

        String trimmedLine = ScheduleText.stripByteOrderMark(line).trim();
        int separatorIndex = firstUnquotedColonIndex(trimmedLine);
        if (separatorIndex <= 0) {
            return null;
        }

        List<String> parts = splitParameters(trimmedLine.substring(0, separatorIndex));
        if (parts.isEmpty() || parts.getFirst().isBlank()) {
            return null;
        }

        Map<String, String> parameters = new HashMap<>();
        for (int index = 1; index < parts.size(); index++) {
            String part = parts.get(index);
            int equalsIndex = part.indexOf('=');
            if (equalsIndex <= 0) {
                continue;
            }

            String key = part.substring(0, equalsIndex).trim().toUpperCase(Locale.ROOT);
            String value = unquote(part.substring(equalsIndex + 1).trim());
            parameters.put(key, value);
        }

        return new IcsProperty(
                parts.getFirst().trim().toUpperCase(Locale.ROOT),
                Map.copyOf(parameters),
                trimmedLine.substring(separatorIndex + 1).trim()
        );
    }

    private static int firstUnquotedColonIndex(String text) {
        boolean inQuotes = false;
        for (int index = 0; index < text.length(); index++) {
            char character = text.charAt(index);
            if (character == '"') {
                inQuotes = !inQuotes;
            } else if (character == ':' && !inQuotes) {
                return index;
            }
        }

        return -1;
    }

    private static List<String> splitParameters(String text) {
        List<String> parts = new ArrayList<>();
        StringBuilder currentPart = new StringBuilder();
        boolean inQuotes = false;
        for (int index = 0; index < text.length(); index++) {
            char character = text.charAt(index);
            if (character == '"') {
                inQuotes = !inQuotes;
            }
            if (character == ';' && !inQuotes) {
                parts.add(currentPart.toString());
                currentPart.setLength(0);
                continue;
            }

            currentPart.append(character);
        }

        parts.add(currentPart.toString());
        return parts;
    }

    private static String unquote(String text) {
        String value = text.trim();
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            value = value.substring(1, value.length() - 1);
        }

        return value.replace("^n", "\n")
                .replace("^N", "\n")
                .replace("^'", "\"")
                .replace("^^", "^");
    }

    String text() {
        if (value == null || value.isBlank()) {
            return "";
        }

        StringBuilder builder = new StringBuilder();
        boolean escaping = false;
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (escaping) {
                builder.append(character == 'n' || character == 'N' ? '\n' : character);
                escaping = false;
                continue;
            }

            if (character == '\\') {
                escaping = true;
            } else {
                builder.append(character);
            }
        }

        if (escaping) {
            builder.append('\\');
        }

        return builder.toString().trim();
    }

    LocalDateTime dateTime(int eventNumber) {
        return dateTime(value, eventNumber);
    }

    LocalDateTime dateTime(String text, int eventNumber) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("第 " + eventNumber + " 个日历事件时间格式无法识别：" + text);
        }

        String normalizedText = text.trim();
        try {
            if (dateOnly(normalizedText)) {
                return LocalDate.parse(normalizedText, DateTimeFormatter.BASIC_ISO_DATE).atStartOfDay();
            }

            LocalDateTime offsetDateTime = offsetDateTime(normalizedText);
            if (offsetDateTime != null) {
                return offsetDateTime;
            }

            LocalDateTime localDateTime = localDateTime(normalizedText);
            ZoneId timeZone = timeZone();
            if (timeZone != null) {
                return localDateTime.atZone(timeZone)
                        .withZoneSameInstant(ZoneId.systemDefault())
                        .toLocalDateTime();
            }

            return localDateTime;
        } catch (DateTimeParseException exception) {
            throw new IllegalArgumentException("第 " + eventNumber + " 个日历事件时间格式无法识别：" + text, exception);
        }
    }

    private boolean dateOnly(String text) {
        String valueType = parameters.getOrDefault("VALUE", "");
        return valueType.equalsIgnoreCase("DATE") || (!text.contains("T") && text.length() == 8);
    }

    private static LocalDateTime offsetDateTime(String text) {
        for (DateTimeFormatter formatter : OFFSET_DATE_TIME_FORMATTERS) {
            try {
                return OffsetDateTime.parse(text, formatter)
                        .atZoneSameInstant(ZoneId.systemDefault())
                        .toLocalDateTime();
            } catch (DateTimeParseException ignored) {
                // Try the next ICS date-time format.
            }
        }

        return null;
    }

    private static LocalDateTime localDateTime(String text) {
        for (DateTimeFormatter formatter : LOCAL_DATE_TIME_FORMATTERS) {
            try {
                return LocalDateTime.parse(text, formatter);
            } catch (DateTimeParseException ignored) {
                // Try the next ICS date-time format.
            }
        }

        throw new DateTimeParseException("Unsupported ICS date-time", text, 0);
    }

    private ZoneId timeZone() {
        String timeZoneId = parameters.get("TZID");
        if (timeZoneId == null || timeZoneId.isBlank()) {
            return null;
        }

        try {
            return ZoneId.of(timeZoneId);
        } catch (RuntimeException ignored) {
            return null;
        }
    }
}
