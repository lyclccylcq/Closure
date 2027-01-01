package app.ui.chat;

import app.character.CharacterActivityListener;
import app.memory.Conversations;
import app.platform.PlatformSessionsTest;
import com.sun.net.httpserver.HttpServer;
import javafx.embed.swing.JFXPanel;
import javafx.embed.swing.SwingFXUtils;
import javafx.scene.control.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import javax.imageio.ImageIO;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static app.platform.PlatformClientTest.*;
import static app.ui.chat.ChatWindowLifecycleTest.fx;
import static app.ui.chat.ChatWindowLifecycleTest.swing;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "closure.nativePlatformTest", matches = "true")
class PlatformPaneTest {
    @TempDir Path temporary;
    private WorkbenchWindow window;
    private String origin;

    @Test void rememberedLoginsSurviveClosingAndOnlyExplicitLogoutRevokes() throws Exception {
        swing(JFXPanel::new);
        UUID id = UUID.randomUUID();
        var logins = new AtomicInteger();
        var logouts = new AtomicInteger();
        var invalid = new AtomicBoolean();
        var status = new AtomicInteger(200);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        origin = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/api/", exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                String auth = exchange.getRequestHeaders().getFirst("Authorization");
                String expected = path.endsWith("/login") ? null : "Bearer " +
                        (path.endsWith("/today") ? "synthetic-training" : TOKEN);
                if (!java.util.Objects.equals(auth, expected)) invalid.set(true);
                String reply = switch (path) {
                    case "/api/auth/login" -> { logins.incrementAndGet(); yield LOGIN; }
                    case "/api/auth/logout" -> { logouts.incrementAndGet(); yield "{\"signedOut\":true}"; }
                    case "/api/today" -> week(false);
                    case "/api/study" -> study(false);
                    default -> { invalid.set(true); yield "{}"; }
                };
                byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(path.endsWith("/logout") ? 200 : status.get(), bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try {
            for (boolean training : List.of(true, false)) {
                var page = openFixture(training, id);
                await(() -> idleForm(page));
                fx(() -> {
                    assertTrue(((CheckBox) page.lookup("#platform-remember")).isSelected());
                    page.applyCss(); page.layout();
                    ImageIO.write(SwingFXUtils.fromFXImage(page.snapshot(null, null), null), "png",
                            Path.of("target", training ? "remember-evolve.png" : "remember-logos.png").toFile());
                    ((TextField) page.lookup("#platform-server")).setText(origin);
                    if (!training) ((TextField) page.lookup("#platform-username")).setText("learner");
                    ((TextField) page.lookup("#platform-secret")).setText(training ? "synthetic-training" : "test-password");
                    ((Button) page.lookup("#platform-connect")).fire();
                    return null;
                });
                await(() -> page.lookup("#platform-list") != null);
                fx(() -> { page.dispose(); return null; });
            }
            assertEquals(1, logins.get());
            assertEquals(0, logouts.get());
            status.set(503);
            var offline = openFixture(false, id);
            await(() -> ((Label) offline.lookup("#platform-status")).getText().contains("503"));
            fx(() -> { offline.dispose(); return null; });
            status.set(200);
            var study = openFixture(false, id);
            await(() -> study.lookup("#platform-list") != null);
            fx(() -> {
                // This isolated scene has no Stage to trigger the virtualized list's first layout.
                study.applyCss();
                study.layout();
                assertNotNull(study.lookup("#platform-progress"));
                assertEquals(3, ((ListView<?>) study.lookup("#platform-list")).getItems().size());
                return null;
            });
            assertEquals(1, logins.get());
            assertEquals(0, logouts.get());
            fx(() -> { ((Button) study.lookup("#platform-disconnect")).fire(); return null; });
            await(() -> idleForm(study));
            assertEquals(1, logouts.get());
            assertNull(PlatformSessionsTest.nativeFixture(temporary, false, id).restore());
            var training = openFixture(true, id);
            await(() -> training.lookup("#platform-list") != null);
            status.set(401);
            fx(() -> { ((Button) training.lookup("#platform-refresh")).fire(); return null; });
            await(() -> idleForm(training));
            assertNull(PlatformSessionsTest.nativeFixture(temporary, true, id).restore());
            assertFalse(invalid.get());
            fx(() -> { study.dispose(); training.dispose(); return null; });
            System.out.println("CLOSURE_PLATFORM_RESTORE_PASS nativeKeychain=true restart=true singleLogin=true offline=true logout=true expired=true");
        } finally {
            server.stop(0);
            try { PlatformSessionsTest.nativeFixture(temporary, true, id).clear(); }
            finally { PlatformSessionsTest.nativeFixture(temporary, false, id).clear(); }
        }
    }

    private boolean idleForm(PlatformPane page) {
        return page.lookup("#platform-connect") instanceof Button button && !button.isDisabled();
    }

    private PlatformPane openFixture(boolean training, UUID id) throws Exception {
        return fx(() -> {
            var kind = training ? ComponentPane.Tool.EVOLVE : ComponentPane.Tool.LOGOS;
            var page = new PlatformPane(kind, () -> {}, PlatformSessionsTest.nativeFixture(temporary, training, id));
            var scene = new javafx.scene.Scene(page, 700, 520);
            scene.getStylesheets().add(getClass().getResource("/ui/workbench.css").toExternalForm());
            page.getStyleClass().add("workbench");
            page.enter();
            return page;
        });
    }

    @Test void switchManageRefreshExpireAndReturnToDraft() throws Exception {
        var calls = new AtomicInteger();
        var writes = new AtomicInteger();
        var wrongAccount = new AtomicBoolean();
        var offline = new AtomicBoolean();
        var expired = new AtomicBoolean();
        var read = new AtomicBoolean();
        var cancelled = new AtomicBoolean();
        var allowFirstRead = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        origin = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/api/", exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                String path = exchange.getRequestURI().getPath();
                String expected = path.contains("/auth/login") ? null :
                        "Bearer " + (path.contains("/days/") || path.endsWith("/today") ? "test-training" : TOKEN);
                if (!java.util.Objects.equals(expected, exchange.getRequestHeaders().getFirst("Authorization")))
                    wrongAccount.set(true);
                String body = switch (path) {
                    case "/api/today" -> {
                        try { allowFirstRead.await(5, TimeUnit.SECONDS); }
                        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                        yield week(cancelled.get());
                    }
                    case "/api/days/2026-12-16/cancel" -> {
                        writes.incrementAndGet();
                        cancelled.set(exchange.getRequestMethod().equals("POST"));
                        yield "{\"date\":\"2026-12-16\",\"cancelled\":" + cancelled.get() + "}";
                    }
                    case "/api/auth/login" -> LOGIN;
                    case "/api/study" -> study(read.get());
                    case "/api/library/progress" -> {
                        writes.incrementAndGet();
                        String json = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                        read.set(json.contains("true"));
                        yield json;
                    }
                    case "/api/auth/logout" -> "{\"signedOut\":true}";
                    default -> "{}";
                };
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                int code = expired.get() && path.equals("/api/study") ? 401 : 200;
                exchange.sendResponseHeaders(offline.get() ? 503 : code, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        var registry = new Conversations(temporary.resolve("data"), () -> null);
        try {
            window = swing(() -> {
                var frame = new WorkbenchWindow(registry, null, false, CharacterActivityListener.NONE);
                frame.setSize(900, 560);
                frame.setVisible(true);
                return frame;
            });
            window.whenReady().get(12, TimeUnit.SECONDS);
            await(() -> view().lookup("#workbench-editor") != null);
            TextArea editor = fx(() -> {
                var input = (TextArea) view().lookup("#workbench-editor");
                input.setText("保留这条草稿");
                ((ToggleButton) view().lookup("#workbench-toggle-summary")).fire();
                assertNotNull(view().lookup("#workbench-memory"));
                checkComponents();
                return input;
            });
            fx(() -> {
                button("workbench-evolve").fire();
                snapshot("platform-login");
                assertEquals(0, calls.get());
                connect("test-training");
                assertTrue(field("secret").getText().isEmpty());
                button("workbench-logos").fire();
                return null;
            });
            allowFirstRead.countDown();
            fx(() -> {
                assertNotNull(view().lookup("#logos-pane"));
                snapshot("platform-sign-in");
                field("username").setText("learner");
                connect("synthetic");
                return null;
            });
            await(() -> view().lookup("#platform-progress") != null);
            fx(() -> {
                assertNotNull(view().lookup("#logos-pane"));
                snapshot("platform-study");
                button("platform-progress").fire();
                button("platform-dismiss").fire();
                assertEquals(0, writes.get());
                button("platform-progress").fire();
                button("platform-confirm").fire();
                return null;
            });
            await(() -> read.get() && view().lookup("#platform-list") != null);
            fx(() -> {
                assertEquals(1, writes.get());
                button("platform-scope").fire();
                field("search").setText("协程");
                assertEquals(1, ((ListView<?>) view().lookup("#platform-list")).getItems().size());
                expired.set(true);
                button("platform-refresh").fire();
                return null;
            });
            await(() -> view().lookup("#platform-secret") != null);
            fx(() -> {
                assertNull(view().lookup("#platform-progress"));
                assertTrue(field("secret").getText().isEmpty());
                button("workbench-evolve").fire();
                return null;
            });
            String today = "platform-change-2026-12-16";
            await(() -> view().lookup("#" + today) != null);
            fx(() -> {
                snapshot("platform-training");
                assertNull(view().lookup("#platform-change-2026-12-15"));
                button(today).fire();
                assertFalse(cancelled.get());
                button("platform-confirm").fire();
                return null;
            });
            await(() -> cancelled.get() && view().lookup("#" + today) != null);
            fx(() -> {
                assertEquals("恢复训练", button(today).getText());
                button(today).fire();
                button("platform-confirm").fire();
                return null;
            });
            await(() -> writes.get() == 3 && view().lookup("#" + today) != null);
            fx(() -> {
                assertFalse(wrongAccount.get());
                assertFalse(cancelled.get());
                offline.set(true);
                button("platform-refresh").fire();
                return null;
            });
            await(() -> ((Label) view().lookup("#platform-status")).getText().contains("503"));
            fx(() -> {
                assertNull(view().lookup("#platform-list"));
                assertNull(view().lookup("#platform-confirm"));
                offline.set(false);
                button("platform-refresh").fire();
                return null;
            });
            await(() -> view().lookup("#" + today) != null);
            fx(() -> {
                button("platform-disconnect").fire();
                assertTrue(field("secret").getText().isEmpty());
                button("platform-back").fire();
                assertSame(editor, view().lookup("#workbench-editor"));
                assertEquals("保留这条草稿", editor.getText());
                assertNotNull(view().lookup("#workbench-summary-pane"));
                return null;
            });
        } finally {
            allowFirstRead.countDown();
            if (window != null) swing(() -> { window.dispose(); return null; });
            registry.close();
            server.stop(0);
        }
    }

    private void connect(String password) {
        field("server").setText(origin);
        field("secret").setText(password);
        button("platform-connect").fire();
    }

    private void checkComponents() throws Exception {
        snapshot("components-compact");
        var toggle = (ToggleButton) view().lookup("#workbench-components-toggle");
        var list = view().lookup("#workbench-component-items");
        var sessions = view().lookup("#workbench-sessions");
        double height = sessions.getBoundsInParent().getHeight();
        assertTrue(height >= 42);
        var settings = button("workbench-settings");
        assertTrue(settings.localToScene(settings.getLayoutBounds()).getMaxY() <= view().getHeight());
        assertTrue(toggle.isSelected() && toggle.isFocusTraversable());
        double bottom = 0;
        assertNull(view().lookup("#workbench-resume"));
        for (String key : List.of("logos", "evolve")) {
            var item = button("workbench-" + key);
            assertTrue(item.getWidth() > 150 && item.isFocusTraversable());
            assertNotNull(item.getGraphic());
            assertEquals(item.getText(), ((javafx.scene.text.Text) item.lookup(".text")).getText());
            assertTrue(item.getLayoutY() >= bottom);
            bottom = item.getLayoutY() + item.getHeight();
        }
        button("workbench-logos").fire();
        var page = view().lookup("#logos-pane");
        assertNotNull(page);
        assertTrue(button("workbench-logos").getStyleClass().contains("component-current"));
        toggle.fire();
        snapshot("components-folded");
        assertFalse(list.isVisible() || list.isManaged());
        assertTrue(sessions.getBoundsInParent().getHeight() >= height + bottom - 1);
        assertSame(page, view().getCenter());
        toggle.fire();
        assertTrue(list.isVisible() && list.isManaged());
        button("platform-back").fire();
        assertFalse(button("workbench-logos").getStyleClass().contains("component-current"));
        assertNotNull(view().lookup("#workbench-editor"));
        button("workbench-logos").fire();
        assertSame(page, view().getCenter());
    }

    private void snapshot(String name) throws Exception {
        view().applyCss();
        view().layout();
        ImageIO.write(SwingFXUtils.fromFXImage(view().snapshot(null, null), null),
                "png", Path.of("target", name + ".png").toFile());
    }

    private WorkbenchView view() {
        return (WorkbenchView) ((JFXPanel) window.getContentPane()).getScene().getRoot();
    }

    private TextField field(String name) { return (TextField) view().lookup("#platform-" + name); }
    private Button button(String id) { return (Button) view().lookup("#" + id); }

    private static void await(Callable<Boolean> condition) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        do {
            if (fx(condition)) return;
            TimeUnit.MILLISECONDS.sleep(30);
        } while (System.nanoTime() < end);
        fail("Expected platform state did not appear");
    }
}
