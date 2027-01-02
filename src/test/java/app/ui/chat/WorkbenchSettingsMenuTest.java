package app.ui.chat;

import app.character.CharacterActivityListener;
import app.memory.Conversations;
import app.service.ChatSpeechTiming;
import app.service.SpeechDiagnostics;
import app.ui.UiFonts;
import javafx.application.Platform;
import javafx.embed.swing.JFXPanel;
import javafx.embed.swing.SwingFXUtils;
import javafx.scene.Parent;
import javafx.scene.SnapshotParameters;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.ToggleButton;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.PickResult;
import javafx.scene.paint.Color;
import javafx.stage.Window;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "closure.nativeSettingsMenuTest", matches = "true")
class WorkbenchSettingsMenuTest {
    @TempDir Path temp;

    @Test
    void nativeSettingsPopupPreservesActionsKeyboardDismissalAndOwnerLifetime() throws Exception {
        try (var registry = new Conversations(temp.resolve("data"), () -> null)) {
            AtomicInteger accounts = new AtomicInteger();
            AtomicInteger reminders = new AtomicInteger();
            WorkbenchWindow workbench = edt(() -> {
                var window = new WorkbenchWindow(registry, null, false, CharacterActivityListener.NONE);
                window.setSettingsAction(accounts::incrementAndGet);
                window.setResetWatchAction(reminders::incrementAndGet);
                window.setVisible(true);
                return window;
            });
            try {
                workbench.whenReady().get(12, TimeUnit.SECONDS);
                await(() -> ((ListView<?>) root(workbench).lookup("#workbench-sessions")).getItems().size() == 1);
                fx(() -> {
                    assertTrue(root(workbench).lookup("#workbench-more").isMouseTransparent());
                    Button shortcut = (Button) root(workbench).lookup("#workbench-reset-watch");
                    assertEquals("GitHub 与重置", shortcut.getText());
                    assertTrue(settings(workbench).getTooltip().getText().contains("GitHub 与重置"));
                    shortcut.fire();
                    return null;
                });
                await(() -> reminders.get() == 1);
                focusSettings(workbench);
                ContextMenu menu = fx(() -> {
                    settings(workbench).fire();
                    return popup();
                });
                assertNotNull(menu);
                await(menu::isShowing);
                fx(() -> {
                    assertEquals(4, menu.getItems().size());
                    assertEquals("版本与语音诊断", menu.getItems().get(3).getText());
                    assertEquals("workbench-diagnostics-menu", menu.getItems().get(3).getId());
                    assertEquals("GitHub 与重置", menu.getItems().get(2).getText());
                    assertEquals("workbench-reset-watch-menu", menu.getItems().get(2).getId());
                    assertEquals("API 账户管理", menu.getItems().get(0).getText());
                    assertEquals("会话与记忆", menu.getItems().get(1).getText());
                    assertEquals("workbench-memory-menu", menu.getItems().get(1).getId());
                    Parent surface = menu.getScene().getRoot();
                    surface.applyCss(); surface.layout();
                    capture(surface, "settings-popup");
                    var panel = menu.getSkin().getNode();
                    var bounds = panel.localToScreen(panel.getLayoutBounds());
                    System.out.println("SETTINGS_POPUP_BOUNDS panel=" + bounds + " windowWidth=" + menu.getWidth());
                    assertTrue(bounds.getWidth() >= 240 && bounds.getWidth() < 280);
                    assertTrue(bounds.getHeight() >= 150 && bounds.getHeight() < 191);
                    var anchor = settings(workbench).localToScreen(settings(workbench).getBoundsInLocal());
                    System.out.println("SETTINGS_POPUP_ANCHOR " + anchor);
                    assertTrue(bounds.getMaxY() <= anchor.getMinY() - 4);
                    assertEquals(anchor.getMinX(), bounds.getMinX(), 2);
                    for (var item : menu.getItems()) {
                        assertNotNull(item.getGraphic());
                        Parent row = (Parent) item.getStyleableNode();
                        Label label = (Label) row.lookup(".label");
                        assertEquals(UiFonts.DEFAULT_FAMILY, label.getFont().getFamily());
                        assertTrue(row.getBoundsInParent().getHeight() >= 34);
                        var iconBounds = item.getGraphic().localToScene(item.getGraphic().getBoundsInLocal());
                        var textBounds = label.localToScene(label.getBoundsInLocal());
                        assertTrue(textBounds.getMinX() >= iconBounds.getMaxX() + 8, "Icon and label need a clear gap");
                    }
                    capture(surface, "settings-popup");
                    menu.getItems().get(0).getStyleableNode().requestFocus();
                    capture(surface, "settings-popup-focused");
                    capture(root(workbench), "settings-owner");
                    settings(workbench).fire();
                    assertFalse(menu.isShowing(), "Repeated activation toggles the same popup closed");
                    settings(workbench).fire();
                    assertSame(menu, popup());
                    menu.getItems().get(0).fire();
                    assertFalse(menu.isShowing());
                    return null;
                });
                await(() -> accounts.get() == 1);
                fx(() -> { settings(workbench).fire(); menu.getItems().get(0).getStyleableNode().requestFocus(); key(menu, KeyCode.DOWN); key(menu, KeyCode.ENTER); return null; });
                await(() -> memory() != null);
                assertFalse(fx(menu::isShowing));
                fx(() -> { memory().close(); settings(workbench).fire(); key(popup(), KeyCode.ESCAPE); return null; });
                await(() -> !menu.isShowing());

                fx(() -> { settings(workbench).fire(); return null; });
                await(menu::isShowing);
                fx(() -> {
                    var outside = root(workbench).lookup("#workbench-toggle-navigation");
                    var bounds = outside.localToScreen(outside.getBoundsInLocal());
                    // Use the real owner-window event chain without OS mouse permissions.
                    outside.fireEvent(new MouseEvent(MouseEvent.MOUSE_PRESSED, 1, 1,
                            bounds.getCenterX(), bounds.getCenterY(), MouseButton.PRIMARY, 1,
                            false, false, false, false, true, false, false, false, false, true,
                            new PickResult(outside, 1, 1)));
                    return null;
                });
                await(() -> !menu.isShowing());

                fx(() -> {
                    ToggleButton sidebar = (ToggleButton) root(workbench).lookup("#workbench-toggle-navigation");
                    assertTrue(sidebar.isSelected(), "Outside dismissal consumes the owner click");
                    settings(workbench).fire();
                    assertTrue(menu.isShowing());
                    sidebar.fire();
                    assertFalse(menu.isShowing(), "Removing the anchor sidebar dismisses its popup");
                    sidebar.fire();
                    settings(workbench).fire();
                    return null;
                });
                edt(() -> { workbench.setVisible(false); return null; });
                await(() -> !menu.isShowing());
                edt(() -> { workbench.setVisible(true); return null; });
                focusSettings(workbench);
                fx(() -> { settings(workbench).fire(); return null; });
                await(menu::isShowing);
                checkDiagnostics(workbench, menu);
                edt(() -> { workbench.setVisible(true); return null; });
                focusSettings(workbench);
                fx(() -> { settings(workbench).fire(); return null; });
                await(menu::isShowing);
                edt(() -> { workbench.dispose(); return null; });
                await(() -> !menu.isShowing());
                assertEquals(1, accounts.get());
                System.out.println("CLOSURE_SETTINGS_MENU_PASS styled=true scFont=true anchored=true actions=true keyboard=true outsideDismissal=true reusable=true ownerLifecycle=true isolatedStorage=true");
            } finally {
                edt(() -> { workbench.dispose(); return null; });
                fx(() -> { if (memory() != null) memory().close(); return null; });
            }
        }
    }

