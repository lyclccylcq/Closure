package app.platform;

import app.util.JsonReader;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

public class PlatformClientTest {
    private record Request(String method, String path, String auth, String body) {}
    private record Reply(int code, String body) {}
    private final LinkedBlockingQueue<Request> received = new LinkedBlockingQueue<>();
    private final LinkedBlockingQueue<Reply> replies = new LinkedBlockingQueue<>();
    private HttpServer server;
    private String address;

    public static final String TOKEN = "x".repeat(43);
    public static final String LOGIN = """
            {"username":"learner","token":"%s","expiresAt":%d}
            """.formatted(TOKEN, System.currentTimeMillis() + 3600000);

    public static String week(boolean cancelled) {
        String days = IntStream.range(0, 7).mapToObj(index -> """
                {"date":"2026-12-%d","name":"%s","focus":"%s","type":"%s","sessions":%s,"cancelled":%s}
                """.formatted(14 + index,
                List.of("背部训练", "慢跑", "下肢力量", "核心稳定", "单车骑行", "上肢力量", "休息日").get(index),
                index == 2 ? "深蹲与髋部稳定" : "",
                index == 6 ? "rest" : index == 1 || index == 4 ? "cardio" : "strength",
                index == 0 ? "[{\"status\":\"done\"}]" : index == 1 ? "[{\"status\":\"active\"}]" : "[]",
                index == 2 && cancelled)).collect(Collectors.joining(","));
        return "{\"date\":\"2026-12-16\",\"has_program\":true,\"week\":[" + days + "]}";
    }

    public static String study(boolean read) {
        return """
                {"today":"2026-12-16","lessons":[
                  {"id":"a","title":"集合与泛型","completedOn":"2026-12-15"},
                  {"id":"b","title":"线程和协程","completedOn":%s},
                  {"id":"c","title":"并发容器","completedOn":null},
                  {"id":"d","title":"内存模型","completedOn":null}],
                "plan":{"start":"2026-12-15","days":3,"ids":["b","a","c","unavailable"]}}
                """.formatted(read ? "\"2026-12-16\"" : "null");
    }

    @BeforeEach void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        address = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/", exchange -> {
            try (exchange) {
                received.add(new Request(exchange.getRequestMethod(), exchange.getRequestURI().toString(),
                        exchange.getRequestHeaders().getFirst("Authorization"),
                        new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
                Reply reply = replies.remove();
                if (reply.code == 307) exchange.getResponseHeaders().set("Location", address + "/other");
                exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
                byte[] bytes = reply.body.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(reply.code, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
    }

    @AfterEach void stop() { server.stop(0); }

    private void ok(String body) { replies.add(new Reply(200, body)); }

    @Test void dateScopedChangesAndTrainingStates() {
        Evolve evolve = new Evolve(address + "/", "synthetic");
        ok(week(false));
        var days = evolve.week().days();
        assertEquals(new Request("GET", "/api/today", "Bearer synthetic", ""), received.remove());
        assertTrue(days.get(0).done());
        assertTrue(days.get(1).active());
        assertTrue(days.get(2).today());
        assertTrue(days.get(3).editable());
        for (int i : List.of(0, 1, 6)) assertThrows(IllegalArgumentException.class, () -> evolve.change(days.get(i)));
        ok("{\"date\":\"2026-12-16\",\"cancelled\":true}");
        evolve.change(days.get(2));
        assertEquals(new Request("POST", "/api/days/2026-12-16/cancel", "Bearer synthetic", ""), received.remove());
        ok(week(true));
        var cancelled = evolve.week().days().get(2);
        assertTrue(cancelled.cancelled());
        assertEquals("GET", received.remove().method);
        ok("{\"date\":\"2026-12-16\",\"cancelled\":false}");
        evolve.change(cancelled);
        assertEquals(new Request("DELETE", "/api/days/2026-12-16/cancel", "Bearer synthetic", ""), received.remove());
        ok("{\"date\":\"2026-12-17\",\"cancelled\":true}");
        assertThrows(IllegalArgumentException.class, () -> evolve.change(days.get(2)));
    }

    @Test void emptyAndMalformedWeeksAreDistinct() {
        var evolve = new Evolve(address, "test");
        ok("{\"date\":\"2026-12-16\",\"has_program\":false,\"week\":[]}");
        assertTrue(evolve.week().days().isEmpty());
        ok(week(false).replace("2026-12-17", "2026-12-16"));
        assertThrows(IllegalArgumentException.class, evolve::week);
        ok(week(false).replace("2026-12-17", "../../other"));
        assertThrows(IllegalArgumentException.class, evolve::week);
    }

    @Test void separateAccountStudyPaceAndProgressWrites() {
        ok(LOGIN);
        String password = " a\\b\n\" 密码 ";
        var logos = Logos.login(address, "learner", password);
        var login = received.remove();
        assertEquals("POST", login.method);
        assertEquals("/api/auth/login", login.path);
        assertNull(login.auth);
        assertEquals(password, JsonReader.read(login.body).get("password"));
        ok(study(false));
        var plan = logos.study();
        assertEquals(new Request("GET", "/api/study", "Bearer " + TOKEN, ""), received.remove());
        assertEquals(List.of("b", "a", "c"), plan.plan().stream().map(Logos.Lesson::id).toList());
        assertEquals(1, plan.missing());
        assertEquals(1, plan.goal());
        assertEquals(0, plan.todayDone());
        assertEquals(LocalDate.of(2026, 12, 17), plan.end());
        for (boolean read : List.of(true, false)) {
            String change = "{\"id\":\"b\",\"completed\":" + read + "}";
            ok(change);
            logos.change(plan.plan().getFirst());
            assertEquals(new Request("POST", "/api/library/progress", "Bearer " + TOKEN, change), received.remove());
            ok(study(read));
            plan = logos.study();
            assertEquals(read ? 1 : 0, plan.todayDone());
            received.remove();
        }
        ok("{\"today\":\"2026-12-16\",\"lessons\":[{\"id\":\"a\",\"title\":\"第一章\",\"completedOn\":null}],\"plan\":null}");
        assertEquals(1, logos.study().library().size());
        received.remove();
        ok("{\"signedOut\":true}");
        logos.logout();
        assertEquals(new Request("POST", "/api/auth/logout", "Bearer " + TOKEN, "{}"), received.remove());
    }

    @Test void inputsErrorsAndRedirectsNeverExposeCredentialsOrUntrustedBodies() {
        for (String invalid : List.of("http://example.org", "https://bad@example.org", "https://example.org/?query",
                "https://example.org/path", "file:///tmp", "http://127.0.0.1.example.org")) {
            assertThrows(PlatformClient.Problem.class, () -> new Evolve(invalid, "secret"));
        }
        assertThrows(PlatformClient.Problem.class, () -> new Evolve(address, "first\nsecond"));
        assertTrue(received.isEmpty());
        var evolve = new Evolve(address, "synthetic");
        for (int code : List.of(401, 403, 429, 500, 307)) {
            replies.add(new Reply(code, "synthetic diagnostic"));
            var error = assertThrows(PlatformClient.Problem.class, evolve::week);
            assertFalse(error.getMessage().contains("synthetic"));
            assertEquals(code == 401 || code == 403, error.needsLogin());
            assertEquals("/api/today", received.remove().path);
            assertTrue(received.isEmpty());
        }
        ok("x".repeat(1_048_577));
        assertThrows(PlatformClient.Problem.class, evolve::week);
        ok("{\"token\":\"bad\"}");
        assertThrows(IllegalArgumentException.class, () -> Logos.login(address, "learner", "test"));
    }
}
