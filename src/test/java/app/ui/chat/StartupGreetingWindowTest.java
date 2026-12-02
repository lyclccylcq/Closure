package app.ui.chat;

import app.service.AssistantSpeechService;
import app.service.ChatSpeechController;
import app.ui.PetWindow;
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
        swing(() -> { set(quiet, "startupWeatherGreetingFuture", late); muted.setAutoSpeakEnabled(true); begin(quiet); quiet.dispose(); return null; });
        late.complete("关闭后不得朗读。"); swing(() -> null); assertEquals(1, spoken.size()); muted.close();
        System.out.println("CLOSURE_STARTUP_GREETING_NATIVE_PASS oneGreeting=true time=true localWeather=true noPlace=true warmupFailure=true mute=true disposed=true petOnly=true");
    }
    @org.junit.jupiter.api.io.TempDir Path temp;
    @Test void hostedResetWaitsForActualGreetingCompletionAndThenThreeSeconds() throws Exception {
        var spoken = new CopyOnWriteArrayList<String>();
        var warmup = new CompletableFuture<Void>(); var weather = new CompletableFuture<String>(); var audio = new CompletableFuture<Void>();
        var stops = new java.util.concurrent.atomic.AtomicInteger();
        var profiles = new VoiceProfileRegistry(Map.of(SpeechEmotion.NEUTRAL,
                new VoiceProfile("synthetic", temp.resolve("unused.wav"), "合成", "zh")), message -> {}, true);
        var constructor = ChatSpeechController.class.getDeclaredConstructor(AssistantSpeechService.class, VoiceProfileRegistry.class, boolean.class,
                java.util.function.Consumer.class, boolean.class, boolean.class); constructor.setAccessible(true);
        var speech = constructor.newInstance(new AssistantSpeechService() {
            public CompletableFuture<Void> warmUp(VoiceProfile profile) { return warmup; }
            public CompletableFuture<Void> speak(String text, VoiceProfile profile) { spoken.add(text); return text.startsWith("早上好") ? audio : CompletableFuture.completedFuture(null); }
            public void stop() { stops.incrementAndGet(); }
        }, profiles, true, (java.util.function.Consumer<String>) message -> {}, false, true);
        Instant now = Instant.now();
        var notice = new app.resetwatch.ResetFeed.Notice("10001", app.resetwatch.ResetFeed.Kind.PREVIEW, now,
                "合成原文，不应整段朗读。", java.net.URI.create("https://x.com/thsottiaux/status/10001"), now.plusSeconds(86400));
        var watch = new app.resetwatch.ResetWatch(temp.resolve("watch.properties"),
                () -> new app.resetwatch.ResetFeed.Snapshot(Instant.now(), List.of(notice)), Clock.systemUTC());
        PetWindow pet = swing(() -> {
            var owner = PetWindow.startupSmokeWindow(); set(owner, "speechController", speech);
            set(owner, "startupWeatherGreetingFuture", weather); owner.setVisible(true); begin(owner);
            set(owner, "resetWatch", watch); var init = PetWindow.class.getDeclaredMethod("initResetWatch"); init.setAccessible(true); init.invoke(owner); return owner;
        });
        try {
            await(() -> watch.status().checkedAt() != null); assertTrue(spoken.isEmpty());
            weather.complete("早上好，博士！今天晴天，出门带件外套。"); swing(() -> null); assertTrue(spoken.isEmpty());
            warmup.complete(null); await(() -> spoken.size() == 1); assertTrue(spoken.getFirst().startsWith("早上好"));
            Thread.sleep(120); swing(() -> null); assertEquals(1, spoken.size()); assertFalse(audio.isDone());
            await(() -> { try { return bubbleText(pet).equals(spoken.getFirst()); } catch (Exception error) { return false; } });
            captureBubble(pet, "startup-greeting");
            int before = stops.get(); long finished = System.nanoTime(); audio.complete(null);
            Thread.sleep(500); assertEquals(1, spoken.size()); assertEquals(before, stops.get());
            await(() -> spoken.size() == 2);
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - finished) >= 2900);
            assertTrue(spoken.getLast().contains("Tibo 预计最晚")); assertTrue(spoken.getLast().length() < 40); assertFalse(spoken.getLast().contains(notice.summary()));
            await(() -> { try { return bubbleText(pet).equals(spoken.getLast()); } catch (Exception error) { return false; } });
            captureBubble(pet, "startup-reset");
            System.out.println("CLOSURE_GREETING_RESET_ORDER_PASS hosted=true realGreetingCompletion=true threeSecondGap=true greetingTextFirst=true conciseDate=true oneReset=true");
        } finally { swing(() -> { pet.dispose(); return null; }); watch.close(); speech.close(); }
    }
    private static String bubbleText(PetWindow pet) throws Exception {
        return ChatWindowLifecycleTest.fx(() -> {
            Object bubble = field(pet, "speechBubbleWindow"); if (bubble == null) return "";
            var stage = (javafx.stage.Stage) field(bubble, "stage"); if (stage == null || stage.getScene() == null) return "";
            var root = stage.getScene().getRoot(); root.applyCss(); root.layout(); return text(root);
        });
    }
    private static String text(javafx.scene.Node node) {
        StringBuilder value = new StringBuilder();
        if (node instanceof javafx.scene.control.Labeled label && !"reset-watch-source".equals(node.getId())) value.append(label.getText());
        if (node instanceof javafx.scene.Parent parent) for (var child : parent.getChildrenUnmodifiable()) value.append(text(child));
        return value.toString();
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
    private static Object field(Object owner, String name) throws Exception { var f = PetWindow.class.getDeclaredField(name); f.setAccessible(true); return f.get(owner); }
    private static void await(java.util.function.BooleanSupplier condition) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        while (!condition.getAsBoolean() && System.nanoTime() < until) Thread.sleep(20);
        assertTrue(condition.getAsBoolean());
    }
}
