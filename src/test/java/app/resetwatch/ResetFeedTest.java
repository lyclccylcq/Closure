package app.resetwatch;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.net.*;
import java.net.http.HttpClient;
import java.time.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;
import static app.resetwatch.ResetFeed.*;

class ResetFeedTest {
    static final Instant NOW = Instant.parse("2026-12-02T00:00:00Z");
    static String row(String id, String group, String extra) {
        return "{\"id\":\"" + id + "\",\"group\":\"" + group + "\",\"summary\":\"合成额度消息\",\"announced_at\":\"" + NOW + "\",\"url\":\"https://x.com/thsottiaux/status/" + id + "\"," + extra + "}";
    }
    static String feed(String... rows) { return "{\"fetched_at\":\"" + NOW + "\",\"stale\":false,\"events\":[" + String.join(",", rows) + "]}"; }

    @Test void httpClientIsCreatedOnlyOnTheFirstWorkerRequest() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] data = feed().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, data.length); exchange.getResponseBody().write(data); exchange.close();
        }); server.start();
        var calls = new AtomicInteger(); var onEdt = new AtomicBoolean();
        try (var client = new ResetFeed(() -> {
            calls.incrementAndGet(); onEdt.set(javax.swing.SwingUtilities.isEventDispatchThread());
            return HttpClient.newHttpClient();
        }, URI.create("http://127.0.0.1:" + server.getAddress().getPort()), null, Clock.fixed(NOW, ZoneOffset.UTC))) {
            assertEquals(0, calls.get());
            java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                try { return client.fetch(); } catch (IOException error) { throw new RuntimeException(error); }
            }).get(3, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(1, calls.get()); assertFalse(onEdt.get());
            client.fetch(); assertEquals(1, calls.get());
        } finally { server.stop(0); }
    }

    @Test void distinguishesResetFromPreviewAndBankedWithoutPromotingUnknownHints() {
        var data = ResetFeed.parse(feed(row("10001", "reset", "\"announcement_state\":\"announced\""),
                row("10002", "reset", "\"announcement_state\":\"announced\",\"preview\":true"),
                row("10003", "credits", "\"banked_state\":\"announced\""),
                row("10004", "credits", "\"banked_state\":\"available\""),
                row("10005", "reset", "\"announcement_state\":\"none\""),
                row("10006", "credits", "\"banked_state\":\"unknown\"")), NOW);
        assertEquals(java.util.List.of(Kind.RESET, Kind.PREVIEW, Kind.BANKED_ANNOUNCED, Kind.BANKED_AVAILABLE), data.notices().stream().map(Notice::kind).toList());
        assertTrue(data.notices().get(0).kind().speech.contains("自己的额度"));
    }
    @Test void rejectsStaleIngestionButAllowsAnOldPostInAFreshFeed() {
        String body = feed(row("10001", "reset", "\"announcement_state\":\"announced\""));
        assertThrows(IllegalArgumentException.class, () -> ResetFeed.parse(body.replace("\"stale\":false", "\"stale\":true"), NOW));
        assertThrows(IllegalArgumentException.class, () -> ResetFeed.parse(body, NOW.plusSeconds(901)));
        assertThrows(IllegalArgumentException.class, () -> ResetFeed.parse(body, NOW.minusSeconds(301)));
        assertEquals(1, ResetFeed.parse(body.replace("\"announced_at\":\"" + NOW, "\"announced_at\":\"2026-10-02T00:00:00Z"), NOW).notices().size());
    }
    @Test void rejectsOtherAuthorsUnsafeLinksFutureEventsAndBrokenJson() {
        String body = feed(row("10001", "reset", "\"announcement_state\":\"announced\""));
        for (String host : new String[]{"https://x.com/another/status/10001", "https://x.com.evil/thsottiaux/status/10001", "https://x.com/thsottiaux/status/10001?redirect=evil", "http://x.com/thsottiaux/status/10001"})
            assertTrue(ResetFeed.parse(body.replace("https://x.com/thsottiaux/status/10001", host), NOW).notices().isEmpty());
        assertTrue(ResetFeed.parse(body.replace("\"announced_at\":\"" + NOW, "\"announced_at\":\"2026-12-03T00:00:00Z"), NOW).notices().isEmpty());
        for (String invalid : new String[]{body + " trailing", "{\"events\":[],\"events\":[]}", "{\"events\":[}", " ".repeat(1048577)})
            assertThrows(IllegalArgumentException.class, () -> ResetFeed.parse(invalid, NOW));
    }
    @Test void usesOnlyIdentifiedGetRequestsAndHonoursRateLimitMetadata() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger code = new AtomicInteger(200); AtomicReference<String> method = new AtomicReference<>(), agent = new AtomicReference<>(), auth = new AtomicReference<>();
        server.createContext("/feed", exchange -> {
            method.set(exchange.getRequestMethod()); agent.set(exchange.getRequestHeaders().getFirst("User-Agent")); auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] data = feed(row("10001", "reset", "\"announcement_state\":\"announced\"")).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json"); exchange.getResponseHeaders().set("Retry-After", "3600");
            exchange.sendResponseHeaders(code.get(), data.length); exchange.getResponseBody().write(data); exchange.close();
        }); server.start();
        try (var client = new ResetFeed(HttpClient.newHttpClient(), URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/feed"), Clock.fixed(NOW, ZoneOffset.UTC))) {
            assertEquals(1, client.fetch().notices().size()); assertEquals("GET", method.get()); assertTrue(agent.get().contains("github.com/lyclccylcq/Closure")); assertNull(auth.get());
            code.set(429); assertEquals(Duration.ofHours(1), assertThrows(FeedException.class, client::fetch).retryAfter);
        } finally { server.stop(0); }
    }
    @Test void boundsBodyAndDoesNotFollowRedirects() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0); AtomicInteger calls = new AtomicInteger();
        server.createContext("/large", exchange -> {
            byte[] data = new byte[1048577]; exchange.getResponseHeaders().set("Content-Type", "application/json"); exchange.sendResponseHeaders(200, data.length);
            try { exchange.getResponseBody().write(data); } catch (IOException ignored) { } finally { exchange.close(); }
        });
        server.createContext("/redirect", exchange -> { exchange.getResponseHeaders().set("Location", "/target"); exchange.sendResponseHeaders(302, -1); exchange.close(); });
        server.createContext("/target", exchange -> { calls.incrementAndGet(); exchange.sendResponseHeaders(200, -1); exchange.close(); }); server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            try (var client = new ResetFeed(HttpClient.newHttpClient(), URI.create(base + "/large"), Clock.fixed(NOW, ZoneOffset.UTC))) { assertThrows(IOException.class, client::fetch); }
            try (var client = new ResetFeed(HttpClient.newHttpClient(), URI.create(base + "/redirect"), Clock.fixed(NOW, ZoneOffset.UTC))) { assertThrows(IOException.class, client::fetch); }
            assertEquals(0, calls.get());
        } finally { server.stop(0); }
    }

    static String forecast(String state, String window) {
        return """
                {"updated_at":"%s","latest_alert":{"id":"10002","kind":"watch","state":"%s",
                "source_at":"%s","url":"https://x.com/thsottiaux/status/10002","summary":"合成预告",
                "localized_summary":"合成未来预告","corrected":false,"window":%s}}
                """.formatted(NOW, state, NOW.minusSeconds(120), window);
    }
    static String window(Instant begin, Instant end, Instant target) {
        return """
                {"start_at":"%s","end_at":"%s","time_zone":"America/Los_Angeles","target_at":"%s"}
                """.formatted(begin, end, target);
    }
    @Test void missingWindowReadsTheMatchingPostAndSpeaksItsDeadlineInBeijing() throws Exception {
        var now = Instant.parse("2026-12-27T13:45:06Z");
        String posted = "2026-12-27T01:21:52Z";
        String tweets = """
                {"fetched_at":"%s","stale":false,"events":[],"tweets":[
                  {"id":"10001","url":"https://x.com/thsottiaux/status/10001","at":"%s","text":"Reset tomorrow by 1pm PST"},
                  {"id":"10002","url":"https://x.com/thsottiaux/status/10002","at":"%s",
                   "text":"Plus reset got a bit stuck, but done now. Tomorrow there is another one to celebrate the holidays. Lands by 4pm PST.",
                   "localized_text":"Reset tomorrow by 6pm PST"}]}
                """.formatted(now, posted, posted);
        String alert = forecast("active", "null").replace(NOW.toString(), now.toString())
                .replace(NOW.minusSeconds(120).toString(), posted).replace("合成预告", "Reset tomorrow by 3pm PST");
        var body = new AtomicReference<>(tweets);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String data = exchange.getRequestURI().getPath().equals("/feed") ? body.get() : alert;
            byte[] bytes = data.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (var output = exchange.getResponseBody()) { output.write(bytes); }
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        var clock = Clock.fixed(now, ZoneId.of("America/New_York"));
        try (var client = new ResetFeed(HttpClient.newHttpClient(), URI.create(base + "/feed"), URI.create(base + "/forecast"), clock)) {
            Notice preview = client.fetch().notices().getFirst();
            assertEquals(Instant.parse("2026-12-28T00:00:00Z"), preview.resetAt());
            assertEquals(Timing.POST_BY, preview.timing());
            assertEquals("合成未来预告", preview.summary());
            assertEquals("博士，Tibo 预计最晚在北京时间12月28日8点重置额度。", ResetMessages.automatic(preview, clock));
            var completion = ResetWatchTest.notice("10003", Kind.RESET, now);
            var digest = TiboDigest.recent(java.util.List.of(completion, preview), now);
            assertEquals("博士，有2条额度重置消息。Tibo 预计最晚在北京时间12月28日8点重置额度。",
                    ResetMessages.digest(digest, clock, ResetMessages.State.NEW));
            body.set(tweets.replace("\"id\":\"10002\"", "\"id\":\"10003\""));
            assertNull(client.fetch().notices().getFirst().resetAt());
            body.set(tweets.replace(posted, "2026-12-26T01:21:52Z"));
            assertNull(client.fetch().notices().getFirst().resetAt());
        } finally { server.stop(0); }
    }

    @Test void untranslatedForecastCopyOnlyFillsAnAbsentActiveWindowBeforeExpiry() {
        var data = parse(feed(), NOW);
        String original = "Second reset landing tomorrow by 4pm PST.";
        String alert = forecast("active", "null").replace("合成预告", original);
        Instant expires = Instant.parse("2026-12-03T00:00:00Z");
        for (String absent : new String[]{alert, alert.replace(",\"window\":null", ""), alert.replace("null", "{}"),
                alert.replace("null", "\"\""), alert.replace("null", "{\"start_at\":null,\"end_at\":\"\",\"target_at\":null}")}) {
            var preview = withForecast(data, absent, NOW).notices().getFirst();
            assertEquals(expires, preview.resetAt());
            assertTrue(preview.pendingAt(NOW));
        }
        String translatedOnly = forecast("active", "null").replace("合成未来预告", original);
        assertNull(withForecast(data, translatedOnly, NOW).notices().getFirst().resetAt());
        for (String invalid : new String[]{alert.replace("active", "expired"), alert.replace("active", "confirmed"),
                alert.replace("false", "true")}) assertTrue(withForecast(data, invalid, NOW).notices().isEmpty());
        assertTrue(withForecast(new Snapshot(expires, java.util.List.of()), alert.replace(NOW.toString(), expires.toString()),
                expires).notices().isEmpty());
        String valid = window(NOW, NOW.plusSeconds(600), NOW.plusSeconds(300));
        var fromWindow = withForecast(data, alert.replace("null", valid), NOW).notices().getFirst();
        assertEquals(NOW.plusSeconds(300), fromWindow.resetAt());
        assertEquals(Timing.STANDARD, fromWindow.timing());
        String noTarget = valid.replace("\"" + NOW.plusSeconds(300) + "\"", "null");
        assertEquals(NOW.plusSeconds(600), withForecast(data, alert.replace("null", noTarget), NOW).notices().getFirst().resetAt());
        assertThrows(RuntimeException.class, () -> withForecast(data, alert.replace("null", "{\"start_at\":\"" + NOW + "\"}"), NOW));
        assertThrows(RuntimeException.class, () -> withForecast(data, alert.replace("null", valid.replace("America/Los_Angeles", "Bad/Zone")), NOW));
    }
    @Test void canonicalActiveWindowReplacesUntimedFeedPreviewAndSurvivesLaterCompletion() {
        var feed = parse(feed(row("10001", "reset", "\"announcement_state\":\"announced\""),
                row("10002", "reset", "\"preview\":true")), NOW);
        Instant deadline = NOW.plusSeconds(21600);
        var result = withForecast(feed, forecast("active", window(NOW.minusSeconds(120), deadline, deadline)), NOW);
        assertEquals(2, result.notices().size());
        var preview = result.notices().stream().filter(n -> n.kind() == Kind.PREVIEW).findFirst().orElseThrow();
        assertEquals(deadline, preview.resetAt()); assertEquals("合成未来预告", preview.summary()); assertTrue(preview.pendingAt(NOW));
        assertTrue(preview.at().isBefore(result.notices().getLast().at()), "A later completion post must not erase the next active forecast");
        assertFalse(preview.pendingAt(deadline));
    }
    @Test void expiredConfirmedCorrectedMissingAndUntimedWindowsNeverInventPendingTime() {
        var feed = parse(feed(row("10002", "reset", "\"preview\":true")), NOW);
        String valid = window(NOW.minusSeconds(120), NOW.plusSeconds(3600), NOW.plusSeconds(3600));
        for (String body : new String[]{forecast("expired", valid), forecast("confirmed", valid),
                forecast("active", valid).replace("\"corrected\":false", "\"corrected\":true"),
                "{\"updated_at\":\"" + NOW + "\",\"latest_alert\":null}",
                forecast("active", window(NOW.minusSeconds(120), NOW, NOW))})
            assertTrue(withForecast(feed, body, NOW).notices().isEmpty());
        var untimed = withForecast(feed, forecast("active", "null"), NOW).notices().getFirst();
        assertNull(untimed.resetAt()); assertFalse(untimed.pendingAt(NOW));
    }
    @Test void malformedOrStaleWindowsAreRejectedRatherThanGuessingFromSummary() {
        var feed = parse(feed(), NOW);
        String valid = window(NOW.minusSeconds(120), NOW.plusSeconds(3600), NOW.plusSeconds(3600));
        for (String body : new String[]{forecast("active", window(NOW.plusSeconds(7200), NOW.plusSeconds(3600), NOW.plusSeconds(3600))),
                forecast("active", window(NOW, NOW.plusSeconds(3600), NOW.plusSeconds(7200))),
                forecast("active", valid.replace("America/Los_Angeles", "Unknown/Zone")),
                forecast("active", "\"tomorrow\""), forecast("active", valid).replace(NOW.toString(), NOW.minusSeconds(901).toString()),
                forecast("active", valid).replace("https://x.com/thsottiaux/status/10002", "https://x.com/another/status/10002")})
            assertThrows(RuntimeException.class, () -> withForecast(feed, body, NOW));
    }
    @Test void bothPublicGetsAreBoundedAndUnavailableForecastKeepsOnlyOrdinaryAnnouncements() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var calls = new java.util.concurrent.CopyOnWriteArrayList<String>();
        AtomicInteger code = new AtomicInteger(200); AtomicReference<String> auth = new AtomicReference<>(), agent = new AtomicReference<>();
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath(); calls.add(exchange.getRequestMethod() + " " + path);
            auth.set(exchange.getRequestHeaders().getFirst("Authorization")); agent.set(exchange.getRequestHeaders().getFirst("User-Agent"));
            String body = path.equals("/feed") ? feed(row("10001", "reset", "\"announcement_state\":\"announced\""), row("10002", "reset", "\"preview\":true"))
                    : forecast("active", window(NOW.minusSeconds(120), NOW.plusSeconds(3600), NOW.plusSeconds(3600)));
            byte[] data = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json"); exchange.getResponseHeaders().set("Retry-After", "64800");
            exchange.sendResponseHeaders(path.equals("/feed") ? 200 : code.get(), data.length);
            exchange.getResponseBody().write(data); exchange.close();
        }); server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        try (var client = new ResetFeed(HttpClient.newHttpClient(), URI.create(base + "/feed"), URI.create(base + "/forecast"), Clock.fixed(NOW, ZoneOffset.UTC))) {
            var good = client.fetch(); assertEquals(2, good.notices().size()); assertNotNull(good.notices().getFirst().resetAt());
            assertEquals(java.util.List.of("GET /feed", "GET /forecast"), calls); assertNull(auth.get()); assertTrue(agent.get().contains("Closure/"));
            code.set(429); var limited = client.fetch(); assertEquals(java.util.List.of(Kind.RESET), limited.notices().stream().map(Notice::kind).toList());
            assertEquals(Duration.ofHours(18), limited.retryAfter()); assertFalse(limited.warning().isBlank());
            code.set(503); var unavailable = client.fetch(); assertEquals(1, unavailable.notices().size()); assertFalse(unavailable.warning().isBlank());
        } finally { server.stop(0); }
    }
}
