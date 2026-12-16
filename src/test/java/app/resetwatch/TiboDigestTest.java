package app.resetwatch;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import static app.resetwatch.ResetFeed.*;
import static app.resetwatch.ResetFeedTest.*;
import static app.resetwatch.ResetWatchTest.*;
import static app.resetwatch.ResetWatchPolicyTest.*;
import static org.junit.jupiter.api.Assertions.*;

class TiboDigestTest {
    @TempDir Path temp;

    @Test void ignoresModelTechnologyUsageAndEvenResetClaimsInFreeFormPosts() {
        String base = feed(row("10001", "reset", "\"announcement_state\":\"announced\""),
                row("10002", "credits", "\"banked_state\":\"arriving\""),
                row("10003", "usage", "\"announcement_state\":\"announced\""));
        var posts = new ArrayList<String>();
        for (String text : List.of("We launched GPT-8.", "Codex CLI now supports parallel agents.",
                "We doubled all usage limits today.", "Reset landed!", "We'll reset all usage limits tomorrow.")) {
            String id = "2000" + posts.size();
            posts.add("""
                    {"id":"%s","url":"https://x.com/thsottiaux/status/%s","text":"%s","at":"%s"}
                    """.formatted(id, id, text, NOW));
        }
        var data = parse(base.substring(0, base.length() - 1) + ",\"tweets\":[" + String.join(",", posts) + "]}", NOW);
        assertEquals(List.of(Kind.RESET, Kind.BANKED_ARRIVING), data.notices().stream().map(Notice::kind).toList());
        assertTrue(data.warning().isEmpty());
        assertEquals(parse(base, NOW), data);
    }

    @Test void mixedPriorCacheRetainsResetPreferenceAndReceiptAcrossUpgrade() throws Exception {
        for (boolean enabled : List.of(true, false)) {
            var path = temp.resolve("watch-" + enabled);
            Files.writeString(path, """
                    version=1
                    enabled=%s
                    seeded=true
                    seen.count=2
                    seen.0=10001:RESET
                    seen.1=post:10002
                    digest.count=4
                    digest.0.kind=MODEL
                    digest.1.kind=USAGE
                    digest.2.kind=TECH
                    digest.3.kind=RESET
                    digest.3.id=10001
                    digest.3.summary=announcement
                    digest.3.at=%s
                    digest.3.url=https://x.com/thsottiaux/status/10001
                    """.formatted(enabled, NOW));
            var reset = notice("10001", Kind.RESET, NOW);
            try (var h = new Harness(path, new Time())) {
                h.data.set(List.of(reset)); h.start();
                assertTrue(h.watch.status().loaded());
                assertEquals(enabled, h.watch.enabled());
                assertEquals(enabled ? 1 : 0, h.calls.get());
                assertEquals(List.of(reset.key()), h.watch.status().recent().stream().map(Notice::key).toList());
                assertTrue(h.announcements.isEmpty());
                h.advance(61); h.manual();
                assertTrue(h.announcements.isEmpty());
                assertFalse(Files.readString(path).contains("kind=MODEL"));
                assertEquals(enabled, h.watch.enabled());
            }
        }
    }

    @Test void onlyUnreadLastDayAndPendingDeadlinesAreGroupedOnce() throws Exception {
        var time = new Time();
        var path = temp.resolve("watch");
        var preview = pending("10001", NOW.minus(Duration.ofDays(8)), NOW.plusSeconds(3600));
        var boundary = notice("10002", Kind.RESET, NOW.minusSeconds(86400));
        var old = notice("10003", Kind.RESET, NOW.minusSeconds(86401));
        var banked = notice("10004", Kind.BANKED_AVAILABLE, NOW);
        var data = List.of(boundary, old, banked, preview, boundary);
        try (var h = new Harness(path, time)) {
            var groups = new ArrayList<List<Notice>>();
            h.watch.onDigest(groups::add);
            h.data.set(data); h.start();
            assertEquals(List.of(List.of(preview, banked, boundary)), groups);
            assertEquals(List.of(preview, banked, boundary, old), h.watch.status().recent());
            String text = ResetMessages.digest(groups.getFirst(), time, ResetMessages.State.NEW);
            assertTrue(text.contains("3条额度重置消息")); assertTrue(text.contains("预计最晚"));
            assertFalse(text.contains(preview.summary()));
        }
        time.advance(61);
        try (var h = new Harness(path, time)) {
            h.data.set(data); h.start();
            assertEquals(List.of(preview), h.announcements);
            h.advance(61); h.data.set(List.of(old)); h.manual();
            assertEquals(List.of(old), h.watch.status().recent());
        }
    }

    @Test void displayIsBoundedAndExcludesWithdrawnExpiredOrOldItems() {
        var items = new ArrayList<Notice>();
        items.add(pending("20001", NOW.minusSeconds(100), NOW));
        items.add(notice("20002", Kind.RESET, NOW.minus(Duration.ofDays(8))));
        items.add(notice("20003", Kind.RESET, NOW.plusSeconds(301)));
        assertTrue(TiboDigest.recent(items, NOW).isEmpty());
        for (int i = 0; i < 6; i++) items.add(notice("3000" + i, Kind.RESET, NOW.minusSeconds(i)));
        assertEquals(List.of("30000", "30001", "30002", "30003"),
                TiboDigest.recent(items, NOW).stream().map(Notice::id).toList());
    }
}
