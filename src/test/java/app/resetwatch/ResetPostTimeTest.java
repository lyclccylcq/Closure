package app.resetwatch;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import static app.resetwatch.ResetFeed.Timing.*;
import static org.junit.jupiter.api.Assertions.*;

class ResetPostTimeTest {
    private static final Instant POSTED = Instant.parse("2026-12-27T01:21:52Z"); // Dec 26 in California.

    @Test void bothHolidayPostsUseTheWritersDayAndNotTheUtcDay() {
        assertEquals(new ResetPostTime(Instant.parse("2026-12-28T00:00:00Z"), POST_BY),
                ResetPostTime.parse("Plus reset got a bit stuck, but done now. Tomorrow there is another one "
                        + "to celebrate the holidays. Lands by 4pm PST. https://t.co/example", POSTED));
        assertEquals(new ResetPostTime(Instant.parse("2026-12-27T00:00:00Z"), POST_BY),
                ResetPostTime.parse("Mostly propagated. Second reset landing tomorrow by 4pm PST. Enjoy the holidays.",
                        Instant.parse("2026-12-25T22:49:48Z")));
        assertEquals(new ResetPostTime(Instant.parse("2026-12-25T21:00:00Z"), POST_BY),
                ResetPostTime.parse("Reset lands before 1pm PST today.", Instant.parse("2026-12-25T19:39:35Z")));
        assertEquals(new ResetPostTime(Instant.parse("2026-12-28T00:00:00Z"), POST_BY),
                ResetPostTime.parse("Next reset by tomorrow at 4pm Pacific Standard Time.", POSTED));
    }

    @Test void explicitDatesNoonMidnightAndMinutesSurviveYearRollover() {
        assertEquals(new ResetPostTime(Instant.parse("2027-01-01T08:05:00Z"), POST_AT),
                ResetPostTime.parse("Next reset on Jan 1st at 12:05 a.m. PST.", POSTED));
        assertEquals(new ResetPostTime(Instant.parse("2027-01-01T17:00:00Z"), POST_AT),
                ResetPostTime.parse("Next reset January 1, 2027 at 12 PM ET.", POSTED));
        assertEquals(new ResetPostTime(Instant.parse("2026-12-31T16:30:00Z"), POST_BY),
                ResetPostTime.parse("Reset by 16:30 UTC on 2026-12-31", POSTED));
    }

    @Test void regionalClockUsesTargetOffsetAndRejectsSkippedAndRepeatedHours() {
        var spring = Instant.parse("2026-03-08T01:00:00Z");
        for (String zone : new String[]{"PT", "PDT", "Pacific Time"})
            assertEquals(new ResetPostTime(Instant.parse("2026-03-08T23:30:00Z"), POST_BY),
                    ResetPostTime.parse("Reset tomorrow by 4:30 PM " + zone, spring));
        assertNull(ResetPostTime.parse("Reset tomorrow at 2:30am PT", spring));
        assertNull(ResetPostTime.parse("Reset tomorrow at 1:30am PT", Instant.parse("2026-10-31T20:00:00Z")));
    }

    @Test void noDeadlineFromAmbiguousUnrelatedPastOrMalformedText() {
        for (String text : new String[]{
                "Reset tomorrow", "Reset by 4pm PST", "Reset tomorrow by 4pm", "Reset tomorrow by 4 CST",
                "Reset tomorrow by 4 PT", "Reset tomorrow at 13pm PST", "Reset tomorrow by 4:66 pm PST",
                "Reset tomorrow at 25:00 PST", "Reset tomorrow at 4pm UTC+8", "Reset tomorrow by 4pm PST or 5pm PST",
                "Reset today or tomorrow at 4pm PST", "Reset today at 4pm PST", "Reset on 2027-02-28 at 4pm PST",
                "Reset on Dec 32 at 4pm PST", "Reset tomorrow by 4pm PT, 6pm ET", "No reset tomorrow by 4pm PST.",
                "Reset tomorrow by 4pm PST?", "Maybe another reset tomorrow by 4pm PST.",
                "Reset complete. Talk tomorrow at 4pm PST.", "Stream tomorrow at 4pm PST. Reset later.",
                "Reset by 4pm PST. Tomorrow is a holiday.", "Event tomorrow. Reset by 4pm PST.",
                "https://example.org/reset/tomorrow/4pm/PT", "a".repeat(500) + " Reset tomorrow at 4pm PST."})
            assertNull(ResetPostTime.parse(text, POSTED), text);
    }
}