    // A synthetic button fire does not move keyboard focus from Swing into JFXPanel like a click would.
    private static void focusSettings(WorkbenchWindow workbench) throws Exception {
        await(() -> root(workbench).isVisible());
        edt(() -> {
            workbench.toFront();
            workbench.getContentPane().requestFocusInWindow();
            return null;
        });
        fx(() -> { settings(workbench).requestFocus(); return null; });
        await(() -> settings(workbench).getScene().getWindow().isFocused() && settings(workbench).isFocused());
    }

    // Share one native owner. Opening a second Swing window can steal focus from a JavaFX popup.
    private void checkDiagnostics(WorkbenchWindow workbench, ContextMenu menu) throws Exception {
        var history = SpeechDiagnostics.local();
        assertFalse(history.enabled());
        try {
            fx(() -> { menu.getItems().get(3).fire(); return null; });
            assertFalse(fx(menu::isShowing));
            await(() -> diagnostics() != null);
            var window = fx(WorkbenchSettingsMenuTest::diagnostics);
            var page = fx(() -> window.getScene().getRoot());
            fx(() -> {
                assertFalse(((Label)page.lookup("#diagnostics-build")).getText().isBlank());
                assertTrue(page.lookup("#diagnostics-clear").isDisabled());
                var toggle = (CheckBox) page.lookup("#diagnostics-enabled");
                assertFalse(toggle.isSelected());
                toggle.fire();
                assertTrue(history.enabled());
                return null;
            });
            var timing = ChatSpeechTiming.forChat(true);
            timing.firstText();
            timing.replyReady();
            ChatSpeechTiming.forChat(true).abandon(true);
            await(() -> ((ListView<?>)page.lookup("#diagnostics-samples")).getItems().size() == 2);
            fx(() -> {
                capture(page, "diagnostics");
                assertFalse(page.lookup("#diagnostics-clear").isDisabled());
                ((Button)page.lookup("#diagnostics-clear")).fire();
                assertTrue(history.samples().isEmpty());
                assertTrue(history.enabled());
                ((CheckBox)page.lookup("#diagnostics-enabled")).fire();
                assertFalse(history.enabled());
                return null;
            });
            edt(() -> { workbench.setVisible(false); return null; });
            await(() -> !window.isShowing());
        } finally {
            fx(() -> { if (diagnostics() != null) diagnostics().close(); return null; });
            history.enable(false);
        }
    }

