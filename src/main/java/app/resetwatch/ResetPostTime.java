package app.resetwatch;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.Locale;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import static app.resetwatch.ResetFeed.Timing;

/** A single explicit time in the original English text of an already validated reset preview. */
record ResetPostTime(Instant instant, Timing timing) {
    private static final DateTimeFormatter MONTH = new DateTimeFormatterBuilder().parseCaseInsensitive()
            .appendPattern("MMM").toFormatter(Locale.ENGLISH);
    private static final Pattern DATE = Pattern.compile("\\b(?:today|tomorrow|\\d{4}-\\d{2}-\\d{2}|"
            + "(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|"
            + "sep(?:tember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\\.? (\\d{1,2})(?:st|nd|rd|th)?(?:,? (\\d{4}))?)\\b");
    private static final Pattern CLOCK = Pattern.compile("(?<![\\d.:])\\b(?:(by|before|at) )?(\\d{1,2})(?::(\\d{2}))?"
            + " ?(am|pm)? ?(pst|pdt|pt|pacific(?: (?:standard |daylight )?time)?|est|edt|et|eastern time|utc|gmt)\\b(?! ?[+-]\\d)");
    private static final Pattern UNCERTAIN = Pattern.compile("\\?|\\b(?:no|not|never|won't|isn't|maybe|might|could|if|"
            + "cancelled|canceled|instead|or|between|after|around|roughly|tentative|possibly|unless|unsure)\\b");
    private static final Pattern OTHER_TIME = Pattern.compile("\\b(?:\\d{1,2}(:\\d{2}| ?[ap]m)|[pe][sd]?t|utc|gmt|pacific|eastern)\\b");
    // A date can precede the reset, follow the time, or be in the sentence before "Lands by ...".
    private static final Pattern CLAIM = Pattern.compile("(?:@day[^.!]{0,60})?\\b(?:resets?|resetting|another one)\\b"
            + "(?:(?:[ ,:]+(?:is|will|be|for|all|users|limits|on|coming|land|landing|lands|scheduled|@day)){0,10}[ ,:]+"
            + "|[^.!]{0,100}[.!] (?:it )?lands? )@time(?:,? (?:on )?@day)?");

    static ResetPostTime parse(String original, Instant posted) {
        if (original == null || original.length() > 500) return null;
        String text = original.toLowerCase(Locale.ROOT).replaceAll("https?://\\S+", " ")
                .replace("a.m.", "am").replace("p.m.", "pm").replace('’', '\'')
                .replaceAll("\\s+", " ").strip();
        if (text.contains("@day") || text.contains("@time") || UNCERTAIN.matcher(text).find()) return null;
        var date = DATE.matcher(text);
        if (!date.find()) return null;
        var day = date.toMatchResult();
        if (date.find()) return null;
        // Normalize "by tomorrow at 4pm" to the same order as "tomorrow by 4pm".
        String dated = date.replaceFirst("@day").replaceAll("\\b(by|before) @day (?:at )?(?=\\d)", "@day $1 ");
        var clock = CLOCK.matcher(dated);
        if (!clock.find()) return null;
        var time = clock.toMatchResult();
        String schedule = clock.replaceFirst("@time");
        var claim = CLAIM.matcher(schedule);
        if (OTHER_TIME.matcher(schedule).find() || !claim.find() || !claim.group().contains("@day")) return null;

        int hour = Integer.parseInt(time.group(2));
        int minute = time.group(3) == null ? 0 : Integer.parseInt(time.group(3));
        if (time.group(4) != null) {
            if (hour < 1 || hour > 12) return null;
            hour = hour % 12 + ("pm".equals(time.group(4)) ? 12 : 0);
        } else if (time.group(3) == null) return null;
        try {
            ZoneId zone = zone(time.group(5));
            LocalDate base = posted.atZone(zone).toLocalDate();
            var local = date(day, base).atTime(hour, minute);
            var offsets = zone.getRules().getValidOffsets(local);
            if (offsets.size() != 1) return null; // Missing or ambiguous wall time across a DST change.
            Instant instant = local.toInstant(offsets.getFirst());
            if (!instant.isAfter(posted) || instant.isAfter(posted.plus(Duration.ofDays(31)))) return null;
            boolean deadline = "by".equals(time.group(1)) || "before".equals(time.group(1));
            return new ResetPostTime(instant, deadline ? Timing.POST_BY : Timing.POST_AT);
        } catch (DateTimeException invalid) {
            return null;
        }
    }

    private static ZoneId zone(String name) {
        return switch (name) {
            case "pst", "pacific standard time" -> ZoneOffset.ofHours(-8);
            case "pdt", "pacific daylight time" -> ZoneOffset.ofHours(-7);
            case "est" -> ZoneOffset.ofHours(-5);
            case "edt" -> ZoneOffset.ofHours(-4);
            case "pt", "pacific", "pacific time" -> ZoneId.of("America/Los_Angeles");
            case "et", "eastern time" -> ZoneId.of("America/New_York");
            case "utc", "gmt" -> ZoneOffset.UTC;
            default -> throw new DateTimeException("Unknown time zone");
        };
    }

    private static LocalDate date(MatchResult day, LocalDate base) {
        if ("today".equals(day.group())) return base;
        if ("tomorrow".equals(day.group())) return base.plusDays(1);
        if (day.group(1) == null) return LocalDate.parse(day.group());
        Month month = MONTH.parse(day.group(1).substring(0, 3), Month::from);
        int year = day.group(3) == null ? base.getYear() : Integer.parseInt(day.group(3));
        if (day.group(3) == null && month.compareTo(base.getMonth()) < 0) year++;
        return LocalDate.of(year, month, Integer.parseInt(day.group(2)));
    }
}
