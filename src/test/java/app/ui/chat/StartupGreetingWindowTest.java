package app.ui.chat;

import app.githubbrief.GitHubBrief;
import app.githubbrief.GitHubFeed.*;
import app.service.AssistantSpeechService;
import app.service.ChatSpeechController;
import app.ui.PetWindow;
import app.reminder.CourseReminderType;
import app.reminder.EventReminder;
import app.reminder.EventReminderEntry;
import app.reminder.EventReminderRepository;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import app.voice.VoiceProfileRegistry;
import app.voice.model.SpeechEmotion;
import app.voice.model.VoiceProfile;
import app.weather.WeatherGreetingService;
import app.weather.WeatherSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Map;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import static app.ui.chat.ChatWindowLifecycleTest.swing;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named="closure.nativeGreetingTest", matches="true")
class StartupGreetingWindowTest {
    @Test void realPetSpeaksOneTimedGreetingAndHonorsMuteWarmupFailureAndDisposal() throws Exception {
        List<String> spoken = new CopyOnWriteArrayList<>();
        var warmup = new CompletableFuture<Void>();
        var profiles = new VoiceProfileRegistry(Map.of(SpeechEmotion.NEUTRAL,
                new VoiceProfile("synthetic", Path.of("unused.wav"), "示例", "zh")), message -> {}, true);
        ChatSpeechController speech = new ChatSpeechController(new AssistantSpeechService() {
            public CompletableFuture<Void> warmUp(VoiceProfile profile) { return warmup; }
            public CompletableFuture<Void> speak(String text, VoiceProfile profile) { spoken.add(text); return CompletableFuture.completedFuture(null); }
            public void stop() { }
        }, profiles, true, message -> {});
        var weather = new CompletableFuture<WeatherSnapshot>();
        var greeting = new WeatherGreetingService(() -> weather,
                Clock.fixed(Instant.parse("2026-11-28T00:30:00Z"), ZoneId.of("Asia/Shanghai"))).startupGreeting();
        PetWindow pet = swing(() -> {
            PetWindow owner = PetWindow.startupSmokeWindow();
            set(owner, "speechController", speech); set(owner, "startupWeatherGreetingFuture", greeting);
            owner.setVisible(true); begin(owner); return owner;
        });
        try {
            assertTrue(spoken.isEmpty());
            weather.complete(new WeatherSnapshot("Canberra", 18, 18, 3, 5, 23, 12, 3, 5, 0));
            assertTrue(spoken.isEmpty());
            warmup.completeExceptionally(new IllegalStateException("Synthetic readiness failure"));
            await(() -> spoken.size() == 1);
            assertTrue(spoken.getFirst().contains("早上好")); assertTrue(spoken.getFirst().contains("12到23度"));
            assertFalse(spoken.getFirst().contains("Canberra"));
            swing(() -> { begin(pet); return null; }); swing(() -> null);
            assertEquals(1, spoken.size());
            assertNull(field(pet, "workbenchWindow"));
        } finally { swing(() -> { pet.dispose(); return null; }); speech.close(); }

        var late = new CompletableFuture<String>();
        var muted = new ChatSpeechController(new AssistantSpeechService() {
            public CompletableFuture<Void> speak(String text, VoiceProfile profile) { spoken.add(text); return CompletableFuture.completedFuture(null); }
            public void stop() { }
        }, profiles, false, message -> {});
        PetWindow quiet = swing(() -> {
            PetWindow owner = PetWindow.startupSmokeWindow();
            set(owner, "speechController", muted); set(owner, "startupWeatherGreetingFuture", CompletableFuture.completedFuture("晚上好，博士！天气还没查到，先不乱报。早点休息呀。"));
            owner.setVisible(true); begin(owner); return owner;
        });
        swing(() -> null); assertEquals(1, spoken.size());
        awaitBubble(quiet, "晚上好，博士！天气还没查到，先不乱报。早点休息呀。");
        assertTrue(bubbleVisible(quiet), "Muted greeting must stay readable");
        awaitHidden(quiet, 8000);
        swing(() -> { set(quiet, "startupWeatherGreetingFuture", late); muted.setAutoSpeakEnabled(true); begin(quiet); quiet.dispose(); return null; });
        late.complete("关闭后不得朗读。"); swing(() -> null); assertEquals(1, spoken.size()); muted.close();
        System.out.println("CLOSURE_STARTUP_GREETING_NATIVE_PASS oneGreeting=true time=true localWeather=true noPlace=true warmupFailure=true mute=true disposed=true petOnly=true");
    }
    @org.junit.jupiter.api.io.TempDir Path temp;
    private static ChatSpeechController recordingSpeech(List<String> spoken) {
        var profiles = new VoiceProfileRegistry(Map.of(SpeechEmotion.NEUTRAL,
                new VoiceProfile("synthetic",Path.of("unused.wav"),"样例","zh")),message -> {},true);
        return new ChatSpeechController(new AssistantSpeechService() {
            public CompletableFuture<Void> speak(String text, VoiceProfile profile) {
                spoken.add(text);
                return CompletableFuture.completedFuture(null);
            }
            public void stop() { }
        },profiles,true,message -> {});
    }

