package app.ui.chat;

import app.character.CharacterActivityListener;
import app.memory.Conversations;
import app.platform.ResumeAssistant.Action;
import app.platform.ResumeAssistant.Result;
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
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static app.platform.PlatformClientTest.*;
import static app.ui.chat.ChatWindowLifecycleTest.fx;
import static app.ui.chat.ChatWindowLifecycleTest.swing;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "closure.nativePlatformTest", matches = "true")
class PlatformPaneTest {
    @TempDir Path temporary;
    private WorkbenchWindow window;
    private String origin;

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
            await(() -> !((Label) view().lookup("#resume-status")).getText().equals("检测中"));
            fx(() -> {
                snapshot("components-resume");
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
        for (String key : List.of("logos", "evolve", "resume")) {
            var item = button("workbench-" + key);
            assertTrue(item.getWidth() > 150 && item.isFocusTraversable());
            assertNotNull(item.getGraphic());
            assertEquals(item.getText(), ((javafx.scene.text.Text) item.lookup(".text")).getText());
            assertTrue(item.getLayoutY() >= bottom);
            bottom = item.getLayoutY() + item.getHeight();
        }
        button("workbench-resume").fire();
        var page = view().lookup("#resume-pane");
        assertNotNull(page);
        assertTrue(button("workbench-resume").getStyleClass().contains("component-current"));
        toggle.fire();
        snapshot("components-folded");
        assertFalse(list.isVisible() || list.isManaged());
        assertTrue(sessions.getBoundsInParent().getHeight() > height + 60);
        assertSame(page, view().getCenter());
        toggle.fire();
        assertTrue(list.isVisible() && list.isManaged());
        button("platform-back").fire();
        assertFalse(button("workbench-resume").getStyleClass().contains("component-current"));
        assertNotNull(view().lookup("#workbench-editor"));
        button("workbench-resume").fire();
        assertSame(page, view().getCenter());
    }

    @Test void assistantOnlyActsOnClickAndIgnoresOldResults() throws Exception {
        swing(JFXPanel::new);
        var calls = new CopyOnWriteArrayList<Action>();
        var first = new AtomicReference<Thread>();
        var release = new CountDownLatch(1);
        var response = new AtomicReference<>(Result.MISSING);
        var pane = fx(() -> {
            var page = new ResumeAssistantPane(() -> {}, action -> {
                calls.add(action);
                if (first.compareAndSet(null, Thread.currentThread())) {
                    try { release.await(5, TimeUnit.SECONDS); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    return Result.READY;
                }
                return response.get();
            });
            page.enter();
            return page;
        });
        await(() -> first.get() != null);
        fx(() -> { pane.leave(); pane.enter(); return null; });
        var status = fx(() -> (Label) pane.lookup("#resume-status"));
        await(() -> status.getText().equals("未找到"));
        release.countDown();
        first.get().join(3000);
        assertFalse(first.get().isAlive());
        var open = fx(() -> (Button) pane.lookup("#platform-resume-open"));
        var retry = fx(() -> (Button) pane.lookup("#platform-resume-retry"));
        fx(() -> {
            assertEquals("未找到", status.getText());
            assertTrue(retry.isVisible());
            assertFalse(open.isManaged());
            response.set(Result.READY);
            retry.fire();
            return null;
        });
        await(() -> open.isVisible() && !open.isDisabled());
        fx(() -> {
            assertEquals(List.of(Action.INSPECT, Action.INSPECT, Action.INSPECT), calls);
            response.set(Result.REVEALED);
            ((Button) pane.lookup("#platform-resume-reveal")).fire();
            assertTrue(open.isDisabled());
            return null;
        });
        await(() -> !open.isDisabled());
        fx(() -> {
            assertEquals(Action.REVEAL, calls.getLast());
            response.set(Result.FAILED);
            open.fire();
            open.fire();
            return null;
        });
        await(() -> retry.isVisible() && !retry.isDisabled());
        fx(() -> {
            assertEquals(5, calls.size());
            assertEquals(Action.OPEN, calls.getLast());
            response.set(Result.UNSUPPORTED);
            retry.fire();
            return null;
        });
        await(() -> status.getText().equals("仅限 macOS") && !open.isVisible() && !retry.isVisible());
        fx(() -> { pane.dispose(); return null; });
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
