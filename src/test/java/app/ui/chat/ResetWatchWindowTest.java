package app.ui.chat;

import app.billing.*;
import app.character.CharacterActivityListener;
import app.memory.Conversations;
import app.resetwatch.*;
import app.service.*;
import app.ui.PetWindow;
import app.voice.VoiceProfileRegistry;
import app.voice.model.*;
import javafx.application.Platform;
import javafx.embed.swing.*;
import javafx.scene.Parent;
import javafx.scene.control.*;
import javafx.scene.input.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import javax.imageio.ImageIO;
import javax.swing.*;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "closure.nativeResetWatchTest", matches = "true")
class ResetWatchWindowTest {
    @TempDir Path temp;
    static class Time extends Clock {
        final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-02T00:00:00Z"));
        public Instant instant() { return now.get(); }
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return this; }
        void advance() { now.updateAndGet(value -> value.plusSeconds(61)); }
    }
    @Test void nativeDesktopWorkbenchAndSettingsShareSyntheticResetNotices() throws Exception {
        var clock = new Time(); var current = new AtomicReference<>(notice("10001", clock.instant())); var calls = new AtomicInteger();
        var watch = new ResetWatch(temp.resolve("watch.properties"), () -> { calls.incrementAndGet(); return new ResetFeed.Snapshot(clock.instant(), List.of(current.get())); }, clock);
        var registry = new Conversations(temp.resolve("conversations"), () -> null);
        var spoken = new LinkedBlockingQueue<String>();
        var profiles = new VoiceProfileRegistry(Map.of(SpeechEmotion.NEUTRAL, new VoiceProfile("synthetic", temp.resolve("unused.wav"), "synthetic", "zh")), text -> {}, true);
        var speech = new ChatSpeechController(new AssistantSpeechService() {
            public CompletableFuture<Void> speak(String text, VoiceProfile profile) { spoken.add(text); return CompletableFuture.completedFuture(null); }
            public void stop() { } public void close() { }
        }, profiles, true, text -> {});
        WorkbenchWindow workbench = edt(() -> new WorkbenchWindow(registry, speech, false, CharacterActivityListener.NONE));
        PetWindow pet = edt(() -> {
            var window = PetWindow.startupSmokeWindow(() -> workbench,
                    () -> CompletableFuture.completedFuture(new BalanceReport("Synthetic", List.of(new BalanceReport.Line("账户", BigDecimal.TEN, "USD", false)), "", clock.instant())), watch);
            var field = PetWindow.class.getDeclaredField("speechController"); field.setAccessible(true); field.set(window, speech);
            window.setVisible(true); return window;
        });
        try {
            await(() -> watch.status().checkedAt() != null && !watch.status().busy()); assertEquals(ResetFeed.Kind.RESET.speech, spoken.poll(3, TimeUnit.SECONDS));
            edt(() -> {
                var field = PetWindow.class.getDeclaredField("popupMenu"); field.setAccessible(true); var menu = (JPopupMenu) field.get(pet);
                JMenuItem entry = Arrays.stream(menu.getComponents()).filter(c -> c instanceof JMenuItem item && "pet-reset-watch".equals(item.getName())).map(c -> (JMenuItem) c).findFirst().orElseThrow();
                entry.doClick(); return null;
            });
            await(() -> settings() != null); fx(() -> { settings().hide(); return null; });
            clock.advance(); current.set(notice("10002", clock.instant())); watch.checkNow().get(3, TimeUnit.SECONDS);
            assertNotNull(spoken.poll(3, TimeUnit.SECONDS));
            await(() -> desktopBubble() != null && text(desktopBubble().getScene().getRoot()).contains(ResetFeed.Kind.RESET.speech));
            fx(() -> { var root = desktopBubble().getScene().getRoot(); assertTrue(root.lookup("#reset-watch-source").isVisible()); capture(root, "desktop-notice"); return null; });

            edt(() -> { pet.openWorkbenchWindow(); return null; }); workbench.whenReady().get(12, TimeUnit.SECONDS);
            await(() -> root(workbench).lookup("#workbench-mascot") instanceof javafx.scene.image.ImageView image && image.getImage() != null);
            await(() -> { var field = WorkbenchWindow.class.getDeclaredField("windowVisible"); field.setAccessible(true); return field.getBoolean(workbench); });
            edt(() -> { workbench.toFront(); return null; });
            var observer = ResetWatch.class.getDeclaredField("notification"); observer.setAccessible(true);
            @SuppressWarnings("unchecked") var bridge = (java.util.function.Consumer<ResetFeed.Notice>) observer.get(watch);
            watch.onNotice(value -> {
                System.out.println("RESET_FIXTURE_DELIVER " + value.id()); bridge.accept(value);
                SwingUtilities.invokeLater(() -> Platform.runLater(() -> {
                    var label = root(workbench).lookup("#workbench-pet-bubble");
                    System.out.println("RESET_FIXTURE_AFTER_BRIDGE " + label);
                    System.out.println("RESET_FIXTURE_AFTER_TEXT " + text(root(workbench)));
                }));
            });
            clock.advance(); current.set(notice("10003", clock.instant())); watch.checkNow().get(3, TimeUnit.SECONDS);
            assertNotNull(spoken.poll(3, TimeUnit.SECONDS), "The workbench notice must reach the speech bridge");
            try {
                await(() -> { root(workbench).applyCss(); root(workbench).layout();
                    return root(workbench).lookup("#workbench-pet-bubble") instanceof Label label && label.getText().equals(ResetFeed.Kind.RESET.speech); });
            } catch (AssertionError failure) {
                System.out.println("RESET_FIXTURE_STATUS " + watch.status() + " calls=" + calls.get());
                edt(() -> { var field = PetWindow.class.getDeclaredField("workbenchDocked"); field.setAccessible(true);
                    var flag = WorkbenchWindow.class.getDeclaredField("windowVisible"); flag.setAccessible(true);
                    var actual = PetWindow.class.getDeclaredField("workbenchWindow"); actual.setAccessible(true);
                    System.out.println("RESET_FIXTURE_DOCK " + field.get(pet) + " visible=" + workbench.isVisible() + " active=" + flag.get(workbench)
                            + " state=" + workbench.getExtendedState() + " same=" + (actual.get(pet) == workbench)); return null; });
                fx(() -> { System.out.println("RESET_FIXTURE_TEXT " + text(root(workbench)));
                    var dock = root(workbench).lookup("#workbench-pet-dock");
                    for (String name : new String[]{"bubble", "source", "message"}) {
                        var field = WorkbenchPetDock.class.getDeclaredField(name); field.setAccessible(true);
                        var node = (javafx.scene.Node) field.get(dock);
                        System.out.println("RESET_FIXTURE_NODE " + name + " visible=" + node.isVisible() + " managed=" + node.isManaged() + " bounds=" + node.getBoundsInParent()
                                + (node instanceof Label label ? " text=" + label.getText() : ""));
                    }
                    capture(root(workbench), "failed-notice"); return null; });
                throw failure;
            }
            fx(() -> {
                root(workbench).applyCss(); root(workbench).layout();
                var credit = root(workbench).lookup("#reset-watch-source");
                assertTrue(credit.isVisible());
                var creditBounds = credit.localToScene(credit.getBoundsInLocal());
                var portrait = root(workbench).lookup("#workbench-mascot");
                assertTrue(creditBounds.getMaxY() <= portrait.localToScene(portrait.getBoundsInLocal()).getMinY());
                assertTrue(creditBounds.getHeight() >= 14, "The credit must be fully visible outside the message scroll area");
                capture(root(workbench), "workbench-notice");
                var image = root(workbench).lookup("#workbench-mascot");
                image.fireEvent(new MouseEvent(MouseEvent.MOUSE_CLICKED, 5, 5, 5, 5, MouseButton.PRIMARY, 1, false, false, false, false, true, false, false, false, false, true, null));
                return null;
            });
            await(() -> ((Label) root(workbench).lookup("#workbench-pet-bubble")).getText().contains("10.0"));
            assertFalse(fx(() -> root(workbench).lookup("#reset-watch-source").isVisible()), "Normal account messages clear relay attribution");
            fx(() -> {
                ((Button) root(workbench).lookup("#workbench-settings")).fire();
                var menu = javafx.stage.Window.getWindows().stream().filter(w -> w instanceof ContextMenu && w.isShowing()).map(w -> (ContextMenu) w).findFirst().orElseThrow();
                assertEquals("额度重置提醒", menu.getItems().get(2).getText()); menu.getItems().get(2).fire(); return null;
            });
            await(() -> settings() != null && settings().getScene().lookup("#reset-watch-post") != null);
            clock.advance(); current.set(new ResetFeed.Notice("10004", ResetFeed.Kind.PREVIEW, clock.instant(),
                    "合成未来重置预告。", URI.create("https://x.com/thsottiaux/status/10004"), clock.instant().plusSeconds(21600)));
            fx(() -> {
                var page = settings().getScene().getRoot();
                assertTrue(((CheckBox) page.lookup("#reset-watch-enabled")).isSelected());
                assertTrue(((Hyperlink) page.lookup("#reset-watch-post")).getText().contains("/thsottiaux/status/10003"));
                ((Button) page.lookup("#reset-watch-check")).fire();
                assertNotEquals(javafx.scene.Cursor.WAIT, settings().getScene().getCursor()); return null;
            });
            await(() -> calls.get() == 4 && !((Button) settings().getScene().lookup("#reset-watch-check")).isDisabled());
            fx(() -> { assertTrue(text(settings().getScene().getRoot()).contains("每 12 小时"));
                assertTrue(((Label) settings().getScene().lookup("#reset-watch-latest")).getText().contains("预告重置时间："));
                var page = settings().getScene().getRoot(); page.applyCss(); page.layout();
                for (String id : new String[]{"reset-watch-explanation", "reset-watch-latest"}) {
                    var label = (Label) page.lookup("#" + id);
                    assertTrue(label.getHeight() + 1 >= label.prefHeight(label.getWidth()), "Setting text must fit: " + id);
                    assertFalse(((javafx.scene.text.Text) label.lookup(".text")).getText().contains("…"), "Setting text must be fully rendered");
                }
                capture(page, "reset-settings"); ((CheckBox) settings().getScene().lookup("#reset-watch-enabled")).fire(); return null; });
            await(() -> !watch.status().enabled());
            clock.advance();
            fx(() -> { ((Button) settings().getScene().lookup("#reset-watch-check")).fire(); return null; });
            await(() -> calls.get() == 5 && !watch.status().busy());
            assertFalse(watch.status().enabled());
            edt(() -> { workbench.setVisible(false); return null; }); await(() -> settings() == null);
            edt(() -> { pet.dispose(); return null; }); assertFalse(watch.enabled()); assertTrue(watch.checkNow().isCancelled());
            System.out.println("CLOSURE_RESET_WATCH_NATIVE_PASS desktopEntry=true workbenchEntry=true text=true backgroundSpeech=true linkedCredit=true normalMessageClearsCredit=true accountClickPreserved=true asyncSettings=true startupSpeech=true twelveHourPolicy=true explicitDeadline=true persistedToggle=true ownerLifecycle=true syntheticOnly=true");
        } finally { edt(() -> { pet.dispose(); workbench.dispose(); return null; }); watch.close(); registry.close(); speech.close(); }
    }
    private static ResetFeed.Notice notice(String id, Instant at) { return new ResetFeed.Notice(id, ResetFeed.Kind.RESET, at, "合成重置公告，仅用于离线界面回归。", URI.create("https://x.com/thsottiaux/status/" + id)); }
    private static Parent root(WorkbenchWindow window) { return ((JFXPanel) window.getContentPane()).getScene().getRoot(); }
    private static javafx.stage.Stage settings() { return javafx.stage.Window.getWindows().stream().filter(w -> w instanceof javafx.stage.Stage s && w.isShowing() && "额度重置提醒".equals(s.getTitle())).map(w -> (javafx.stage.Stage) w).findFirst().orElse(null); }
    private static javafx.stage.Stage desktopBubble() { return javafx.stage.Window.getWindows().stream().filter(w -> w instanceof javafx.stage.Stage && w.isShowing() && w.getScene().lookup("#reset-watch-source") != null && w.getScene().lookup("#reset-watch-settings") == null).map(w -> (javafx.stage.Stage) w).findFirst().orElse(null); }
    private static String text(javafx.scene.Node node) { StringBuilder result = new StringBuilder(); if (node instanceof Labeled label) result.append(label.getText()); if (node instanceof Parent parent) for (var child : parent.getChildrenUnmodifiable()) result.append(text(child)); return result.toString(); }
    private static void capture(Parent root, String name) throws Exception { root.applyCss(); root.layout(); Path folder = Path.of("target/reset-watch"); Files.createDirectories(folder); ImageIO.write(SwingFXUtils.fromFXImage(root.snapshot(null, null), null), "png", folder.resolve(name + ".png").toFile()); }
    private static <T> T fx(Callable<T> action) throws Exception { var task = new FutureTask<>(action); Platform.runLater(task); return task.get(12, TimeUnit.SECONDS); }
    private static <T> T edt(Callable<T> action) throws Exception { var task = new FutureTask<>(action); SwingUtilities.invokeAndWait(task); return task.get(); }
    private static void await(Callable<Boolean> condition) throws Exception { long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(12); while (System.nanoTime() < end) { if (fx(condition)) return; Thread.sleep(30); } assertTrue(fx(condition)); }
}
