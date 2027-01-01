package app.reminder;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Bounded expansion of a single RRULE. Explicit additions and exclusions belong to the event. */
record IcsRecurrence(String frequency, int interval, Integer count, LocalDateTime until,
                     Set<DayOfWeek> byDays, DayOfWeek weekStart) {
    private static final int MAX_OCCURRENCES = 500;

    static List<LocalDateTime> starts(LocalDateTime start, IcsProperty rule, int eventNumber) {
        if (rule == null || rule.value().isBlank()) return List.of(start);
        Map<String, String> parts = parseRuleParts(rule.value());
        String frequency = parts.get("FREQ");
        if (frequency == null || frequency.isBlank()) return List.of(start);

        LocalDateTime until = parts.containsKey("UNTIL")
                ? new IcsProperty("UNTIL", Map.of(), parts.get("UNTIL")).dateTime(eventNumber) : null;
        DayOfWeek weekStart = parseDay(parts.get("WKST"));
        Integer interval = nonNegativeInteger(parts.get("INTERVAL"));
        return new IcsRecurrence(frequency.toUpperCase(Locale.ROOT),
                interval == null || interval == 0 ? 1 : interval, nonNegativeInteger(parts.get("COUNT")), until,
                parseDays(parts.get("BYDAY")), weekStart == null ? DayOfWeek.MONDAY : weekStart)
                .occurrences(start);
    }

    private static Map<String, String> parseRuleParts(String text) {
        Map<String, String> ruleParts = new HashMap<>();
        for (String part : text.split(";")) {
            int equalsIndex = part.indexOf('=');
            if (equalsIndex <= 0) {
                continue;
            }

            ruleParts.put(
                    part.substring(0, equalsIndex).trim().toUpperCase(Locale.ROOT),
                    part.substring(equalsIndex + 1).trim()
            );
        }

        return ruleParts;
    }

    private static Integer nonNegativeInteger(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }

        try {
            int value = Integer.parseInt(text.trim());
            return value >= 0 ? value : null;
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    private static Set<DayOfWeek> parseDays(String text) {
        if (text == null || text.isBlank()) {
            return Set.of();
        }

        Set<DayOfWeek> days = EnumSet.noneOf(DayOfWeek.class);
        for (String part : text.split(",")) {
            DayOfWeek day = parseDay(part);
            if (day != null) {
                days.add(day);
            }
        }

        return Set.copyOf(days);
    }

    private static DayOfWeek parseDay(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }

        String dayText = text.trim().toUpperCase(Locale.ROOT);
        if (dayText.length() > 2) {
            dayText = dayText.substring(dayText.length() - 2);
        }

        return switch (dayText) {
            case "MO" -> DayOfWeek.MONDAY;
            case "TU" -> DayOfWeek.TUESDAY;
            case "WE" -> DayOfWeek.WEDNESDAY;
            case "TH" -> DayOfWeek.THURSDAY;
            case "FR" -> DayOfWeek.FRIDAY;
            case "SA" -> DayOfWeek.SATURDAY;
            case "SU" -> DayOfWeek.SUNDAY;
            default -> null;
        };
    }

    private List<LocalDateTime> occurrences(LocalDateTime start) {
        int limit = count == null ? MAX_OCCURRENCES : Math.min(count, MAX_OCCURRENCES);
        if (limit == 0) return List.of();
        LocalDateTime end = until == null && count == null ? start.plusYears(1) : until;
        if (frequency.equals("WEEKLY") && !byDays.isEmpty()) return weekly(start, end, limit);

        List<LocalDateTime> times = new ArrayList<>();
        LocalDateTime candidate = start;
        while (end == null || !candidate.isAfter(end)) {
            times.add(candidate);
            if (times.size() == limit) break;
            LocalDateTime next = nextOccurrence(candidate);
            if (next == null || !next.isAfter(candidate)) break;
            candidate = next;
        }
        return times;
    }

    private List<LocalDateTime> weekly(LocalDateTime start, LocalDateTime end, int limit) {
        var days = byDays.stream().sorted(Comparator.comparingInt(this::dayOffset)).toList();
        LocalDate week = start.toLocalDate().minusDays(dayOffset(start.getDayOfWeek()));
        List<LocalDateTime> times = new ArrayList<>();
        while (times.size() < limit) {
            for (DayOfWeek day : days) {
                LocalDateTime candidate = week.plusDays(dayOffset(day)).atTime(start.toLocalTime());
                if (candidate.isBefore(start)) continue;
                if (end != null && candidate.isAfter(end)) return times;
                times.add(candidate);
                if (times.size() == limit) return times;
            }
            week = week.plusWeeks(interval);
        }
        return times;
    }

    private int dayOffset(DayOfWeek day) {
        return Math.floorMod(day.getValue() - weekStart.getValue(), 7);
    }

    private LocalDateTime nextOccurrence(LocalDateTime candidate) {
        return switch (frequency) {
            case "MINUTELY" -> candidate.plusMinutes(interval);
            case "HOURLY" -> candidate.plusHours(interval);
            case "DAILY" -> candidate.plusDays(interval);
            case "WEEKLY" -> candidate.plusWeeks(interval);
            case "MONTHLY" -> candidate.plusMonths(interval);
            case "YEARLY" -> candidate.plusYears(interval);
            default -> null;
        };
    }
}
