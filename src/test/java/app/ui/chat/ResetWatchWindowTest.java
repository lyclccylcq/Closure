package app.ui.chat;

import app.billing.*;
import app.githubbrief.GitHubBrief;
import app.githubbrief.GitHubFeed.*;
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
    @Test void queuedResetAndNewsAreDroppedOnFocusButManualReplayCanStillReachThePet() throws Exception {
        var clock = new Time();
        var news = notice("10222",clock.instant());
        var watch = new ResetWatch(temp.resolve("synthetic-reset.properties"),
                () -> new ResetFeed.Snapshot(clock.instant(),List.of(news)),clock);
        var edition = new Edition(Origin.TRENDING,List.of(
                new Project("demo/A","A browser automation framework","Java",101),
                new Project("demo/B","Example two","Rust",102),
                new Project("demo/C","Example three","Go",103)));
        var brief = new GitHubBrief(temp.resolve("synthetic-brief.properties"),() -> edition,clock);
        var speech = new LinkedBlockingQueue<String>();
        var greeting = new CompletableFuture<Void>();
        var quiet = new app.reminder.QuietHours(clock);
        var asked = new AtomicInteger();
        var window = new app.ui.resetwatch.ResetWatchWindow(watch,greeting,Duration.ZERO,brief,quiet::ticket,
                (topic, allowed) -> { asked.incrementAndGet(); return fail("Suppressed question"); },
                (report,allowed,mode) -> {
                    if (allowed.getAsBoolean()) speech.add((mode == ResetAnnouncements.Mode.MANUAL ? "手动" : "自动") + report.text());
                    return CompletableFuture.completedFuture(null);
                });
        try {
            window.start();
            watch.start().get(6, TimeUnit.SECONDS);
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
            while (!brief.status().queued() && System.nanoTime() < end) Thread.sleep(15);
            assertTrue(brief.status().queued());
            quiet.untilResumed();
            greeting.complete(null);
            while (brief.status().queued() && System.nanoTime() < end) Thread.sleep(15);
            assertFalse(brief.status().queued());
            assertNull(brief.status().delivered());
            brief.replay();
            String replay = speech.poll(4,TimeUnit.SECONDS);
            assertNotNull(replay);
            assertTrue(replay.startsWith("手动") && replay.contains("GitHub"),replay);
            quiet.resume();
            clock.advance();
            clock.advance();
            assertTrue(quiet.everydayAllowed());
            assertTrue(speech.isEmpty());
            assertEquals(0, asked.get());
        } finally { window.dispose(); watch.close(); }
    }

    @Test void githubDoesNotWaitOnResetAndSkippingCannotConsentToEitherReport() throws Exception {
        var clock = new Time();
        var release = new CompletableFuture<Void>();
        var watch = new ResetWatch(temp.resolve("slow-reset.properties"), () -> {
            release.join();
            return new ResetFeed.Snapshot(clock.instant(), List.of(notice("10008", clock.instant())));
        }, clock);
        var brief = new GitHubBrief(temp.resolve("fast-news.properties"), () -> new Edition(Origin.RECENT, List.of(
                new Project("org/Scribe", "Speech to text", "Python", 100),
                new Project("org/A", "A library", "Java", 50),
                new Project("org/B", "", "Rust", 25))), clock);
        var pet = edt(() -> {
            var owner = PetWindow.startupSmokeWindow();
            var monitor = PetWindow.class.getDeclaredField("resetWatch");
            monitor.setAccessible(true); monitor.set(owner, watch);
            var init = PetWindow.class.getDeclaredMethod("initResetWatch", GitHubBrief.class);
            init.setAccessible(true); owner.setVisible(true); init.invoke(owner, brief);
            return owner;
        });
        try {
            var github = awaitOffer("github-offer");
            assertFalse(watch.start().isDone());
            assertTrue(brief.status().queued());
            var stale = edt(() -> (JButton) find(github, "report-confirm"));
            assertEquals("现在查看", edt(stale::getText));
            answer(github, false);
            release.complete(null);
            var reset = awaitOffer("tibo-offer");
            edt(() -> { stale.doClick(0); return null; });
            assertTrue(edt(reset::isShowing));
            assertNull(brief.status().delivered());
            var bubble = PetWindow.class.getDeclaredField("speechBubbleWindow");
            bubble.setAccessible(true);
            assertNull(edt(() -> bubble.get(pet)));
            answer(reset, true);
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
            while (edt(() -> bubble.get(pet)) == null && System.nanoTime() < until) Thread.sleep(20);
            assertNotNull(edt(() -> bubble.get(pet)));
            await(() -> desktopBubble() != null && text(desktopBubble().getScene().getRoot()).contains("Tibo"));
            assertFalse(fx(() -> text(desktopBubble().getScene().getRoot()).contains("Scribe")));
            assertNull(brief.status().delivered());
        } finally {
            release.complete(null);
            edt(() -> { pet.dispose(); return null; });
            brief.close(); watch.close();
        }
    }

    @Test void openPromptFollowsThePetAndAStaleTextOnlyClickCannotStartSpeech() throws Exception {
        var owner = edt(() -> {
            var frame = new JFrame();
            frame.setUndecorated(true); frame.setSize(180, 180); frame.setLocationRelativeTo(null);
            frame.setVisible(true);
            return frame;
        });
        try {
            var voice = new AtomicBoolean(true);
            var eligible = new AtomicBoolean(true);
            var prompt = new app.ui.coach.PetQuestion(owner, () -> owner, voice::get);
            var decision = prompt.ask(ResetAnnouncements.Topic.TIBO, eligible::get);
            var offer = awaitOffer("tibo-offer");
            var confirm = edt(() -> (JButton) find(offer, "report-confirm"));
            var before = edt(offer::getLocation);
            assertEquals("现在播报", edt(confirm::getText));
            edt(() -> { owner.setLocation(owner.getX() + 40, owner.getY()); voice.set(false); return null; });
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (edt(confirm::getText).equals("现在播报") && System.nanoTime() < end) Thread.sleep(20);
            assertEquals("现在查看", edt(confirm::getText));
            assertNotEquals(before, edt(offer::getLocation));
            edt(() -> {
                voice.set(true);
                confirm.doClick(0);
                assertFalse(decision.isDone());
                assertEquals("现在播报", confirm.getText());
                eligible.set(false);
                confirm.doClick(0);
                return null;
            });
            assertTrue(decision.isCancelled());
            edt(() -> { assertFalse(offer.isShowing()); return null; });
        } finally { edt(() -> { owner.dispose(); return null; }); }
    }

    @Test void settingsCanAnswerThePendingOfferOnceAndTextOnlySurvivesAnImmediateUnmute() throws Exception {
        var clock = new Time();
        var release = new CompletableFuture<Void>();
        var watch = new ResetWatch(temp.resolve("late-reset.properties"), () -> {
            release.join();
            return new ResetFeed.Snapshot(clock.instant(), List.of(notice("10999", clock.instant())));
        }, clock);
        var edition = new Edition(Origin.TRENDING, List.of(
                new Project("org/Slides", "A screen recorder", "Java", 301),
                new Project("org/B", "A library", "", 202),
                new Project("org/C", "", "", 103)));
        var requests = new AtomicInteger();
        var brief = new GitHubBrief(temp.resolve("open-question.properties"), () -> {
            requests.incrementAndGet();
            return edition;
        }, clock);
        var spoken = new LinkedBlockingQueue<String>();
        var playback = new CompletableFuture<Void>();
        var speech = syntheticSpeech(spoken, new AtomicReference<>(playback), new AtomicBoolean());
        var pet = edt(() -> {
            var owner = PetWindow.startupSmokeWindow();
            var voice = PetWindow.class.getDeclaredField("speechController");
            voice.setAccessible(true); voice.set(owner, speech);
            var monitor = PetWindow.class.getDeclaredField("resetWatch");
            monitor.setAccessible(true); monitor.set(owner, watch);
            var init = PetWindow.class.getDeclaredMethod("initResetWatch", GitHubBrief.class);
            init.setAccessible(true); owner.setVisible(true); init.invoke(owner, brief);
            return owner;
        });
        try {
            var offer = awaitOffer("github-offer");
            var stale = edt(() -> (JButton) find(offer, "report-confirm"));
            edt(() -> {
                var open = PetWindow.class.getDeclaredMethod("openResetWatchSettings");
                open.setAccessible(true); open.invoke(pet); return null;
            });
            await(() -> settings() != null && settings().getScene().lookup("#github-intro") != null
                    && !settings().getScene().lookup("#github-play").isDisabled());
            assertTrue(spoken.isEmpty());
            fx(() -> {
                var play = (Button) settings().getScene().lookup("#github-play");
                play.fire(); play.fire();
                return null;
            });
            assertEquals(edition.introduction().orElseThrow().speech(), spoken.poll(3, TimeUnit.SECONDS));
            edt(() -> { assertFalse(offer.isShowing()); stale.doClick(0); return null; });
            await(() -> settings().getScene().lookup("#github-play").isDisabled());
            assertNull(brief.status().delivered());
            playback.complete(null);
            await(() -> LocalDate.now(clock).equals(brief.status().delivered()));
            assertEquals(1, requests.get()); assertTrue(spoken.isEmpty());
            fx(() -> { settings().hide(); return null; });
            speech.setMuted(true);
            release.complete(null);
            var reset = awaitOffer("tibo-offer");
            edt(() -> {
                var view = (JButton) find(reset, "report-confirm");
                assertEquals("现在查看", view.getText());
                view.doClick(0);
                speech.setMuted(false); // Runs before the queued Swing delivery.
                return null;
            });
            assertTrue(speech.isAutoSpeakEnabled());
            await(() -> desktopBubble() != null && text(desktopBubble().getScene().getRoot()).contains("Tibo"));
            assertTrue(spoken.isEmpty());
        } finally {
            playback.complete(null); release.complete(null);
            edt(() -> { pet.dispose(); return null; });
            brief.close(); watch.close(); speech.close();
        }
    }

    private ChatSpeechController syntheticSpeech(BlockingQueue<String> spoken,
            AtomicReference<CompletableFuture<Void>> nextPlayback, AtomicBoolean failNextSpeech) throws Exception {
        var profiles = new VoiceProfileRegistry(Map.of(SpeechEmotion.NEUTRAL, new VoiceProfile("synthetic", temp.resolve("unused.wav"), "synthetic", "zh")), text -> {}, true);
        var constructor = ChatSpeechController.class.getDeclaredConstructor(AssistantSpeechService.class, VoiceProfileRegistry.class, boolean.class, java.util.function.Consumer.class, boolean.class, boolean.class);
        constructor.setAccessible(true);
        return constructor.newInstance(new AssistantSpeechService() {
            public CompletableFuture<Void> speak(String text, VoiceProfile profile) {
                var playback = nextPlayback.getAndSet(null);
                boolean fail = failNextSpeech.getAndSet(false);
                spoken.add(text);
                if (fail) return CompletableFuture.failedFuture(new IllegalStateException("Synthetic speech failure"));
                return playback == null ? CompletableFuture.completedFuture(null) : playback;
            }
            public void stop() { } public void close() { }
        }, profiles, true, (java.util.function.Consumer<String>) text -> {}, false, true);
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
        var edition = new Edition(Origin.TRENDING, List.of(
                new Project("studio/Frame", "Create short videos from storyboards with a local AI video editor.", "TypeScript", 1281),
                new Project("toolkit/Relay", "A compact command line tool for testing local services.", "Rust", 407),
                new Project("cloud/Atlas", "Explore an interactive map of the night sky.", "Python", 295)));
        var fetches = new AtomicInteger();
        var cache = temp.resolve("brief.properties"); Files.writeString(cache, "enabled=false\n");
        var brief = new GitHubBrief(cache, () -> { fetches.incrementAndGet(); return edition; }, clock);
        var registry = new Conversations(temp.resolve("conversations"), () -> null);
        var spoken = new LinkedBlockingQueue<String>(); var failNextSpeech = new AtomicBoolean();
        var nextPlayback = new AtomicReference<CompletableFuture<Void>>();
        var speech = syntheticSpeech(spoken, nextPlayback, failNextSpeech);
        WorkbenchWindow workbench = edt(() -> new WorkbenchWindow(registry, speech, false, CharacterActivityListener.NONE));
        PetWindow pet = edt(() -> {
            var window = PetWindow.startupSmokeWindow(() -> workbench,
                    () -> CompletableFuture.completedFuture(new BalanceReport("Synthetic", List.of(new BalanceReport.Line("账户", BigDecimal.TEN, "USD", false)), "", clock.instant())));
            var field = PetWindow.class.getDeclaredField("speechController"); field.setAccessible(true); field.set(window, speech);
            var monitor = PetWindow.class.getDeclaredField("resetWatch"); monitor.setAccessible(true); monitor.set(window, watch);
            var init = PetWindow.class.getDeclaredMethod("initResetWatch", GitHubBrief.class); init.setAccessible(true);
            window.setVisible(true); init.invoke(window, brief); return window;
        });
        try {
            var startup = awaitOffer("tibo-offer");
            assertTrue(spoken.isEmpty());
            assertNull(fx(ResetWatchWindowTest::desktopBubble));
            answer(startup, true);
            assertEquals(ResetMessages.automatic(notice("10001", clock.instant()), Clock.systemDefaultZone()), spoken.poll(3, TimeUnit.SECONDS));
            edt(() -> {
                var field = PetWindow.class.getDeclaredField("popupMenu"); field.setAccessible(true); var menu = (JPopupMenu) field.get(pet);
                JMenuItem entry = Arrays.stream(menu.getComponents()).filter(c -> c instanceof JMenuItem item && "pet-reset-watch".equals(item.getName())).map(c -> (JMenuItem) c).findFirst().orElseThrow();
                assertEquals("GitHub 与重置…", entry.getText());
                entry.doClick(); return null;
            });
            await(() -> settings() != null && settings().getScene().lookup("#github-refresh") instanceof Button b && !b.isDisabled());
            fx(() -> {
                assertFalse(((CheckBox) settings().getScene().lookup("#github-enabled")).isSelected());
                ((Button) settings().getScene().lookup("#github-refresh")).fire(); return null;
            });
            await(() -> settings().getScene().lookup("#github-project-3") != null);
            assertEquals(1, fetches.get()); assertTrue(spoken.isEmpty());
            fx(() -> {
                var page = settings().getScene().getRoot();
                assertEquals("https://github.com/studio/Frame", ((Hyperlink) page.lookup("#github-project-1")).getTooltip().getText());
                assertTrue(((Label) page.lookup("#github-stars-1")).getText().contains("当日 +1281"));
                assertTrue(((Label) page.lookup("#github-description-1")).getText().contains("storyboards"));
                assertTrue(((Label) page.lookup("#github-intro")).getText().contains("分镜"));
                assertEquals("启动时询问", ((CheckBox) page.lookup("#github-enabled")).getText());
                assertEquals("播报简介", ((Button) page.lookup("#github-play")).getText());
                assertNull(page.lookup("#github-project-4"));
                ((CheckBox) page.lookup("#github-enabled")).fire(); return null;
            });
            await(() -> brief.status().enabled() && ((Label) settings().getScene().lookup("#github-status")).getText().contains("每天"));
            assertTrue(watch.enabled());
            fx(() -> {
                var page = settings().getScene().getRoot(); capture(page, "github-settings");
                ((Button) page.lookup("#github-play")).fire(); return null;
            });
            assertEquals(edition.introduction().orElseThrow().speech(), spoken.poll(3, TimeUnit.SECONDS));
            assertEquals(1, fetches.get());
            assertNull(brief.status().delivered());
            fx(() -> { settings().hide(); return null; });
            System.out.println("CLOSURE_GITHUB_WINDOW_PASS links=true threeProjects=true refresh=true manualPlayback=true independentToggle=true");
            var desktopAudio = new CompletableFuture<Void>();
            nextPlayback.set(desktopAudio);
            clock.advance(); current.set(notice("10002", clock.instant())); watch.checkNow().get(3, TimeUnit.SECONDS);
            var desktop = awaitOffer("tibo-offer");
            assertSame(pet, edt(desktop::getOwner));
            assertTrue(spoken.isEmpty());
            answer(desktop, true);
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
            var docked = awaitOffer("tibo-offer");
            assertSame(workbench, edt(docked::getOwner));
            assertTrue(spoken.isEmpty());
            answer(docked, true);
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
                assertEquals("GitHub 与重置", menu.getItems().get(2).getText()); menu.getItems().get(2).fire(); return null;
            });
            await(() -> settings() != null && settings().getScene().lookup("#github-project-1") != null);
            fx(() -> { ((Button) settings().getScene().lookup("#reset-tab")).fire(); return null; });
            await(() -> settings().getScene().lookup("#reset-watch-post") != null);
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
            extras.set(List.of(notice("10005", clock.instant().minusSeconds(15)),
                    new ResetFeed.Notice("10006", ResetFeed.Kind.BANKED_AVAILABLE, clock.instant().minusSeconds(25),
                            "合成补给。", URI.create("https://x.com/thsottiaux/status/10006"))));
            fx(() -> { ((Button) settings().getScene().lookup("#reset-watch-check")).fire(); return null; });
            String digest = spoken.poll(3, TimeUnit.SECONDS);
            assertNotNull(digest); assertTrue(digest.contains("2条额度重置消息")); assertTrue(digest.contains("公告额度重置"));
            assertNull(spoken.poll(120, TimeUnit.MILLISECONDS));
            await(() -> settings().getScene().lookup("#reset-watch-post-3") != null);
            fx(() -> {
                var page = settings().getScene().getRoot();
                assertTrue(text(page).contains("额度补给已上线"));
                assertTrue(text(page).contains("重置预告"));
                assertNull(page.lookup("#tibo-filter-model"));
                assertTrue(page.lookup("#reset-watch-source").isVisible());
                capture(page, "reset-digest");
                Map.of("", "10004", "-2", "10005", "-3", "10006").forEach((suffix, id) -> {
                    var link = (Hyperlink) page.lookup("#reset-watch-post" + suffix);
                    assertEquals("https://x.com/thsottiaux/status/" + id, link.getTooltip().getText());
                });
                return null;
            });
            clock.advance();
            extras.set(List.of());
            current.set(new ResetFeed.Notice("10007", ResetFeed.Kind.PREVIEW, clock.instant(), "合成原帖。",
                    URI.create("https://x.com/thsottiaux/status/10007"), Instant.parse("2026-12-03T00:30:00Z"), ResetFeed.Timing.POST_BY));
            fx(() -> { ((Button) settings().getScene().lookup("#reset-watch-check")).fire(); return null; });
            String expected = "Tibo 预计最晚在北京时间12月3日8点30分重置额度。";
            assertEquals("博士，" + expected, spoken.poll(3, TimeUnit.SECONDS));
            await(() -> ((Label) root(workbench).lookup("#workbench-pet-bubble")).getText().equals("博士，" + expected)
                    && ((Label) settings().getScene().lookup("#tibo-summary")).getText().equals(expected));
            fx(() -> {
                capture(settings().getScene().getRoot(), "reset-beijing");
                var page = settings().getScene().getRoot();
                ((Button) page.lookup("#github-tab")).fire();
                assertTrue(((CheckBox) page.lookup("#github-enabled")).isSelected());
                return null;
            });
            edt(() -> { workbench.setVisible(false); return null; }); await(() -> settings() == null);
            edt(() -> { pet.dispose(); return null; }); assertFalse(watch.enabled()); assertTrue(watch.checkNow().isCancelled());
            System.out.println("CLOSURE_RESET_WATCH_NATIVE_PASS desktopEntry=true workbenchEntry=true text=true backgroundSpeech=true bubbleCreditHidden=true settingsCreditPreserved=true normalMessageClearsCredit=true accountClickPreserved=true asyncSettings=true startupSpeech=true twelveHourPolicy=true explicitDeadline=true hostedVoice=true conciseDates=true speechFailureVisible=true manualNewOnce=true manualCachedReplay=true manualPausedReport=true persistedToggle=true ownerLifecycle=true syntheticOnly=true");
        } finally { edt(() -> { pet.dispose(); workbench.dispose(); return null; }); brief.close(); watch.close(); registry.close(); speech.close(); }
    }
    static JWindow awaitOffer(String name) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < until) {
            JWindow offer = edt(() -> {
                var all = Arrays.stream(java.awt.Window.getWindows())
                        .filter(w -> w.isShowing() && ("github-offer".equals(w.getName()) || "tibo-offer".equals(w.getName())))
                        .toList();
                if (all.isEmpty()) return null;
                assertEquals(1, all.size());
                var popup = (JWindow) all.getFirst();
                assertEquals(name, popup.getName());
                assertFalse(popup.isFocusableWindow()); assertFalse(popup.isAutoRequestFocus());
                assertTrue(popup.isAlwaysOnTop()); assertTrue(popup.getWidth() < 400 && popup.getHeight() < 190);
                assertTrue(Arrays.stream(java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices())
                        .anyMatch(device -> device.getDefaultConfiguration().getBounds().contains(popup.getBounds())));
                var label = (JLabel) find(popup, "report-question");
                assertTrue(label.getText().contains(name.equals("github-offer") ? "项目" : "重置"));
                assertTrue(label.getWidth() >= label.getPreferredSize().width);
                assertEquals("这次跳过", ((JButton) find(popup, "report-skip")).getText());
                var folder = Files.createDirectories(Path.of("target/reset-watch"));
                var image = new java.awt.image.BufferedImage(popup.getWidth(), popup.getHeight(), java.awt.image.BufferedImage.TYPE_INT_ARGB);
                var g = image.createGraphics();
                try { popup.getContentPane().printAll(g); } finally { g.dispose(); }
                ImageIO.write(image, "png", folder.resolve(name + ".png").toFile());
                return popup;
            });
            if (offer != null) return offer;
            Thread.sleep(25);
        }
        return fail("Expected " + name);
    }
    private static java.awt.Component find(java.awt.Container root, String name) {
        for (var child : root.getComponents()) {
            if (name.equals(child.getName())) return child;
            if (child instanceof java.awt.Container nested) {
                var result = find(nested, name);
                if (result != null) return result;
            }
        }
        return null;
    }
    static void answer(JWindow window, boolean yes) throws Exception {
        edt(() -> {
            assertTrue(window.isShowing());
            ((JButton) find(window, yes ? "report-confirm" : "report-skip")).doClick(0);
            return null;
        });
        edt(() -> { assertFalse(window.isShowing()); return null; });
    }
    private static ResetFeed.Notice notice(String id, Instant at) { return new ResetFeed.Notice(id, ResetFeed.Kind.RESET, at, "合成重置公告，仅用于离线界面回归。", URI.create("https://x.com/thsottiaux/status/" + id)); }
    private static Parent root(WorkbenchWindow window) { return ((JFXPanel) window.getContentPane()).getScene().getRoot(); }
    private static javafx.stage.Stage settings() { return javafx.stage.Window.getWindows().stream().filter(w -> w instanceof javafx.stage.Stage s && w.isShowing() && "GitHub 与重置".equals(s.getTitle())).map(w -> (javafx.stage.Stage) w).findFirst().orElse(null); }
    private static javafx.stage.Stage desktopBubble() { return javafx.stage.Window.getWindows().stream().filter(w -> w instanceof javafx.stage.Stage && w.isShowing() && w.getScene().lookup("#reset-watch-source") != null && w.getScene().lookup("#reset-watch-settings") == null).map(w -> (javafx.stage.Stage) w).findFirst().orElse(null); }
    private static String text(javafx.scene.Node node) { StringBuilder result = new StringBuilder(); if (node instanceof Labeled label) result.append(label.getText()); if (node instanceof Parent parent) for (var child : parent.getChildrenUnmodifiable()) result.append(text(child)); return result.toString(); }
    private static void capture(Parent root, String name) throws Exception { root.applyCss(); root.layout(); Path folder = Path.of("target/reset-watch"); Files.createDirectories(folder); ImageIO.write(SwingFXUtils.fromFXImage(root.snapshot(null, null), null), "png", folder.resolve(name + ".png").toFile()); }
    private static <T> T fx(Callable<T> action) throws Exception { var task = new FutureTask<>(action); Platform.runLater(task); return task.get(12, TimeUnit.SECONDS); }
    private static <T> T edt(Callable<T> action) throws Exception { var task = new FutureTask<>(action); SwingUtilities.invokeAndWait(task); return task.get(); }
    private static void await(Callable<Boolean> condition) throws Exception { long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(12); while (System.nanoTime() < end) { if (fx(condition)) return; Thread.sleep(30); } assertTrue(fx(condition)); }
}