    @Test void actualRegistrationAndSimulatedSleepPreserveFocusAndHoldSchedulesForExplicitReading() throws Exception {
        var spoken = new CopyOnWriteArrayList<String>();
        var speech = recordingSpeech(spoken);
        var course = PetWindow.class.getDeclaredMethod("showCourseScheduleReminder",
                CourseReminderType.class, String.class, Instant.class);
        var event = PetWindow.class.getDeclaredMethod("showEventReminder", EventReminderEntry.class);
        var rest = PetWindow.class.getDeclaredMethod("showWorkBreakReminder", String.class);
        course.setAccessible(true);
        event.setAccessible(true);
        rest.setAccessible(true);
        var repo = new EventReminderRepository(temp.resolve("wake-events.csv"));
        var due = java.time.LocalDateTime.now().minusMinutes(3).withSecond(0).withNano(0);
        var missed = new EventReminderEntry("暂离中", due, "记得查收。");
        var later = new EventReminderEntry("之后", due.plusHours(2), "还有时间。");
        repo.save(List.of(missed, later));
        var pet = swing(() -> {
            var owner = PetWindow.startupSmokeWindow(() -> { throw new AssertionError("No workbench"); });
            set(owner, "speechController", speech);
            set(owner, "eventReminderRepository", repo);
            set(owner, "eventReminder", new EventReminder(List.of(missed, later), entry -> {
                try { event.invoke(owner, entry); }
                catch (ReflectiveOperationException e) { throw new AssertionError(e); }
            }));
            owner.setVisible(true);
            return owner;
        });
        var monitor = (app.ui.reminder.AwayMonitor)field(pet, "awayMonitor");
        var held = (app.reminder.AwayReminders)field(pet, "awayReminders");
        try {
            var menu = (JMenu)field(pet, "quietMenu");
            var mute = (JMenuItem)field(pet, "muteItem");
            var quiet = (app.reminder.QuietHours)field(pet, "quiet");
            var character = (app.character.CharacterController)field(pet, "characterController");
            var events = (EventReminder)field(pet, "eventReminder");
            boolean enabled = swing(() -> {
                assertFalse(monitor.enabled());
                assertFalse(named(menu, "pet-quiet-sense").isSelected());
                pick(menu, "pet-quiet-sense");
                assertEquals(monitor.enabled(), named(menu, "pet-quiet-sense").isSelected());
                if (!monitor.enabled()) {
                    assertFalse(named(menu, "pet-quiet-sense").isEnabled());
                    assertFalse(quiet.active());
                }
                return monitor.enabled();
            });
            if (!enabled) {
                assertFalse(System.getProperty("os.name").startsWith("Mac"), "macOS should support AWT presence");
                return;
            }
            var screen = (java.awt.desktop.ScreenSleepListener)field(monitor, "listener");
            var session = (java.awt.desktop.UserSessionListener)screen;
            swing(() -> {
                pick(menu, "pet-quiet-25");
                pick(menu, "pet-quiet-deadline-normal");
                pick(menu, "pet-quiet-course-skip");
                var settings = quiet.settings();
                screen.screenAboutToSleep(null);
                session.userSessionDeactivated(null);
                set(pet, "leftAt", Instant.now().minusSeconds(400));
                assertTrue(quiet.away());
                assertEquals(app.character.CharacterState.SLEEPING, character.state());
                course.invoke(pet, CourseReminderType.CLASS, "跳过的课。", Instant.now());
                course.invoke(pet, CourseReminderType.DEADLINE, "更新报告。", Instant.now());
                rest.invoke(pet, "不应补发。");
                assertEquals(1, held.size());
                assertFalse(named(menu, "pet-quiet-read").isEnabled());
                screen.screenAwoke(null);
                assertTrue(quiet.away());
                session.userSessionActivated(null);
                session.userSessionActivated(null);
                assertEquals(app.character.CharacterState.IDLE, character.state());
                assertFalse(quiet.away());
                assertTrue(quiet.active());
                assertEquals(settings, quiet.settings());
                assertFalse(mute.isSelected());
                assertEquals(2, held.size());
                assertTrue(named(menu, "pet-quiet-read").isEnabled());
                assertNull(field(pet, "speechBubbleWindow"));
                return null;
            });
            await(() -> events.entries().equals(List.of(later)));
            assertEquals(List.of(later), repo.load());
            assertTrue(spoken.isEmpty());
            swing(() -> { pick(menu, "pet-quiet-read"); return null; });
            awaitBubble(pet, "暂离期间收到  ·  记得查收。");
            swing(() -> {
                assertEquals(1, held.size());
                pick(menu, "pet-quiet-read");
                assertTrue(named(menu, "pet-quiet-clear").isVisible());
                return null;
            });
            awaitBubble(pet, "暂离期间收到  ·  更新报告。");
            swing(() -> {
                pick(menu, "pet-quiet-clear");
                assertFalse(named(menu, "pet-quiet-read").isEnabled());
                mute.doClick(0);
                screen.screenAboutToSleep(null);
                course.invoke(pet, CourseReminderType.DEADLINE, "清空测试。", Instant.now());
                assertEquals(1, held.size());
                pick(menu, "pet-quiet-sense");
                assertFalse(quiet.away());
                assertFalse(monitor.enabled());
                assertTrue(quiet.active());
                screen.screenAboutToSleep(null);
                assertFalse(quiet.away());
                assertTrue(mute.isSelected());
                pick(menu, "pet-quiet-clear");
                assertEquals(0, held.size());
                pick(menu, "pet-quiet-resume");
                assertFalse(quiet.everydayAllowed());
                pick(menu, "pet-quiet-sense");
                ((java.awt.desktop.SystemSleepListener)field(monitor, "listener")).systemAboutToSleep(null);
                course.invoke(pet, CourseReminderType.DEADLINE, "退出测试。", Instant.now());
                assertEquals(1, held.size());
                return null;
            });
            awaitHidden(pet, 2000);
            assertTrue(spoken.isEmpty());
        } finally {
            swing(() -> { pet.dispose(); return null; });
            speech.close();
        }
        assertFalse(monitor.enabled());
        assertEquals(0, held.size());
    }

