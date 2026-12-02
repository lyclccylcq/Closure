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
}
