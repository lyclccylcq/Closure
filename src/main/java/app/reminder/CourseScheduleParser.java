package app.reminder;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Detect the input format before trimming lines, since ICS continuation lines start with whitespace. */
public final class CourseScheduleParser {
    public List<CourseScheduleEntry> parse(Path scheduleFile) throws IOException {
        List<String> lines = CourseScheduleSourceReader.readLines(scheduleFile);
        return parseLines(lines);
    }

    public List<CourseScheduleEntry> parseLines(List<String> lines) {
        List<String> bomStrippedLines = lines.stream()
                .map(ScheduleText::stripByteOrderMark)
                .toList();

        int calendarStartIndex = firstCalendarStartIndex(bomStrippedLines);
        if (calendarStartIndex >= 0) {
            return IcsScheduleParser.parse(bomStrippedLines.subList(calendarStartIndex, bomStrippedLines.size()));
        }

        List<String> meaningfulLines = bomStrippedLines.stream()
                .map(String::trim)
                .filter(line -> !line.isEmpty() && !line.startsWith("#") && !isSpreadsheetSeparatorDirective(line))
                .toList();

        if (meaningfulLines.isEmpty()) {
            return List.of();
        }

        int headerIndex = firstHeaderIndex(meaningfulLines);
        if (headerIndex >= 0) {
            return parseCsv(meaningfulLines, headerIndex);
        }

        return parseFlexibleText(meaningfulLines);
    }

    private List<CourseScheduleEntry> parseCsv(List<String> lines, int headerIndex) {
        List<String> headers = ScheduleText.split(lines.get(headerIndex));
        Map<String, Integer> headerIndexes = headerIndexes(headers);
        List<CourseScheduleEntry> entries = new ArrayList<>();

        for (int index = headerIndex + 1; index < lines.size(); index++) {
            List<String> columns = ScheduleText.split(lines.get(index));
            entries.add(entryFromColumns(headerIndexes, columns, index + 1));
        }

        return entries;
    }

    private CourseScheduleEntry entryFromColumns(Map<String, Integer> headerIndexes, List<String> columns, int lineNumber) {
        String title = column(columns, headerIndexes, "title", "course", "courseTitle", "name", "subject", "summary",
                "event", "eventTitle", "activity", "module", "unit", "lesson", "课程", "课程名称",
                "标题", "事项", "活动", "名称", "科目", "主题");
        if (title.isBlank()) title = fallbackTitle(columns, List.of());
        String date = column(columns, headerIndexes, "date", "startDate", "日期", "开始日期");
        String startTime = column(columns, headerIndexes, "startTime", "开始时间", "time", "时间");
        String startDateTime = column(columns, headerIndexes, "start", "startsAt", "datetime", "startDate", "开始", "开始日期", "日期");
        String endDate = column(columns, headerIndexes, "endDate", "date", "结束日期", "日期");
        String endTime = column(columns, headerIndexes, "endTime", "结束时间");
        String endDateTime = column(columns, headerIndexes, "end", "endsAt", "endDate", "结束", "结束日期");
        String start = ScheduleTimes.combineDateAndTime(date, ScheduleTimes.rangeStart(startTime));
        String end = ScheduleTimes.combineDateAndTime(endDate, firstNonBlank(endTime, ScheduleTimes.rangeEnd(startTime)));
        LocalDateTime startsAt = ScheduleTimes.parseDateTime(
                firstNonBlank(start, ScheduleTimes.rangeStart(startDateTime)), lineNumber);
        LocalDateTime endsAt = ScheduleTimes.parseOptionalDateTime(
                firstNonBlank(end, firstNonBlank(endDateTime, ScheduleTimes.dateTimeRangeEnd(startDateTime))), lineNumber);
        CourseReminderType type = CourseReminderType.fromText(
                column(columns, headerIndexes, "type", "kind", "category", "类型")
        );
        Duration remindBefore = parseReminderDuration(
                column(columns, headerIndexes, "remindBeforeMinutes", "remind", "reminder", "reminderMinutes",
                        "reminderBefore", "提醒提前分钟", "提前分钟", "提前"),
                type
        );

        return new CourseScheduleEntry(
                title,
                startsAt,
                endsAt,
                type,
                remindBefore,
                column(columns, headerIndexes, "location", "where", "room", "venue", "地点", "教室"),
                column(columns, headerIndexes, "notes", "note", "description", "details", "备注", "说明")
        );
    }