    @Test void quietSkipsLateGreetingsAndBreaksButUsesTheSelectedSchedulePriorities() throws Exception {
        var spoken = new CopyOnWriteArrayList<String>();
        var speech = recordingSpeech(spoken);
        var late = new CompletableFuture<String>();
        var course = PetWindow.class.getDeclaredMethod("showCourseScheduleReminder",CourseReminderType.class,String.class,Instant.class);
        var rest = PetWindow.class.getDeclaredMethod("showWorkBreakReminder",String.class);
        var event = PetWindow.class.getDeclaredMethod("showEventReminder",EventReminderEntry.class);
        course.setAccessible(true);
        rest.setAccessible(true);
        event.setAccessible(true);
        var repo = new EventReminderRepository(temp.resolve("test-events.csv"));
        var at = java.time.LocalDateTime.of(2099,10,10,9,30);
        var first = new EventReminderEntry("临时事项一",at,"第一条不应出现。");
        var second = new EventReminderEntry("临时事项二",at,"第二条不应出现。");
        var later = new EventReminderEntry("后续",at.plusMinutes(30),"还没到时间。");
        var saved = List.of(first,second,later);
        repo.save(saved);
        var events = new EventReminder(saved,entry -> fail("This test drives due callbacks explicitly"));
        var pet = swing(() -> {
            var owner = PetWindow.startupSmokeWindow(() -> { throw new AssertionError("No workbench"); });
            set(owner,"speechController",speech);
            set(owner,"startupWeatherGreetingFuture",late);
            set(owner,"eventReminderRepository",repo);
            set(owner,"eventReminder",events);
            owner.setVisible(true);
            begin(owner);
            return owner;
        });
        try {
            var menu = (JMenu)field(pet,"quietMenu");
            swing(() -> {
                pick(menu,"pet-quiet-manual");
                assertTrue(((CompletableFuture<?>)field(pet,"startupWeatherGreetingFuture")).isDone(),
                        "Manual requests must not wait on obsolete weather");
                pick(menu,"pet-quiet-deadline-normal");
                pick(menu,"pet-quiet-event-skip");
                assertTrue(named(menu,"pet-quiet-course-text").isSelected());
                assertTrue(named(menu,"pet-quiet-deadline-normal").isSelected());
                assertTrue(named(menu,"pet-quiet-event-skip").isSelected());
                rest.invoke(pet,"别在开会时打扰。");
                event.invoke(pet,first);
                event.invoke(pet,second);
                return null;
            });
            await(() -> events.entries().equals(List.of(later)));
            assertEquals(List.of(later),repo.load());
            assertNull(field(pet,"speechBubbleWindow"));
            assertTrue(spoken.isEmpty());
            swing(() -> { course.invoke(pet,CourseReminderType.CLASS,"课堂提醒。",Instant.now()); return null; });
            awaitBubble(pet,"课堂提醒。");
            assertTrue(spoken.isEmpty());
            swing(() -> { course.invoke(pet,CourseReminderType.DEADLINE,"截止提醒。",Instant.now()); return null; });
            awaitBubble(pet,"截止提醒。");
            assertEquals(List.of("截止提醒。"),spoken);
            swing(() -> {
                ((JMenuItem)field(pet,"muteItem")).doClick(0);
                course.invoke(pet,CourseReminderType.DEADLINE,"静音时限。",Instant.now());
                return null;
            });
            awaitBubble(pet,"静音时限。");
            assertEquals(1,spoken.size());
            swing(() -> {
                ((JMenuItem)field(pet,"muteItem")).doClick(0);
                pick(menu,"pet-quiet-resume");
                rest.invoke(pet,"刚恢复先别打扰。");
                late.complete("已经过期的早安。");
                return null;
            });
            swing(() -> null);
            assertEquals("静音时限。",bubbleText(pet));
            assertEquals(1,spoken.size());
            swing(() -> { course.invoke(pet,CourseReminderType.CLASS,"正常的日程。",Instant.now()); return null; });
            awaitBubble(pet,"正常的日程。");
            assertEquals(List.of("截止提醒。","正常的日程。"),spoken);
            swing(() -> { pick(menu,"pet-quiet-25"); return null; });
            awaitHidden(pet,2000);
        } finally {
            swing(() -> { pet.dispose(); return null; });
            speech.close();
        }
    }