    @Test void summaryFiltersMissingSignalsAndCountsEarlyPlaybackAsZeroWait() {
        var state = SpeechDiagnostics.State.DONE;
        var missing = new SpeechDiagnostics.Sample(1, state, 0, 20, 30, 40, 50, -1, -1, false);
        var early = new SpeechDiagnostics.Sample(2, state, 65, 20, 30, 40, 50, 55, -1, true);
        var slow = new SpeechDiagnostics.Sample(3, state, 20, 40, 50, 60, 3500, 3620, -1, true);
        assertEquals("首字到起播    2 轮      中位 1800 ms      最长 3600 ms",
                DiagnosticsWindow.summarize(java.util.List.of(missing, early, slow)));
        assertTrue(DiagnosticsWindow.explain(slow).contains("语音请求到收到音频」，共 3440 ms"));
        assertTrue(DiagnosticsWindow.explain(early).contains("没有观测到"));
        var chat = new SpeechDiagnostics.Sample(4, state, 10, 3000, 3010, -1, 3020, 3030, -1, false);
        assertTrue(DiagnosticsWindow.explain(chat).contains("等待完整答复」，共 2990 ms"));
        var lateText = new SpeechDiagnostics.Sample(5, state, 1100, 50, 55, 60, 1110, 1400, -1, true);
        assertTrue(DiagnosticsWindow.explain(lateText).contains("收到音频到起播」，共 290 ms"));
    }

    private static DiagnosticsWindow diagnostics() {
        return Window.getWindows().stream().filter(w -> w instanceof DiagnosticsWindow && w.isShowing())
                .map(w -> (DiagnosticsWindow)w).findFirst().orElse(null);
    }

    private static Parent root(WorkbenchWindow window) {
        return ((JFXPanel) window.getContentPane()).getScene().getRoot();
    }

    private static Button settings(WorkbenchWindow window) {
        return (Button) root(window).lookup("#workbench-settings");
    }

    private static ContextMenu popup() {
        return Window.getWindows().stream().filter(w -> w instanceof ContextMenu && w.isShowing())
                .map(w -> (ContextMenu) w).findFirst().orElse(null);
    }

    private static MemoryWindow memory() {
        return Window.getWindows().stream().filter(w -> w instanceof MemoryWindow && w.isShowing())
                .map(w -> (MemoryWindow) w).findFirst().orElse(null);
    }

    private static void key(ContextMenu menu, KeyCode code) {
        var target = menu.getScene().getFocusOwner();
        if (target == null) target = menu.getSkin().getNode();
        target.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", code, false, false, false, false));
    }

    private static void capture(Parent root, String name) throws Exception {
        root.applyCss(); root.layout();
        var parameters = new SnapshotParameters(); parameters.setFill(Color.TRANSPARENT);
        Path folder = Path.of("target/settings-menu"); Files.createDirectories(folder);
        ImageIO.write(SwingFXUtils.fromFXImage(root.snapshot(parameters, null), null), "png", folder.resolve(name + ".png").toFile());
    }

    private static <T> T fx(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action); Platform.runLater(task); return task.get(12, TimeUnit.SECONDS);
    }

    private static <T> T edt(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action); SwingUtilities.invokeAndWait(task); return task.get();
    }

    private static void await(Callable<Boolean> check) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
        while (System.nanoTime() < until) { if (fx(check)) return; Thread.sleep(30); }
        assertTrue(fx(check));
    }
}
