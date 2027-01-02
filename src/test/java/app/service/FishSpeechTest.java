package app.service;

import app.voice.FishAudioClient;
import app.voice.FishAudioConfig;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** The network tail and the virtual sound card are controlled independently. No live Fish or hardware. */
class FishSpeechTest {
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final CountDownLatch release = new CountDownLatch(1);
    private final CountDownLatch ended = new CountDownLatch(1);
    private final AtomicInteger requests = new AtomicInteger();
    private final List<String> bodies = new CopyOnWriteArrayList<>();
    private final List<String> models = new CopyOnWriteArrayList<>();
    private final Player player = new Player();
    private final byte[] samples = new byte[44_100];
    private boolean omitFinalByte;
    private HttpServer server;

    private FishAudioConfig start(boolean streaming) throws IOException {
        for (int i = 0; i < samples.length; i++) samples[i] = (byte) (i * 7);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(workers);
        server.createContext("/v1/tts", exchange -> {
            int index = requests.incrementAndGet();
            try (exchange) {
                String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                bodies.add(request);
                models.add(exchange.getRequestHeaders().getFirst("model"));
                boolean pcm = request.contains("\"format\":\"pcm\"");
                exchange.getResponseHeaders().set("Content-Type", pcm ? "audio/pcm" : "audio/wav");
                exchange.sendResponseHeaders(200, 0);
                var stream = exchange.getResponseBody();
                if (!pcm) {
                    try (var input = new AudioInputStream(new ByteArrayInputStream(samples),
                            new AudioFormat(44_100, 16, 1, true, false), samples.length / 2)) {
                        AudioSystem.write(input, AudioFileFormat.Type.WAVE, stream);
                    }
                } else if (index == 1) {
                    // Split inside a sample and withhold the rest until the test observes playback.
                    stream.write(samples, 0, 26_001);
                    stream.flush();
                    try { release.await(10, TimeUnit.SECONDS); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    stream.write(samples, 26_001, samples.length - 26_001 - (omitFinalByte ? 1 : 0));
                } else stream.write(new byte[]{ 4, 0, 7, 0 });
            } finally {
                if (index == 1) ended.countDown();
            }
        });
        server.start();
        var p = new Properties();
        p.setProperty("fish.baseUrl", "http://127.0.0.1:" + server.getAddress().getPort());
        p.setProperty("fish.apiKey", "fake-test-token");
        if (!streaming) p.setProperty("fish.streaming", "false");
        return FishAudioConfig.fromProperties(p);
    }

    @AfterEach void shutdown() {
        release.countDown();
        player.stop();
        if (server != null) server.stop(0);
        workers.shutdownNow();
    }

    @Test void deviceStartsBeforeNetworkEofWithOneContinuousUnchangedVoice() throws Exception {
        var config = start(true);
        var timing = new CopyOnWriteArrayList<SpeechTiming.Sample>();
        var service = SpeechService.forHostedVoice(new FishAudioClient(config), player,
                SpeechTiming.configured("true", System::nanoTime, timing::add));
        var result = service.speak("找到它啦？在杯垫下。", config.getVoiceProfile());
        var device = player.devices.getFirst();
        assertTrue(device.started.await(4, TimeUnit.SECONDS), "waited for EOF before starting the line");
        assertEquals(1, ended.getCount());
        assertFalse(result.isDone());
        assertEquals(0, device.drains);
        assertTrue(timing.isEmpty());
        release.countDown();
        result.get(4, TimeUnit.SECONDS);
        assertEquals(1, requests.get());
        assertEquals(List.of("s3-pro-free"), models);
        assertEquals(List.of("{\"text\":\"找到它啦？在杯垫下。\",\"reference_id\":\""
                + FishAudioConfig.DEFAULT_REFERENCE_ID + "\",\"format\":\"pcm\",\"sample_rate\":44100,"
                + "\"latency\":\"balanced\",\"temperature\":0.7,\"top_p\":0.7,\"prosody\":{\"speed\":1.0}}"), bodies);
        assertEquals(0, player.files.size());
        assertEquals(1, player.devices.size());
        assertEquals(1, device.opens);
        assertEquals(1, device.starts);
        assertEquals(1, device.drains);
        assertTrue(device.format.matches(new AudioFormat(44100, 16, 1, true, false)));
        assertArrayEquals(samples, device.bytes.toByteArray());
        assertEquals(1, timing.size());
        var event = timing.getFirst();
        assertEquals(SpeechTiming.Outcome.DONE, event.result());
        assertTrue(event.requestMs() >= 0 && event.requestMs() <= event.firstAudioMs());
        assertTrue(event.firstAudioMs() <= event.firstPlayMs() && event.firstPlayMs() <= event.downloadEndMs());
        System.out.println("SYNTHETIC_FISH " + event.line());
    }

    @Test void replacementClosesFirstLineAndLateTailCannotReachNextReply() throws Exception {
        var config = start(true);
        var service = SpeechService.forHostedVoice(new FishAudioClient(config), player);
        var first = service.speak("第一句。", config.getVoiceProfile());
        var old = player.devices.getFirst();
        assertTrue(old.started.await(4, TimeUnit.SECONDS));
        service.speak("下一句。", config.getVoiceProfile()).get(4, TimeUnit.SECONDS);
        assertTrue(first.isCompletedExceptionally());
        assertFalse(old.open.get());
        assertEquals(1, old.flushes);
        int before = old.bytes.size();
        release.countDown();
        assertTrue(ended.await(4, TimeUnit.SECONDS));
        assertEquals(before, old.bytes.size());
        assertArrayEquals(new byte[]{4, 0, 7, 0}, player.devices.getLast().bytes.toByteArray());
        assertEquals(2, requests.get());
    }

    @Test void incompleteLastSampleStopsPlaybackWithoutDrainingOrReplaying() throws Exception {
        omitFinalByte = true;
        var config = start(true);
        var service = SpeechService.forHostedVoice(new FishAudioClient(config), player);
        var result = service.speak("中断。", config.getVoiceProfile());
        var device = player.devices.getFirst();
        assertTrue(device.started.await(4, TimeUnit.SECONDS));
        release.countDown();
        assertThrows(ExecutionException.class, () -> result.get(4, TimeUnit.SECONDS));
        assertEquals(1, requests.get());
        assertFalse(device.open.get());
        assertEquals(1, device.flushes);
        assertEquals(0, device.drains);
        assertTrue(player.files.isEmpty());
    }

    @Test void muteStopsTheStreamAndSuppressesFurtherRequests() throws Exception {
        var config = start(true);
        var warnings = new CopyOnWriteArrayList<String>();
        var controller = ChatSpeechController.fromFishConfig(config, new FishAudioClient(config), player, warnings::add);
        var reply = controller.speakFullTextAsync("测试。");
        var old = player.devices.getFirst();
        assertTrue(old.started.await(4, TimeUnit.SECONDS));
        controller.setMuted(true);
        assertFalse(old.open.get());
        assertTrue(reply.isCompletedExceptionally());
        controller.speakFullTextAsync("静音。").get(1, TimeUnit.SECONDS);
        release.countDown();
        assertTrue(ended.await(4, TimeUnit.SECONDS));
        assertEquals(1, requests.get());
        assertTrue(warnings.isEmpty());
    }

    @Test void panelReportsOnlyTheAuthorizedReplyBeforeTheNetworkFinishesAndOnMute() throws Exception {
        var config = start(true);
        var history = new SpeechDiagnostics(System::nanoTime);
        history.enable(true);
        var answer = new app.chat.model.AssistantReply("合成对照消息", "合成朗读", app.voice.model.SpeechEmotion.NEUTRAL);
        try (var controller = ChatSpeechController.fromFishConfig(config, new FishAudioClient(config), player,
                warning -> fail("unexpected warning"))) {
            var session = controller.createSession();
            var first = new ChatSpeechTiming(false, System::nanoTime, s -> fail(), history.begin());
            var before = session.beginReply(first);
            var latest = new ChatSpeechTiming(false, System::nanoTime, s -> fail(), history.begin());
            var current = session.beginReply(latest);
            first.replyReady();
            before.accept(answer);
            latest.firstText();
            latest.replyReady();
            current.accept(answer);
            assertTrue(player.devices.getFirst().started.await(4, TimeUnit.SECONDS));
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (history.samples().getFirst().play() < 0 && System.nanoTime() < until) Thread.sleep(5);
            var live = history.samples().getFirst();
            assertEquals(SpeechDiagnostics.State.PLAYING, live.state());
            assertEquals(SpeechDiagnostics.State.TEXT, history.samples().getLast().state());
            assertTrue(live.requestWait() >= 0 && live.playbackWait() >= 0 && live.pcm());
            assertEquals(1, ended.getCount());
            controller.setMuted(true);
            release.countDown();
            assertTrue(ended.await(4, TimeUnit.SECONDS));
            assertEquals(SpeechDiagnostics.State.STOPPED, history.samples().getFirst().state());
            assertEquals(1, requests.get());
            assertFalse(history.samples().toString().contains("合成"));
            System.out.println("SYNTHETIC_FISH_LAMBDA " + history.samples().getFirst());
        }
    }

    @Test void manualComparisonKeepsTheNormalWavPath() throws Exception {
        var config = start(false);
        var log = new CopyOnWriteArrayList<SpeechTiming.Sample>();
        var clock = new java.util.concurrent.atomic.AtomicLong();
        player.onFile = () -> clock.addAndGet(700);
        var service = SpeechService.forHostedVoice(new FishAudioClient(config), player,
                SpeechTiming.configured("true", () -> TimeUnit.MILLISECONDS.toNanos(clock.get()), log::add));
        service.speak("原来的读法。", config.getVoiceProfile()).get(4, TimeUnit.SECONDS);
        assertEquals(700, log.getFirst().totalMs());
        assertEquals(0, log.getFirst().downloadEndMs(), "file player startup counted as network wait");
        assertEquals(1, requests.get());
        assertTrue(bodies.getFirst().contains("\"format\":\"wav\",\"sample_rate\":44100,\"latency\":\"normal\""));
        assertTrue(player.devices.isEmpty());
        assertEquals(1, player.files.size());
        assertFalse(Files.exists(player.files.getFirst()));
    }

    private static final class Player implements VoiceAudioPlayer {
        final List<PcmAudioStreamTest.FakeLine> devices = new CopyOnWriteArrayList<>();
        final List<Path> files = new CopyOnWriteArrayList<>();
        Runnable onFile = () -> {};
        volatile PcmAudioStream current;

        @Override public VoiceAudioStream openStream(Events events) {
            var device = new PcmAudioStreamTest.FakeLine();
            devices.add(device);
            return current = new PcmAudioStream(format -> device.line, events);
        }

        @Override public void play(Path path) { fail("use playAndWait"); }
        @Override public CompletableFuture<Void> playAndWait(Path path) {
            assertTrue(Files.isRegularFile(path));
            onFile.run();
            files.add(path);
            return CompletableFuture.completedFuture(null);
        }
        @Override public void stop() { if (current != null) current.cancel(); }
    }
}