    private static void pick(JMenu menu, String name) {
        var item = named(menu,name);
        assertNotNull(item,name);
        item.doClick(0);
    }
    private static JMenuItem named(JMenu menu, String name) {
        for (var child : menu.getMenuComponents()) {
            if (child instanceof JMenuItem item && name.equals(item.getName())) return item;
            if (child instanceof JMenu sub) {
                JMenuItem found = named(sub,name);
                if (found != null) return found;
            }
        }
        return null;
    }

    @Test void hostedResetWaitsForActualGreetingCompletionAndThenThreeSeconds() throws Exception {
        var spoken = new CopyOnWriteArrayList<String>();
        var warmup = new CompletableFuture<Void>(); var weather = new CompletableFuture<String>(); var audio = new CompletableFuture<Void>();
        var announcement = new CompletableFuture<Void>(); var newsAudio = new CompletableFuture<Void>();
        var stops = new java.util.concurrent.atomic.AtomicInteger();
        var profiles = new VoiceProfileRegistry(Map.of(SpeechEmotion.NEUTRAL,
                new VoiceProfile("synthetic", temp.resolve("unused.wav"), "合成", "zh")), message -> {}, true);
        var constructor = ChatSpeechController.class.getDeclaredConstructor(AssistantSpeechService.class, VoiceProfileRegistry.class, boolean.class,
                java.util.function.Consumer.class, boolean.class, boolean.class); constructor.setAccessible(true);
        var speech = constructor.newInstance(new AssistantSpeechService() {
            public CompletableFuture<Void> warmUp(VoiceProfile profile) { return warmup; }
            public CompletableFuture<Void> speak(String text, VoiceProfile profile) { spoken.add(text); return text.startsWith("早上好") ? audio : text.contains("GitHub") ? newsAudio : announcement; }
            public void stop() { stops.incrementAndGet(); }
        }, profiles, true, (java.util.function.Consumer<String>) message -> {}, false, true);
        Instant now = Instant.now();
        var notice = new app.resetwatch.ResetFeed.Notice("10001", app.resetwatch.ResetFeed.Kind.PREVIEW, now,
                "合成原文，不应整段朗读。", java.net.URI.create("https://x.com/thsottiaux/status/10001"), now.plusSeconds(86400));
        var watch = new app.resetwatch.ResetWatch(temp.resolve("watch.properties"),
                () -> new app.resetwatch.ResetFeed.Snapshot(Instant.now(), List.of(notice)), Clock.systemUTC());
        var githubReady = new CompletableFuture<Void>();
        var edition = new Edition(Origin.TRENDING, List.of(new Project("org/Atom", "A CLI to convert PDF to Markdown", "Java", 150),
                new Project("org/Bee", "CLI", "Go", 59), new Project("org/Cloud", "Game", "Rust", 301)));
        var brief = new GitHubBrief(temp.resolve("news.properties"), () -> {
            githubReady.join();
            return edition;
        }, Clock.systemDefaultZone());
        PetWindow pet = swing(() -> {
            var owner = PetWindow.startupSmokeWindow(); set(owner, "speechController", speech);
            set(owner, "startupWeatherGreetingFuture", weather); owner.setVisible(true); begin(owner);
            set(owner, "resetWatch", watch); var init = PetWindow.class.getDeclaredMethod("initResetWatch", GitHubBrief.class); init.setAccessible(true); init.invoke(owner, brief); return owner;
        });
        try {
            await(() -> watch.status().checkedAt() != null); assertTrue(spoken.isEmpty());
            weather.complete("早上好，博士！今天晴天，出门带件外套。"); swing(() -> null); assertTrue(spoken.isEmpty());
            warmup.complete(null); await(() -> spoken.size() == 1); assertTrue(spoken.getFirst().startsWith("早上好"));
            Thread.sleep(120); swing(() -> null); assertEquals(1, spoken.size()); assertFalse(audio.isDone());
            awaitBubble(pet, spoken.getFirst());
            assertTrue(bubbleVisible(pet));
            captureBubble(pet, "startup-greeting");
            int before = stops.get(); long finished = System.nanoTime(); audio.complete(null);
            awaitHidden(pet, 1800);
            assertEquals(1, spoken.size()); assertEquals(before, stops.get());
            var resetOffer = ResetWatchWindowTest.awaitOffer("tibo-offer");
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - finished) >= 2900);
            assertEquals(1, spoken.size()); assertFalse(bubbleVisible(pet));
            assertTrue(brief.status().busy());
            githubReady.complete(null);
            await(() -> brief.status().queued());
            assertEquals(1, spoken.size());
            ResetWatchWindowTest.answer(resetOffer, true);
            await(() -> spoken.size() == 2);
            assertTrue(spoken.getLast().contains("Tibo 预计最晚")); assertTrue(spoken.getLast().length() < 40); assertFalse(spoken.getLast().contains(notice.summary()));
            awaitBubble(pet, spoken.getLast());
            assertTrue(bubbleVisible(pet));
            captureBubble(pet, "startup-reset");
            await(() -> brief.status().queued()); assertEquals(2, spoken.size());
            assertNull(brief.status().delivered());
            announcement.complete(null);
            var newsOffer = ResetWatchWindowTest.awaitOffer("github-offer");
            assertEquals(2, spoken.size());
            assertNull(brief.status().delivered());
            ResetWatchWindowTest.answer(newsOffer, true);
            await(() -> spoken.size() == 3);
            assertEquals(edition.introduction().orElseThrow().speech(), spoken.getLast());
            assertTrue(spoken.getLast().contains("PDF 转成 Markdown"));
            assertFalse(spoken.getLast().contains("150")); assertNull(brief.status().delivered());
            awaitBubble(pet, spoken.getLast());
            assertTrue(bubbleVisible(pet)); captureBubble(pet, "startup-github");
            newsAudio.complete(null);
            await(() -> brief.status().delivered() != null);
            assertEquals(3, spoken.size());
            System.out.println("CLOSURE_GITHUB_ORDER_PASS weather=true reset=true github=true receiptAfterPlayback=true");
            awaitHidden(pet, 1800);
            System.out.println("CLOSURE_DESKTOP_CAPTIONS_PASS greetingHidden=true resetHidden=true");
            System.out.println("CLOSURE_GREETING_RESET_ORDER_PASS hosted=true realGreetingCompletion=true threeSecondGap=true greetingTextFirst=true conciseDate=true oneReset=true");
        } finally { githubReady.complete(null); swing(() -> { pet.dispose(); return null; }); brief.close(); watch.close(); speech.close(); }
    }
    private static boolean bubbleVisible(PetWindow pet) throws Exception {
        return ChatWindowLifecycleTest.fx(() -> {
            Object bubble = field(pet, "speechBubbleWindow");
            return bubble != null && field(bubble, "stage") instanceof javafx.stage.Stage stage && stage.isShowing();
        });
    }
    private static void awaitHidden(PetWindow pet, int limitMillis) throws Exception {
        long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(limitMillis);
        while (bubbleVisible(pet) && System.nanoTime() < until) Thread.sleep(20);
        assertFalse(bubbleVisible(pet), "Caption outlived its playback or reading interval");
    }
    private static String bubbleText(PetWindow pet) throws Exception {
        return ChatWindowLifecycleTest.fx(() -> {
            Object bubble = field(pet, "speechBubbleWindow"); if (bubble == null) return "";
            var label = (javafx.scene.control.Label) field(bubble, "speechLabel"); return label == null ? "" : label.getText();
        });
    }
    private static void awaitBubble(PetWindow pet, String expected) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(6); String actual = "";
        while (System.nanoTime() < until) {
            actual = bubbleText(pet); if (expected.equals(actual)) return; Thread.sleep(20);
        }
        captureBubble(pet, "greeting-failed-text"); assertEquals(expected, actual, "Actual greeting bubble must match speech");
    }
    private static void captureBubble(PetWindow pet, String name) throws Exception {
        ChatWindowLifecycleTest.fx(() -> {
            var stage = (javafx.stage.Stage) field(field(pet, "speechBubbleWindow"), "stage");
            Path folder = Path.of("target/reset-watch"); java.nio.file.Files.createDirectories(folder);
            javax.imageio.ImageIO.write(javafx.embed.swing.SwingFXUtils.fromFXImage(stage.getScene().getRoot().snapshot(null, null), null), "png", folder.resolve(name + ".png").toFile());
            return null;
        });
    }
    private static void begin(PetWindow pet) throws Exception { var method = PetWindow.class.getDeclaredMethod("showStartupWeatherGreetingAfterSpeechReady"); method.setAccessible(true); method.invoke(pet); }
    private static void set(Object owner, String name, Object value) throws Exception { var f = PetWindow.class.getDeclaredField(name); f.setAccessible(true); f.set(owner, value); }
    private static Object field(Object owner, String name) throws Exception { var f = owner.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(owner); }
    private static void await(java.util.function.BooleanSupplier condition) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        while (!condition.getAsBoolean() && System.nanoTime() < until) Thread.sleep(20);
        assertTrue(condition.getAsBoolean());
    }
}