    private List<CourseScheduleEntry> parseFlexibleText(List<String> lines) {
        List<CourseScheduleEntry> entries = new ArrayList<>();
        for (int index = 0; index < lines.size(); index++) {
            List<String> columns = ScheduleText.split(lines.get(index));
            if (columns.size() < 2) {
                continue;
            }

            CourseScheduleEntry simpleEntry = entryFromSimpleText(columns, index + 1);
            if (simpleEntry != null) {
                entries.add(simpleEntry);
                continue;
            }

            var rowTime = ScheduleTimes.find(columns, index + 1);
            if (rowTime == null) {
                continue;
            }

            String title = fallbackTitle(columns, rowTime.usedIndexes());
            CourseReminderType type = CourseReminderType.fromText(String.join(" ", columns));
            String location = fallbackLocation(columns, rowTime.usedIndexes(), title);
            String notes = fallbackNotes(columns, rowTime.usedIndexes(), title, location);
            entries.add(new CourseScheduleEntry(
                    title,
                    rowTime.startsAt(),
                    rowTime.endsAt(),
                    type,
                    CourseScheduleEntry.defaultRemindBefore(type),
                    location,
                    notes
            ));
        }

        if (entries.isEmpty()) {
            throw new IllegalArgumentException("没有找到可识别的课程时间。请确认文件里有日期和时间，或导出为 CSV/ICS 后再试。");
        }

        return entries;
    }

    private CourseScheduleEntry entryFromSimpleText(List<String> columns, int lineNumber) {
        if (!ScheduleTimes.canParseFullDateTime(columns.getFirst())) {
            return null;
        }

        LocalDateTime startsAt = ScheduleTimes.parseDateTime(columns.getFirst(), lineNumber);
        String title = firstNonBlank(columns.get(1), "课程表事件");
        boolean explicitType = columns.size() >= 3 && looksLikeReminderType(columns.get(2));
        CourseReminderType type = CourseReminderType.fromText(explicitType ? columns.get(2) : title);
        int nextDetailIndex = explicitType ? 3 : 2;
        Duration remindBefore = CourseScheduleEntry.defaultRemindBefore(type);
        if (nextDetailIndex < columns.size() && canParseReminderDuration(columns.get(nextDetailIndex))) {
            remindBefore = parseReminderDuration(columns.get(nextDetailIndex), type);
            nextDetailIndex++;
        }

        String location = nextDetailIndex < columns.size() ? columns.get(nextDetailIndex) : "";
        String notes = nextDetailIndex + 1 < columns.size()
                ? String.join(" ", columns.subList(nextDetailIndex + 1, columns.size()))
                : "";
        return new CourseScheduleEntry(title, startsAt, null, type, remindBefore, location, notes);
    }

    private static boolean looksLikeHeader(List<String> columns) {
        if (columns.size() < 2 || ScheduleTimes.canParseDateTime(columns.getFirst())) {
            return false;
        }

        long knownHeaderCount = columns.stream()
                .map(CourseScheduleParser::normalizeHeader)
                .filter(CourseScheduleParser::isKnownHeader)
                .count();
        return knownHeaderCount >= 2;
    }

    private static Map<String, Integer> headerIndexes(List<String> headers) {
        Map<String, Integer> indexes = new HashMap<>();
        for (int index = 0; index < headers.size(); index++) {
            indexes.put(normalizeHeader(headers.get(index)), index);
        }

        return indexes;
    }

    private static String normalizeHeader(String header) {
        return ScheduleText.stripByteOrderMark(header).trim().toLowerCase(Locale.ROOT)
                .replace(" ", "")
                .replace("_", "")
                .replace("-", "");
    }

    private static boolean isKnownHeader(String header) {
        return switch (header) {
            case "title", "course", "coursename", "name", "subject", "summary", "event", "eventtitle",
                 "activity", "module", "unit", "lesson", "class", "课程", "课程名称", "标题", "事项", "活动",
                 "名称", "科目", "主题", "date", "day", "when", "start", "from", "begin", "startsat",
                 "datetime", "startdatetime", "startdate", "startday", "starttime", "begintime",
                 "end", "to", "until", "finish", "endsat", "enddatetime", "enddate", "endtime",
                 "finishtime", "time", "日期", "上课日期", "开始", "开始日期", "开始日期时间", "开始时间",
                 "结束", "结束日期", "结束时间", "时间", "type", "kind", "category", "类型", "location",
                 "where", "room", "venue", "地点", "教室", "notes", "note", "description", "details",
                 "备注", "说明" -> true;
            default -> header.contains("date")
                    || header.contains("time")
                    || header.contains("日期")
                    || header.contains("时间");
        };
    }

