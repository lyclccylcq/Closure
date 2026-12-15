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
        var extras = new AtomicReference<List<ResetFeed.Notice>>(List.of());
        var watch = new ResetWatch(temp.resolve("watch.properties"), () -> {
            calls.incrementAndGet();
            var batch = new ArrayList<>(List.of(current.get()));
            batch.addAll(extras.get());
            return new ResetFeed.Snapshot(clock.instant(), batch);
        }, clock);
        var registry = new Conversations(temp.resolve("conversations"), () -> null);
        var spoken = new LinkedBlockingQueue<String>(); var failNextSpeech = new AtomicBoolean();
        var nextPlayback = new AtomicReference<CompletableFuture<Void>>();
        var profiles = new VoiceProfileRegistry(Map.of(SpeechEmotion.NEUTRAL, new VoiceProfile("synthetic", temp.resolve("unused.wav"), "synthetic", "zh")), text -> {}, true);
        var constructor = ChatSpeechController.class.getDeclaredConstructor(AssistantSpeechService.class, VoiceProfileRegistry.class, boolean.class, java.util.function.Consumer.class, boolean.class, boolean.class);
        constructor.setAccessible(true);
        var speech = constructor.newInstance(new AssistantSpeechService() {
            public CompletableFuture<Void> speak(String text, VoiceProfile profile) {
                var playback = nextPlayback.getAndSet(null);
                boolean fail = failNextSpeech.getAndSet(false);
                spoken.add(text);
                if (fail) return CompletableFuture.failedFuture(new IllegalStateException("Synthetic speech failure"));
                return playback == null ? CompletableFuture.completedFuture(null) : playback;
            }
            public void stop() { } public void close() { }
        }, profiles, true, (java.util.function.Consumer<String>) text -> {}, false, true);
        WorkbenchWindow workbench = edt(() -> new WorkbenchWindow(registry, speech, false, CharacterActivityListener.NONE));
        PetWindow pet = edt(() -> {
            var window = PetWindow.startupSmokeWindow(() -> workbench,
                    () -> CompletableFuture.completedFuture(new BalanceReport("Synthetic", List.of(new BalanceReport.Line("账户", BigDecimal.TEN, "USD", false)), "", clock.instant())), watch);
            var field = PetWindow.class.getDeclaredField("speechController"); field.setAccessible(true); field.set(window, speech);
            window.setVisible(true); return window;
        });
        try {
            await(() -> watch.status().checkedAt() != null && !watch.status().busy()); assertEquals(ResetMessages.automatic(notice("10001", clock.instant()), Clock.systemDefaultZone()), spoken.poll(3, TimeUnit.SECONDS));
            edt(() -> {
                var field = PetWindow.class.getDeclaredField("popupMenu"); field.setAccessible(true); var menu = (JPopupMenu) field.get(pet);
                JMenuItem entry = Arrays.stream(menu.getComponents()).filter(c -> c instanceof JMenuItem item && "pet-reset-watch".equals(item.getName())).map(c -> (JMenuItem) c).findFirst().orElseThrow();
                assertEquals("Tibo 动态…", entry.getText());
                entry.doClick(); return null;
            });
            await(() -> settings() != null); fx(() -> { settings().hide(); return null; });
            var desktopAudio = new CompletableFuture<Void>();
            nextPlayback.set(desktopAudio);
            clock.advance(); current.set(notice("10002", clock.instant())); watch.checkNow().get(3, TimeUnit.SECONDS);
            assertNotNull(spoken.poll(3, TimeUnit.SECONDS));
            await(() -> desktopBubble() != null && text(desktopBubble().getScene().getRoot()).contains(ResetMessages.automatic(notice("10001", clock.instant()), Clock.systemDefaultZone())));
            fx(() -> { var root = desktopBubble().getScene().getRoot(); assertFalse(root.lookup("#reset-watch-source").isVisible()); capture(root, "desktop-notice"); return null; });
            desktopAudio.complete(null);

            edt(() -> { pet.openWorkbenchWindow(); return null; }); workbench.whenReady().get(12, TimeUnit.SECONDS);
            await(() -> {
                var dock = root(workbench).lookup("#workbench-pet-dock");
                return dock != null && dock.lookup("#workbench-mascot") instanceof javafx.scene.image.ImageView image && image.getImage() != null;
            });
            var dockAudio = new CompletableFuture<Void>();
            nextPlayback.set(dockAudio);
            clock.advance(); current.set(notice("10003", clock.instant())); watch.checkNow().get(3, TimeUnit.SECONDS);
            assertEquals(ResetMessages.automatic(notice("10001", clock.instant()), Clock.systemDefaultZone()), spoken.poll(3, TimeUnit.SECONDS));
            await(() -> { root(workbench).applyCss(); root(workbench).layout();
                return root(workbench).lookup("#workbench-pet-bubble") instanceof Label label && label.getText().equals(ResetMessages.automatic(notice("10001", clock.instant()), Clock.systemDefaultZone())); });
            fx(() -> {
                root(workbench).applyCss(); root(workbench).layout();
                var credit = root(workbench).lookup("#reset-watch-source");
                assertFalse(credit.isVisible());
                assertFalse(credit.isManaged(), "No source line should reserve bubble space");
                assertTrue(root(workbench).lookup("#workbench-mascot").isVisible());
                capture(root(workbench), "workbench-notice");
                var image = root(workbench).lookup("#workbench-mascot");
                image.fireEvent(new MouseEvent(MouseEvent.MOUSE_CLICKED, 5, 5, 5, 5, MouseButton.PRIMARY, 1, false, false, false, false, true, false, false, false, false, true, null));
                return null;
            });
            await(() -> ((Label) root(workbench).lookup("#workbench-pet-bubble")).getText().contains("10.0"));
            dockAudio.complete(null);
            Thread.sleep(750);
            assertTrue(fx(() -> root(workbench).lookup("#workbench-pet-bubble").isVisible()),
                    "Late completion must not hide the replacement account message");
            assertFalse(fx(() -> root(workbench).lookup("#reset-watch-source").isVisible()), "Normal account messages clear relay attribution");
            spoken.clear();
            fx(() -> {
                ((Button) root(workbench).lookup("#workbench-settings")).fire();
                var menu = javafx.stage.Window.getWindows().stream().filter(w -> w instanceof ContextMenu && w.isShowing()).map(w -> (ContextMenu) w).findFirst().orElseThrow();
                assertEquals("Tibo 动态", menu.getItems().get(2).getText()); menu.getItems().get(2).fire(); return null;
            });
            await(() -> settings() != null && settings().getScene().lookup("#reset-watch-post") != null);
            clock.advance(); current.set(new ResetFeed.Notice("10004", ResetFeed.Kind.PREVIEW, clock.instant(),
                    "合成未来重置预告。", URI.create("https://x.com/thsottiaux/status/10004"), clock.instant().plusSeconds(21600)));
            fx(() -> {
                var page = settings().getScene().getRoot();
                assertTrue(((CheckBox) page.lookup("#reset-watch-enabled")).isSelected());
                assertTrue(((Hyperlink) page.lookup("#reset-watch-post")).getTooltip().getText().contains("/thsottiaux/status/10003"));
                assertEquals("手动检查并播报", ((Button) page.lookup("#reset-watch-check")).getText());
                assertFalse(text(page).contains("5 分钟"));
                ((Button) page.lookup("#reset-watch-check")).fire();
                assertNotEquals(javafx.scene.Cursor.WAIT, settings().getScene().getCursor()); return null;
            });
            await(() -> calls.get() == 4 && !((Button) settings().getScene().lookup("#reset-watch-check")).isDisabled());
            String freshReport = spoken.poll(3, TimeUnit.SECONDS);
            assertNotNull(freshReport); assertTrue(freshReport.contains("Tibo 预计最晚")); assertFalse(freshReport.contains("合成未来重置预告"));
            await(() -> ((Label) root(workbench).lookup("#workbench-pet-bubble")).getText().equals(freshReport));
            assertNull(spoken.poll(120, TimeUnit.MILLISECONDS), "One manual check must not also trigger an automatic voice");
            var manualAudio = new CompletableFuture<Void>();
            nextPlayback.set(manualAudio);
            fx(() -> { ((Button) settings().getScene().lookup("#reset-watch-check")).fire(); return null; });
            String cachedReport = spoken.poll(3, TimeUnit.SECONDS); assertNotNull(cachedReport);
            assertTrue(cachedReport.contains("上次消息是")); assertTrue(cachedReport.contains("重置额度")); assertEquals(4, calls.get());
            await(() -> ((Label) root(workbench).lookup("#workbench-pet-bubble")).getText().equals(cachedReport));
            fx(() -> { assertFalse(root(workbench).lookup("#reset-watch-source").isVisible()); capture(root(workbench), "manual-report"); return null; });
            Thread.sleep(750);
            assertTrue(fx(() -> root(workbench).lookup("#workbench-pet-bubble").isVisible()), "Keep caption during playback");
            long finished = System.nanoTime();
            manualAudio.complete(null);
            await(() -> !root(workbench).lookup("#workbench-pet-bubble").isVisible());
            assertTrue(System.nanoTime() - finished < TimeUnit.MILLISECONDS.toNanos(1800), "Dismiss after manual playback");
            fx(() -> { assertTrue(text(settings().getScene().getRoot()).contains("每 12 小时"));
                assertTrue(((Label) settings().getScene().lookup("#reset-watch-latest")).getText().contains("重置预告"));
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
            String pausedReport = spoken.poll(3, TimeUnit.SECONDS); assertNotNull(pausedReport);
            assertTrue(pausedReport.contains("暂无新消息")); assertTrue(pausedReport.contains("重置额度"));
            await(() -> ((Label) root(workbench).lookup("#workbench-pet-bubble")).getText().equals(pausedReport));
            assertNull(watch.status().nextCheck());
            failNextSpeech.set(true);
            fx(() -> { ((Button) settings().getScene().lookup("#reset-watch-check")).fire(); return null; });
            assertNotNull(spoken.poll(3, TimeUnit.SECONDS));
            await(() -> ((Label) settings().getScene().lookup("#reset-watch-status")).getText().contains("语音未播出"));
            Thread.sleep(750);
            assertTrue(fx(() -> root(workbench).lookup("#workbench-pet-bubble").isVisible()), "Keep text on voice failure");
            System.out.println("CLOSURE_DOCK_CAPTIONS_PASS replacementVisible=true manualHidden=true failureReadable=true");
            assertEquals(5, calls.get(), "A cached explicit report should not retry the source or failed speech");
            fx(() -> { capture(settings().getScene().getRoot(), "reset-voice-error"); return null; });
            clock.advance();
            extras.set(List.of(
                    new ResetFeed.Notice("10005", ResetFeed.Kind.MODEL, clock.instant().minusSeconds(15),
                            "GPT-8 mini 已在 Codex 上线，支持更长的代码审查任务。", URI.create("https://x.com/thsottiaux/status/10005")),
                    new ResetFeed.Notice("10006", ResetFeed.Kind.TECH, clock.instant().minusSeconds(25),
                            "Codex CLI 新增并行工具调用，多个独立任务可以同时运行。", URI.create("https://x.com/thsottiaux/status/10006"))));
            fx(() -> { ((Button) settings().getScene().lookup("#reset-watch-check")).fire(); return null; });
            String digest = spoken.poll(3, TimeUnit.SECONDS);
            assertNotNull(digest);
            assertTrue(digest.contains("GPT-8 mini") && digest.contains("技术更新"));
            assertNull(spoken.poll(120, TimeUnit.MILLISECONDS));
            await(() -> settings().getScene().lookup("#reset-watch-post-3") != null);
            fx(() -> {
                var page = settings().getScene().getRoot();
                assertTrue(text(page).contains("并行工具调用"));
                assertTrue(text(page).contains("GPT-8 mini"));
                assertTrue(page.lookup("#reset-watch-source").isVisible());
                capture(page, "tibo-digest");
                Map.of("tech", "10006", "model", "10005", "quota", "10004").forEach((topic, id) -> {
                    ((Button) page.lookup("#tibo-filter-" + topic)).fire();
                    assertNull(page.lookup("#reset-watch-post-2"));
                    var link = (Hyperlink) page.lookup("#reset-watch-post");
                    assertEquals("https://x.com/thsottiaux/status/" + id, link.getTooltip().getText());
                });
                return null;
            });
            edt(() -> { workbench.setVisible(false); return null; }); await(() -> settings() == null);
            edt(() -> { pet.dispose(); return null; }); assertFalse(watch.enabled()); assertTrue(watch.checkNow().isCancelled());
            System.out.println("CLOSURE_RESET_WATCH_NATIVE_PASS desktopEntry=true workbenchEntry=true text=true backgroundSpeech=true bubbleCreditHidden=true settingsCreditPreserved=true normalMessageClearsCredit=true accountClickPreserved=true asyncSettings=true startupSpeech=true twelveHourPolicy=true explicitDeadline=true hostedVoice=true conciseDates=true speechFailureVisible=true manualNewOnce=true manualCachedReplay=true manualPausedReport=true persistedToggle=true ownerLifecycle=true syntheticOnly=true");
        } finally { edt(() -> { pet.dispose(); workbench.dispose(); return null; }); watch.close(); registry.close(); speech.close(); }
    }
    private static ResetFeed.Notice notice(String id, Instant at) { return new ResetFeed.Notice(id, ResetFeed.Kind.RESET, at, "合成重置公告，仅用于离线界面回归。", URI.create("https://x.com/thsottiaux/status/" + id)); }
    private static Parent root(WorkbenchWindow window) { return ((JFXPanel) window.getContentPane()).getScene().getRoot(); }
    private static javafx.stage.Stage settings() { return javafx.stage.Window.getWindows().stream().filter(w -> w instanceof javafx.stage.Stage s && w.isShowing() && "Tibo 动态".equals(s.getTitle())).map(w -> (javafx.stage.Stage) w).findFirst().orElse(null); }
    private static javafx.stage.Stage desktopBubble() { return javafx.stage.Window.getWindows().stream().filter(w -> w instanceof javafx.stage.Stage && w.isShowing() && w.getScene().lookup("#reset-watch-source") != null && w.getScene().lookup("#reset-watch-settings") == null).map(w -> (javafx.stage.Stage) w).findFirst().orElse(null); }
    private static String text(javafx.scene.Node node) { StringBuilder result = new StringBuilder(); if (node instanceof Labeled label) result.append(label.getText()); if (node instanceof Parent parent) for (var child : parent.getChildrenUnmodifiable()) result.append(text(child)); return result.toString(); }
    private static void capture(Parent root, String name) throws Exception { root.applyCss(); root.layout(); Path folder = Path.of("target/reset-watch"); Files.createDirectories(folder); ImageIO.write(SwingFXUtils.fromFXImage(root.snapshot(null, null), null), "png", folder.resolve(name + ".png").toFile()); }
    private static <T> T fx(Callable<T> action) throws Exception { var task = new FutureTask<>(action); Platform.runLater(task); return task.get(12, TimeUnit.SECONDS); }
    private static <T> T edt(Callable<T> action) throws Exception { var task = new FutureTask<>(action); SwingUtilities.invokeAndWait(task); return task.get(); }
    private static void await(Callable<Boolean> condition) throws Exception { long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(12); while (System.nanoTime() < end) { if (fx(condition)) return; Thread.sleep(30); } assertTrue(fx(condition)); }
}