    private static String column(List<String> columns, Map<String, Integer> headerIndexes, String... names) {
        for (String name : names) {
            Integer index = headerIndexes.get(normalizeHeader(name));
            if (index != null && index < columns.size()) {
                return columns.get(index);
            }
        }

        return "";
    }

    private static int firstCalendarStartIndex(List<String> lines) {
        for (int index = 0; index < lines.size(); index++) {
            if (lines.get(index).trim().equalsIgnoreCase("BEGIN:VCALENDAR")) {
                return index;
            }
        }

        return -1;
    }

    private static int firstHeaderIndex(List<String> lines) {
        int maxScanLines = Math.min(lines.size(), 20);
        for (int index = 0; index < maxScanLines; index++) {
            if (looksLikeHeader(ScheduleText.split(lines.get(index)))) {
                return index;
            }
        }

        return -1;
    }

    private static Duration parseReminderDuration(String text, CourseReminderType type) {
        if (text == null || text.isBlank()) {
            return CourseScheduleEntry.defaultRemindBefore(type);
        }

        String normalizedText = text.trim().toLowerCase(Locale.ROOT);
        if (normalizedText.endsWith("小时") || normalizedText.endsWith("hour") || normalizedText.endsWith("hours") || normalizedText.endsWith("h")) {
            return Duration.ofHours(Long.parseLong(normalizedText.replace("小时", "")
                    .replace("hours", "")
                    .replace("hour", "")
                    .replace("h", "")
                    .trim()));
        }
        if (normalizedText.endsWith("天") || normalizedText.endsWith("day") || normalizedText.endsWith("days") || normalizedText.endsWith("d")) {
            return Duration.ofDays(Long.parseLong(normalizedText.replace("天", "")
                    .replace("days", "")
                    .replace("day", "")
                    .replace("d", "")
                    .trim()));
        }

        return Duration.ofMinutes(Long.parseLong(normalizedText
                .replace("分钟", "")
                .replace("minutes", "")
                .replace("minute", "")
                .replace("min", "")
                .replace("m", "")
                .trim()));
    }

    private static boolean canParseReminderDuration(String text) {
        try {
            parseReminderDuration(text, CourseReminderType.CLASS);
            return true;
        } catch (RuntimeException exception) {
            return false;
        }
    }

    private static String fallbackTitle(List<String> columns, List<Integer> excludedIndexes) {
        for (int index = 0; index < columns.size(); index++) {
            String value = columns.get(index);
            if (!excludedIndexes.contains(index) && isUsefulText(value)) {
                return value.trim();
            }
        }

        return "课程表事件";
    }

    private static String fallbackLocation(List<String> columns, List<Integer> excludedIndexes, String title) {
        for (int index = 0; index < columns.size(); index++) {
            String value = columns.get(index);
            if (!excludedIndexes.contains(index) && !value.equals(title) && isUsefulText(value)) {
                return value.trim();
            }
        }

        return "";
    }

    private static String fallbackNotes(List<String> columns, List<Integer> excludedIndexes, String title, String location) {
        List<String> notes = new ArrayList<>();
        for (int index = 0; index < columns.size(); index++) {
            String value = columns.get(index);
            if (!excludedIndexes.contains(index)
                    && !value.equals(title)
                    && !value.equals(location)
                    && isUsefulText(value)) {
                notes.add(value.trim());
            }
        }

        return String.join(" ", notes);
    }

    private static boolean isUsefulText(String text) {
        return text != null
                && !text.isBlank()
                && !ScheduleTimes.canParseDateTime(text)
                && !ScheduleTimes.isTimeRange(text);
    }

    private static boolean looksLikeReminderType(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }

        String normalizedText = text.trim().toLowerCase(Locale.ROOT);
        return switch (normalizedText) {
            case "class", "course", "lesson", "lecture", "tutorial", "lab", "seminar",
                 "deadline", "due", "ddl", "上课", "课程", "课", "作业", "截止", "截止日期" -> true;
            default -> normalizedText.contains("deadline")
                    || normalizedText.contains("due")
                    || normalizedText.contains("ddl")
                    || normalizedText.contains("lecture")
                    || normalizedText.contains("tutorial")
                    || normalizedText.contains("截止");
        };
    }

    private static String firstNonBlank(String first, String second) {
        if (first != null && !first.isBlank()) {
            return first;
        }

        return second;
    }

    private static boolean isSpreadsheetSeparatorDirective(String line) {
        return line.toLowerCase(Locale.ROOT).startsWith("sep=");
    }
}
