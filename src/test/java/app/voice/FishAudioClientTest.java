package app.voice;

import app.voice.model.FileTtsAudioResult;
import app.voice.model.TtsRequest;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.sound.sampled.AudioSystem;
import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class FishAudioClientTest {
    @TempDir Path directory;
    private HttpServer server;
    private final AtomicInteger calls = new AtomicInteger();

    @AfterEach
    void stopServer() {
        if (server != null) server.stop(0);
    }

    @Test
    void readinessAndInitializationMakeNoHttpRequests() throws Exception {
        start(exchange -> respond(exchange, 200, wav()));
        FishAudioClient client = client();
        client.checkAvailable().get(1, TimeUnit.SECONDS);
        client.initializeModels().get(1, TimeUnit.SECONDS);
        assertFalse(client.supportsStreaming());
        assertTrue(client.supportsPcmStreaming());
        assertEquals(0, calls.get());
        assertDirectoryEmpty();
    }

    @Test
    void pcmRejectsErrorsUnexpectedFormatsAndInvalidLengthsWithoutRetryOrFiles() throws Exception {
        start(exchange -> {
            exchange.getRequestBody().readAllBytes();
            int index = calls.get();
            byte[] payload = switch (index) {
                case 1, 2 -> "sensitive-provider-error".getBytes(StandardCharsets.UTF_8);
                case 3 -> wav();
                case 4 -> new byte[0];
                case 5, 6 -> new byte[5];
                default -> new byte[16];
            };
            exchange.getResponseHeaders().set("Content-Type", switch (index) {
                case 2 -> "application/json";
                case 8 -> "audio/pcm; rate=24000";
                case 9 -> "audio/pcm; channels=2";
                case 10 -> "audio/pcm; bits=8";
                default -> "audio/pcm";
            });
            long length = switch (index) {
                case 4 -> -1;
                case 6 -> 0;
                case 7 -> FishAudioClient.MAX_WAV_BYTES + 2L;
                default -> payload.length;
            };
            exchange.sendResponseHeaders(index == 1 ? 429 : 200, length);
            try (var body = exchange.getResponseBody()) { body.write(payload); }
        });
        var client = client();
        for (int i = 1; i <= 10; i++) {
            var frames = new AtomicInteger();
            var result = client.synthesizePcm(request("测试"), (bytes, rate) -> {
                frames.addAndGet(bytes.length);
                return CompletableFuture.completedFuture(null);
            });
            ExecutionException failure = assertThrows(ExecutionException.class, () -> result.get(4, TimeUnit.SECONDS));
            assertInstanceOf(VoiceSynthesisException.class, failure.getCause());
            String message = failure.getCause().toString();
            if (i == 1) assertTrue(message.contains("429"));
            assertFalse(message.contains("sensitive-provider-error"));
            assertFalse(message.contains("synthetic-test-token"));
            assertEquals(i == 6 ? 4 : 0, frames.get());
            assertEquals(i, calls.get());
        }
        assertDirectoryEmpty();
    }

    @Test
    void pcmDeadlineIncludesStalledBodyAndDoesNotRedeliverAfterFailure() throws Exception {
        var release = new CountDownLatch(1);
        var finished = new CountDownLatch(1);
        start(exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
            exchange.sendResponseHeaders(200, 0);
            try (var body = exchange.getResponseBody()) {
                body.write(new byte[1024]);
                body.flush();
                await(release);
                body.write(new byte[1024]);
            } finally { finished.countDown(); }
        });
        var settings = properties();
        settings.setProperty("fish.requestTimeoutSeconds", "1");
        var client = new FishAudioClient(FishAudioConfig.fromProperties(settings), directory);
        var read = new AtomicInteger();
        try {
            var result = client.synthesizePcm(request("测试"), (bytes, rate) -> {
                read.addAndGet(bytes.length);
                return CompletableFuture.completedFuture(null);
            });
            var failure = assertThrows(ExecutionException.class, () -> result.get(4, TimeUnit.SECONDS));
            assertTrue(failure.getCause().getMessage().contains("超时"));
        } finally { release.countDown(); }
        assertTrue(finished.await(3, TimeUnit.SECONDS));
        assertEquals(1024, read.get());
        assertEquals(1, calls.get());
        assertDirectoryEmpty();
    }

    @Test
    void deviceFailureAbortsEvenWhileTheNextNetworkReadIsBlocked() throws Exception {
        var release = new CountDownLatch(1);
        var submitted = new CountDownLatch(1);
        start(exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().set("Content-Type", "audio/pcm; rate=44100");
            exchange.sendResponseHeaders(200, 0);
            try (var body = exchange.getResponseBody()) {
                body.write(new byte[1024]);
                body.flush();
                await(release);
            }
        });
        var device = new CompletableFuture<Void>();
        try {
            var result = client().synthesizePcm(request("测试"), (bytes, rate) -> {
                submitted.countDown();
                return device;
            });
            assertTrue(submitted.await(3, TimeUnit.SECONDS));
            device.completeExceptionally(new IOException("sensitive device error"));
            var failure = assertThrows(ExecutionException.class, () -> result.get(2, TimeUnit.SECONDS));
            assertFalse(failure.getCause().toString().contains("sensitive"));
            assertEquals(1, calls.get());
            assertDirectoryEmpty();
        } finally { release.countDown(); }
    }

    @Test
    void wholeReplyUsesExplicitFreeModelAndOneFixedReferenceWithoutLocalProfileControls() throws Exception {
        AtomicReference<String> body = new AtomicReference<>();
        AtomicReference<String> method = new AtomicReference<>();
        AtomicReference<String> model = new AtomicReference<>();
        AtomicReference<String> auth = new AtomicReference<>();
        start(exchange -> {
            method.set(exchange.getRequestMethod());
            model.set(exchange.getRequestHeaders().getFirst("model"));
            auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, 200, wav());
        });
        Path file = ((FileTtsAudioResult) client().synthesize(request("博士，\"找到了\"？\n杯垫\\下面。"))
                .get(3, TimeUnit.SECONDS)).getAudioFile();
        assertArrayEquals(wav(), Files.readAllBytes(file));
        assertEquals("POST", method.get());
        assertEquals("s3-pro-free", model.get());
        assertEquals("Bearer synthetic-test-token", auth.get());
        assertEquals("{\"text\":\"博士，\\\"找到了\\\"？\\n杯垫\\\\下面。\","
                + "\"reference_id\":\"4632f51d7f524e6da1952135e498a6a3\",\"format\":\"wav\","
                + "\"sample_rate\":44100,\"latency\":\"normal\",\"temperature\":0.7,\"top_p\":0.7,"
                + "\"prosody\":{\"speed\":1.0}}", body.get());
        assertFalse(body.get().contains("ref_audio_path"));
        assertFalse(body.get().contains("seed"));
        assertEquals(1, calls.get());
        Files.delete(file);
    }

    @Test
    void explicitDramaChoiceUsesDramaHeaderAndTheSameVoice() throws Exception {
        AtomicReference<String> selected = new AtomicReference<>();
        AtomicReference<String> body = new AtomicReference<>();
        start(exchange -> {
            selected.set(exchange.getRequestHeaders().getFirst("model"));
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, 200, wav());
        });
        Properties settings = properties();
        settings.setProperty("fish.model", "drama-3");
        FishAudioConfig config = FishAudioConfig.fromProperties(settings);
        Path file = ((FileTtsAudioResult) new FishAudioClient(config, directory).synthesize(
                new TtsRequest("同一个音源。", "zh", config.getVoiceProfile()))
                .get(3, TimeUnit.SECONDS)).getAudioFile();
        assertEquals("drama-3", selected.get());
        assertEquals("{\"text\":\"同一个音源。\",\"reference_id\":\"4632f51d7f524e6da1952135e498a6a3\","
                + "\"format\":\"wav\",\"sample_rate\":44100,\"latency\":\"normal\","
                + "\"temperature\":0.7,\"top_p\":0.7,\"prosody\":{\"speed\":1.0}}", body.get());
        assertEquals(1, calls.get());
        Files.delete(file);
    }

    @Test
    void multiSentenceSpeechAtChatLimitStaysOneRequestWithoutAddingToneCues() throws Exception {
        AtomicReference<String> body = new AtomicReference<>();
        start(exchange -> {
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, 200, wav());
        });
        String text = "找到它啦？在杯垫下。".repeat(12);
        assertEquals(120, text.codePointCount(0, text.length()));
        Path file = ((FileTtsAudioResult) client().synthesize(request(text))
                .get(3, TimeUnit.SECONDS)).getAudioFile();
        assertTrue(body.get().startsWith("{\"text\":\"" + text + "\","));
        assertFalse(body.get().contains("["));
        assertEquals(1, calls.get());
        Files.delete(file);
    }

    @Test
    void failuresAreRedactedAndNeverRetriedOrRedirected() throws Exception {
        AtomicInteger status = new AtomicInteger(401);
        start(exchange -> {
            assertEquals("s3-pro-free", exchange.getRequestHeaders().getFirst("model"));
            exchange.getResponseHeaders().set("Location", "/v1/tts");
            respond(exchange, status.get(), "synthetic-test-token private-test-text".getBytes(StandardCharsets.UTF_8));
        });
        FishAudioClient client = client();
        for (int code : new int[]{401, 402, 403, 404, 429, 500, 422, 302}) {
            status.set(code);
            Throwable error = assertThrows(ExecutionException.class,
                    () -> client.synthesize(request("private-test-text")).get(3, TimeUnit.SECONDS)).getCause();
            assertInstanceOf(VoiceSynthesisException.class, error);
            assertTrue(error.getMessage().contains("HTTP " + code));
            assertFalse(error.toString().contains("synthetic-test-token"));
            assertFalse(error.toString().contains("private-test-text"));
            assertNull(error.getCause());
        }
        assertEquals(8, calls.get());
        assertDirectoryEmpty();
    }

    @Test
    void invalidAndTruncatedOrUnsupportedWavNeverReachAConsumer() throws Exception {
        AtomicReference<byte[]> bytes = new AtomicReference<>();
        start(exchange -> respond(exchange, 200, bytes.get()));
        byte[] badFormat = wav(); badFormat[20] = 3;
        byte[] stereo = wav(); stereo[22] = 2;
        byte[] oddData = wav(); oddData[40] = 7;
        byte[] noData = Arrays.copyOf(wav(), 44); noData[4] = 36; noData[40] = 0;
        for (byte[] invalid : new byte[][]{new byte[0], "not audio".getBytes(StandardCharsets.UTF_8),
                Arrays.copyOf(wav(), 50), badFormat, stereo, oddData, noData}) {
            bytes.set(invalid);
            AtomicInteger deliveries = new AtomicInteger();
            assertThrows(ExecutionException.class, () -> client().synthesizeStream(request("测试"),
                    audio -> deliveries.incrementAndGet()).get(3, TimeUnit.SECONDS));
            assertEquals(0, deliveries.get());
        }
        assertDirectoryEmpty();
    }

    @Test
    void streamingWavLengthSentinelsAreRepairedOnlyAfterCompleteDownload() throws Exception {
        byte[] unknownLength = wav();
        Arrays.fill(unknownLength, 4, 8, (byte) 0xff);
        Arrays.fill(unknownLength, 40, 44, (byte) 0xff);
        start(exchange -> respond(exchange, 200, unknownLength));
        Path file = ((FileTtsAudioResult) client().synthesize(request("测试"))
                .get(3, TimeUnit.SECONDS)).getAudioFile();
        assertArrayEquals(wav(), Files.readAllBytes(file));
        Files.delete(file);
    }

    @Test
    void documentedFishPlaceholderWaitsForCleanHttpEndThenBecomesPlayableWav() throws Exception {
        checkChunkedResponse(fishPlaceholderWav(), 44, wav());
    }

    @Test
    void extendedFishPlaceholderAlsoWaitsForCleanHttpEnd() throws Exception {
        byte[] input = extendedWav(93, 154);
        byte[] expected = littleEndian(input.clone()).putInt(4, 146).putInt(142, 8).array();
        checkChunkedResponse(input, 146, expected);
    }

    private void checkChunkedResponse(byte[] placeholder, int headerBytes, byte[] expected) throws Exception {
        CountDownLatch headerSent = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        start(exchange -> {
            exchange.sendResponseHeaders(200, 0);
            try (var output = exchange.getResponseBody()) {
                output.write(placeholder, 0, headerBytes);
                output.flush();
                headerSent.countDown();
                await(release);
                output.write(placeholder, headerBytes, placeholder.length - headerBytes);
            }
        });
        var pending = client().synthesize(request("第一句。第二句？"));
        try {
            assertTrue(headerSent.await(3, TimeUnit.SECONDS));
            assertFalse(pending.isDone(), "Header alone must not become a playable result");
        } finally { release.countDown(); }
        Path file = ((FileTtsAudioResult) pending.get(3, TimeUnit.SECONDS)).getAudioFile();
        assertArrayEquals(expected, Files.readAllBytes(file));
        assertEquals(1, calls.get());
        Files.delete(file);
        assertDirectoryEmpty();
    }

    @Test
    void extendedFishHeadersAtReportedLengthsReachTheDecoderWithOriginalPcm() throws Exception {
        AtomicReference<byte[]> response = new AtomicReference<>();
        start(exchange -> respond(exchange, 200, response.get()));
        FishAudioClient client = client();
        for (int bytes : new int[]{778386, 1704082, 704658}) {
            // ERR-0001: synthetic padding reproduces the three reported sizes. No user audio.
            byte[] input = extendedWav(93, bytes);
            assertEquals(4294967178L, Integer.toUnsignedLong(littleEndian(input).getInt(4)));
            response.set(input);
            AtomicReference<Path> delivered = new AtomicReference<>();
            client.synthesizeStream(request("测试"), audio -> delivered.set(((FileTtsAudioResult) audio).getAudioFile()))
                    .get(3, TimeUnit.SECONDS);
            Path file = delivered.get();
            byte[] expected = input.clone();
            littleEndian(expected).putInt(4, bytes - 8).putInt(142, bytes - 146);
            assertArrayEquals(expected, Files.readAllBytes(file));
            try (var decoded = AudioSystem.getAudioInputStream(file.toFile())) {
                assertEquals((bytes - 146) / 2, decoded.getFrameLength());
                assertArrayEquals(Arrays.copyOfRange(input, 146, bytes), decoded.readAllBytes());
            }
            Files.delete(file);
        }
        assertEquals(3, calls.get());
        assertDirectoryEmpty();
    }

    @Test
    void variableChunkSizesAndPaddingDetermineTheTrueDataPosition() {
        for (int length : new int[]{8, 17, 64, 93, 94, 126}) {
            byte[] input = extendedWav(length, 256);
            int data = 36 + 8 + length + (length & 1);
            byte[] expected = input.clone();
            littleEndian(expected).putInt(4, 248).putInt(data + 4, 256 - data - 8);
            FishAudioClient.validateWav(input);
            assertArrayEquals(expected, input);
            FishAudioClient.validateWav(input); // A finite WAV from the cache is unchanged.
            assertArrayEquals(expected, input);
        }
    }

    @Test
    void misplacedPlaceholdersAndMalformedExtendedFilesAreNeverRewrittenOrDelivered() throws Exception {
        AtomicReference<byte[]> response = new AtomicReference<>();
        start(exchange -> respond(exchange, 200, response.get()));
        byte[] fixture = extendedWav(93, 154);
        byte[] wrongFormat = fixture.clone();
        wrongFormat[22] = 2;
        byte[] repeated = Arrays.copyOf(fixture, 164);
        littleEndian(repeated).putInt(4, 156).putInt(142, 8).position(154)
                .put("data".getBytes(StandardCharsets.US_ASCII)).putInt(2);
        for (byte[] bad : new byte[][]{
                littleEndian(fixture.clone()).putInt(4, 0xffff_ff24).array(),
                littleEndian(fixture.clone()).putInt(4, 146).array(),
                littleEndian(fixture.clone()).putInt(142, 8).array(),
                littleEndian(fixture.clone()).putInt(142, 0xffff_ffff).array(),
                littleEndian(fixture.clone()).putInt(40, 0xffff_fff0).array(),
                littleEndian(fixture.clone()).putInt(40, 95).array(),
                littleEndian(fixture.clone()).putInt(4, 146).putInt(142, 12).array(),
                Arrays.copyOf(fixture, 144), Arrays.copyOf(fixture, 146), Arrays.copyOf(fixture, 153),
                repeated, wrongFormat}) {
            byte[] original = bad.clone();
            assertThrows(VoiceSynthesisException.class, () -> FishAudioClient.validateWav(bad));
            assertArrayEquals(original, bad);
            response.set(bad);
            ExecutionException failure = assertThrows(ExecutionException.class, () -> client().synthesizeStream(request("测试"),
                    audio -> fail("Malformed data must not play")).get(3, TimeUnit.SECONDS));
            assertInstanceOf(VoiceSynthesisException.class, failure.getCause());
        }
        assertDirectoryEmpty();
    }

    @Test
    void fishPlaceholdersDoNotExcuseEmptyOddOrInconsistentAudio() throws Exception {
        AtomicReference<byte[]> response = new AtomicReference<>();
        start(exchange -> respond(exchange, 200, response.get()));
        byte[] onlyRiff = wav();
        ByteBuffer.wrap(onlyRiff).order(ByteOrder.LITTLE_ENDIAN).putInt(4, 0xffff_ff24);
        byte[] onlyData = wav();
        ByteBuffer.wrap(onlyData).order(ByteOrder.LITTLE_ENDIAN).putInt(40, 0xffff_ff00);
        byte[] unsupported = fishPlaceholderWav(); unsupported[20] = 3;
        for (byte[] invalid : new byte[][]{Arrays.copyOf(fishPlaceholderWav(), 44),
                Arrays.copyOf(fishPlaceholderWav(), 51), onlyRiff, onlyData, unsupported}) {
            response.set(invalid);
            assertThrows(ExecutionException.class,
                    () -> client().synthesize(request("测试")).get(3, TimeUnit.SECONDS));
        }
        assertDirectoryEmpty();
    }

    @Test
    void fishPlaceholderStillRejectsTransportTruncationBeforeHttpEnd() throws Exception {
        assertTransportTruncated(fishPlaceholderWav());
        assertTransportTruncated(extendedWav(93, 154));
    }

    private void assertTransportTruncated(byte[] payload) throws Exception {
        int before = calls.get();
        // A raw peer closes the connection at a deterministic truncated EOF;
        // HttpServer's fixed-length response wrapper may keep it open instead.
        try (ServerSocket peer = new ServerSocket()) {
            peer.bind(new InetSocketAddress("127.0.0.1", 0));
            CompletableFuture<Void> served = new CompletableFuture<>();
            Thread.ofVirtual().start(() -> {
                try (var socket = peer.accept()) {
                    socket.setSoTimeout(3000);
                    var input = socket.getInputStream();
                    ByteArrayOutputStream header = new ByteArrayOutputStream();
                    int end = 0;
                    byte[] delimiter = {'\r', '\n', '\r', '\n'};
                    while (end < delimiter.length) {
                        int next = input.read();
                        if (next < 0) throw new IOException("Missing request headers");
                        header.write(next);
                        end = next == delimiter[end] ? end + 1 : (next == '\r' ? 1 : 0);
                    }
                    String headers = header.toString(StandardCharsets.US_ASCII);
                    var length = java.util.regex.Pattern.compile("(?im)^Content-Length: (\\d+)").matcher(headers);
                    if (!length.find()) throw new IOException("Missing request length");
                    input.readNBytes(Integer.parseInt(length.group(1)));
                    calls.incrementAndGet();
                    var output = socket.getOutputStream();
                    output.write(("HTTP/1.1 200 OK\r\nContent-Type: audio/wav\r\nContent-Length: "
                            + (payload.length + 4) + "\r\nConnection: close\r\n\r\n")
                            .getBytes(StandardCharsets.US_ASCII));
                    output.write(payload);
                    output.flush();
                    served.complete(null);
                } catch (Throwable failure) { served.completeExceptionally(failure); }
            });
            Properties settings = new Properties();
            settings.setProperty("fish.apiKey", "synthetic-test-token");
            settings.setProperty("fish.baseUrl", "http://127.0.0.1:" + peer.getLocalPort());
            FishAudioConfig config = FishAudioConfig.fromProperties(settings);
            AtomicInteger deliveries = new AtomicInteger();
            assertThrows(ExecutionException.class, () -> new FishAudioClient(config, directory).synthesizeStream(
                    new TtsRequest("测试", "zh", config.getVoiceProfile()), audio -> deliveries.incrementAndGet())
                    .get(3, TimeUnit.SECONDS));
            served.get(3, TimeUnit.SECONDS);
            assertEquals(0, deliveries.get());
            assertEquals(before + 1, calls.get());
            assertDirectoryEmpty();
        }
    }

    @Test
    void excessiveDeclaredAndActuallyStreamedBodiesAreRejected() throws Exception {
        AtomicInteger mode = new AtomicInteger();
        start(exchange -> {
            if (mode.get() == 0) {
                exchange.sendResponseHeaders(200, FishAudioClient.MAX_WAV_BYTES + 1L);
                exchange.close();
            } else {
                exchange.sendResponseHeaders(200, 0);
                try (var output = exchange.getResponseBody()) {
                    byte[] block = new byte[16 * 1024];
                    for (int index = 0; index <= FishAudioClient.MAX_WAV_BYTES / block.length; index++) output.write(block);
                } catch (IOException ignored) { }
            }
        });
        assertThrows(ExecutionException.class, () -> client().synthesize(request("测试")).get(5, TimeUnit.SECONDS));
        mode.set(1);
        Throwable failure = assertThrows(ExecutionException.class,
                () -> client().synthesize(request("测试")).get(5, TimeUnit.SECONDS)).getCause();
        assertTrue(failure.getMessage().contains("大小上限"));
        assertEquals(2, calls.get());
        assertDirectoryEmpty();
    }

    @Test
    void requestDeadlineIncludesBodyDownloadAndSuppressesPartialAudio() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        start(exchange -> {
            exchange.sendResponseHeaders(200, 0);
            try (var output = exchange.getResponseBody()) {
                output.write(new byte[]{'R', 'I', 'F', 'F'});
                output.flush();
                await(release);
            }
        });
        Properties properties = properties(); properties.setProperty("fish.requestTimeoutSeconds", "1");
        try {
            Throwable failure = assertThrows(ExecutionException.class, () -> new FishAudioClient(
                    FishAudioConfig.fromProperties(properties), directory).synthesize(request("测试"))
                    .get(3, TimeUnit.SECONDS)).getCause();
            assertTrue(failure.getMessage().contains("超时"));
            assertEquals(1, calls.get());
            assertDirectoryEmpty();
        } finally { release.countDown(); }
    }

    @Test
    void cancellationBeforeHeadersSuppressesLateDeliveryAndFiles() throws Exception {
        CountDownLatch received = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        start(exchange -> {
            received.countDown();
            await(release);
            try { respond(exchange, 200, wav()); }
            catch (IOException ignored) { }
            finally { finished.countDown(); }
        });
        AtomicInteger deliveries = new AtomicInteger();
        CompletableFuture<Void> future = client().synthesizeStream(request("测试"), audio -> deliveries.incrementAndGet());
        try {
            assertTrue(received.await(3, TimeUnit.SECONDS));
            assertTrue(future.cancel(true));
        } finally { release.countDown(); }
        assertTrue(finished.await(3, TimeUnit.SECONDS));
        assertTrue(future.isCancelled());
        assertEquals(0, deliveries.get());
        assertDirectoryEmpty();
    }

    @Test
    void cancellationDuringBodyDownloadPreventsCompletedWavDelivery() throws Exception {
        CountDownLatch received = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        start(exchange -> {
            exchange.sendResponseHeaders(200, 0);
            try (var output = exchange.getResponseBody()) {
                output.write(wav(), 0, 44);
                output.flush();
                received.countDown();
                await(release);
                output.write(wav(), 44, 8);
            } catch (IOException ignored) { }
            finally { finished.countDown(); }
        });
        AtomicInteger deliveries = new AtomicInteger();
        CompletableFuture<Void> future = client().synthesizeStream(request("测试"), audio -> deliveries.incrementAndGet());
        try {
            assertTrue(received.await(3, TimeUnit.SECONDS));
            assertTrue(future.cancel(true));
        } finally { release.countDown(); }
        assertTrue(finished.await(3, TimeUnit.SECONDS));
        assertEquals(0, deliveries.get());
        assertDirectoryEmpty();
    }

    @Test
    void consumerFailureCleansAnAlreadyCreatedTemporaryWav() throws Exception {
        start(exchange -> respond(exchange, 200, wav()));
        AtomicReference<Path> delivered = new AtomicReference<>();
        assertThrows(ExecutionException.class, () -> client().synthesizeStream(request("测试"), audio -> {
            Path file = ((FileTtsAudioResult) audio).getAudioFile();
            assertTrue(Files.isRegularFile(file));
            delivered.set(file);
            throw new IllegalStateException("synthetic consumer failure");
        }).get(3, TimeUnit.SECONDS));
        assertNotNull(delivered.get());
        assertFalse(Files.exists(delivered.get()));
        assertDirectoryEmpty();
    }

    @Test
    void excessiveTextIsRejectedWithoutAnyNetworkCall() throws Exception {
        start(exchange -> respond(exchange, 200, wav()));
        assertThrows(ExecutionException.class,
                () -> client().synthesize(request("字".repeat(2001))).get(1, TimeUnit.SECONDS));
        assertThrows(ExecutionException.class, () -> client().synthesizeFixedPhraseStream(
                request("字".repeat(2001)), audio -> fail("Excessive text delivered audio"))
                .get(1, TimeUnit.SECONDS));
        assertEquals(0, calls.get());
    }

    @Test
    void fixedPhraseReplaysIdenticalAudioAfterCopyDeletionAndNewClientButChatBypassesCache() throws Exception {
        start(exchange -> respond(exchange, 200, wav()));
        String text = "别戳啦，我在呢。";
        FishAudioClient firstClient = client();
        Path first = fixedAudio(firstClient, text);
        byte[] original = Files.readAllBytes(first);
        Files.delete(first);
        Path second = fixedAudio(client(), text);
        assertNotEquals(first, second);
        assertArrayEquals(original, Files.readAllBytes(second));
        Files.delete(second);
        assertEquals(1, calls.get());
        try (var files = Files.list(directory.resolve("fixed-lines"))) {
            var cached = files.toList();
            assertEquals(1, cached.size());
            assertTrue(cached.getFirst().getFileName().toString().matches("[0-9a-f]{64}\\.wav"));
            assertArrayEquals(original, Files.readAllBytes(cached.getFirst()));
        }
        for (int i = 0; i < 2; i++) {
            Path chat = ((FileTtsAudioResult) firstClient.synthesize(request(text)).get(3, TimeUnit.SECONDS)).getAudioFile();
            Files.delete(chat);
        }
        assertEquals(3, calls.get());
    }

    @Test
    void cacheOnlyVerificationFailsOnMissWithoutCloudFallback() throws Exception {
        start(exchange -> respond(exchange, 200, wav()));
        assertThrows(ExecutionException.class, () -> client().replayFixedPhraseStream(request("尚未缓存。"),
                audio -> fail("Missing cache must not deliver audio")).get(3, TimeUnit.SECONDS));
        assertEquals(0, calls.get());
        assertDirectoryEmpty();
    }

    @Test
    void fixedCacheSeparatesTextModelAndReference() throws Exception {
        start(exchange -> respond(exchange, 200, wav()));
        Files.delete(fixedAudio(client(), "第一句。"));
        Files.delete(fixedAudio(client(), "第二句。"));
        Properties drama = properties();
        drama.setProperty("fish.model", "drama-3");
        Files.delete(fixedAudio(new FishAudioClient(FishAudioConfig.fromProperties(drama), directory), "第一句。"));
        Properties otherVoice = properties();
        otherVoice.setProperty("fish.referenceId", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
        Files.delete(fixedAudio(new FishAudioClient(FishAudioConfig.fromProperties(otherVoice), directory), "第一句。"));
        Files.delete(fixedAudio(client(), "第一句。"));
        assertEquals(4, calls.get());
        try (var files = Files.list(directory.resolve("fixed-lines"))) { assertEquals(4, files.count()); }
    }

    @Test
    void overlappingFixedRequestsShareOneSynthesisAndCancelledWaiterNeverReceivesAudio() throws Exception {
        CountDownLatch received = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        start(exchange -> {
            received.countDown();
            await(release);
            respond(exchange, 200, wav());
        });
        FishAudioClient client = client();
        AtomicInteger cancelledDeliveries = new AtomicInteger();
        AtomicReference<Path> delivered = new AtomicReference<>();
        CompletableFuture<Void> cancelled = client.synthesizeFixedPhraseStream(request("同一条。"),
                audio -> cancelledDeliveries.incrementAndGet());
        CompletableFuture<Void> surviving;
        try {
            assertTrue(received.await(3, TimeUnit.SECONDS));
            assertTrue(cancelled.cancel(true));
            surviving = client.synthesizeFixedPhraseStream(request("同一条。"),
                    audio -> delivered.set(((FileTtsAudioResult) audio).getAudioFile()));
        } finally { release.countDown(); }
        surviving.get(3, TimeUnit.SECONDS);
        assertEquals(1, calls.get());
        assertEquals(0, cancelledDeliveries.get());
        Files.delete(delivered.get());
        Files.delete(fixedAudio(client(), "同一条。"));
        assertEquals(1, calls.get());
        try (var files = Files.list(directory)) { assertTrue(files.noneMatch(Files::isRegularFile)); }
    }

    @Test
    void fixedFailuresAndInvalidAudioAreNotCachedAndAreNotAutomaticallyRetried() throws Exception {
        AtomicInteger status = new AtomicInteger(500);
        AtomicReference<byte[]> response = new AtomicReference<>(wav());
        start(exchange -> respond(exchange, status.get(), response.get()));
        FishAudioClient client = client();
        assertThrows(ExecutionException.class, () -> fixedAudio(client, "固定台词。"));
        assertEquals(1, calls.get());
        status.set(200);
        response.set(new byte[]{1, 2, 3});
        assertThrows(ExecutionException.class, () -> fixedAudio(client, "固定台词。"));
        assertEquals(2, calls.get());
        response.set(wav());
        Files.delete(fixedAudio(client, "固定台词。"));
        Files.delete(fixedAudio(client(), "固定台词。"));
        assertEquals(3, calls.get());
    }

    @Test
    void corruptFixedCacheRegeneratesInsteadOfPlayingInvalidAudio() throws Exception {
        start(exchange -> respond(exchange, 200, wav()));
        Files.delete(fixedAudio(client(), "固定台词。"));
        Path canonical;
        try (var files = Files.list(directory.resolve("fixed-lines"))) { canonical = files.findFirst().orElseThrow(); }
        Files.write(canonical, new byte[]{1, 2, 3});
        Path repaired = fixedAudio(client(), "固定台词。");
        assertArrayEquals(wav(), Files.readAllBytes(repaired));
        Files.delete(repaired);
        assertArrayEquals(wav(), Files.readAllBytes(canonical));
        assertEquals(2, calls.get());
    }

    @Test
    void unavailablePersistentStorageStillReusesSuccessfulClipForThisSession() throws Exception {
        start(exchange -> respond(exchange, 200, wav()));
        Path unavailable = directory.resolve("not-a-directory");
        Files.writeString(unavailable, "synthetic fixture");
        FishAudioClient client = new FishAudioClient(FishAudioConfig.fromProperties(properties()), directory, unavailable);
        Path first = fixedAudio(client, "固定台词。");
        byte[] audio = Files.readAllBytes(first);
        Files.delete(first);
        Path second = fixedAudio(client, "固定台词。");
        assertArrayEquals(audio, Files.readAllBytes(second));
        Files.delete(second);
        assertEquals(1, calls.get());
        assertEquals("synthetic fixture", Files.readString(unavailable));
    }

    @Test
    void bundledDefaultIdentityPrecedesCloudAndDiskWhileChangedIdentitiesStayIsolated() throws Exception {
        var network = new BlockedNetwork();
        Properties defaults = new Properties(); defaults.setProperty("fish.apiKey", "synthetic-test-token");
        FishAudioConfig config = FishAudioConfig.fromProperties(defaults);
        var client = new FishAudioClient(config, directory, directory.resolve("fixed-lines"), network);
        var request = new TtsRequest("别戳啦，我在呢。", "zh", config.getVoiceProfile());
        var delivered = new AtomicReference<Path>();
        client.synthesizeFixedPhraseStream(request, audio -> delivered.set(((FileTtsAudioResult) audio).getAudioFile()))
                .get(3, TimeUnit.SECONDS);
        assertTrue(Files.size(delivered.get()) > 44);
        Files.delete(delivered.get());
        assertFalse(Files.exists(directory.resolve("fixed-lines")));
        assertEquals(0, network.requests.get());
        client.replayFixedPhraseStream(request, audio -> delivered.set(((FileTtsAudioResult) audio).getAudioFile()))
                .get(3, TimeUnit.SECONDS);
        Files.delete(delivered.get());
        assertEquals(0, network.requests.get());

        for (String[] changed : new String[][]{{"fish.model", "drama-3"},
                {"fish.referenceId", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}, {"fish.baseUrl", "https://example.invalid"}}) {
            var settings = new Properties(); settings.putAll(defaults); settings.setProperty(changed[0], changed[1]);
            var other = new FishAudioClient(FishAudioConfig.fromProperties(settings), directory,
                    directory.resolve("fixed-lines"), network);
            assertThrows(ExecutionException.class, () -> other.synthesizeFixedPhraseStream(request,
                    audio -> fail("Changed identity must not use the bundled recording")).get(3, TimeUnit.SECONDS));
        }
        assertEquals(3, network.requests.get());
        assertThrows(ExecutionException.class, () -> client.synthesize(request).get(3, TimeUnit.SECONDS));
        assertEquals(4, network.requests.get());
        assertThrows(ExecutionException.class, () -> client.synthesizeFixedPhraseStream(
                new TtsRequest("任意聊天正文。", "zh", config.getVoiceProfile()), audio -> fail("Unregistered text"))
                .get(3, TimeUnit.SECONDS));
        assertEquals(5, network.requests.get());
        assertDirectoryEmpty();
    }

    @Test
    void missingOrCorruptBundledManifestPreservesConfiguredDynamicSpeechAndFixedCache() throws Exception {
        assertUnavailableBundlePreservesProvider(path -> null, directory.resolve("missing"));
        assertUnavailableBundlePreservesProvider(path -> new java.io.ByteArrayInputStream(
                "format.version=invalid".getBytes(StandardCharsets.UTF_8)), directory.resolve("corrupt"));
    }

    private void assertUnavailableBundlePreservesProvider(java.util.function.Function<String, java.io.InputStream> loader,
                                                          Path temporary) throws Exception {
        Files.createDirectory(temporary);
        Path cache = temporary.resolve("fixed-lines");
        var network = new BlockedNetwork();
        var settings = new Properties(); settings.setProperty("fish.apiKey", "synthetic-test-token");
        FishAudioConfig config = FishAudioConfig.from(Map.of("CLOSURE_FISH_MODEL", "s2.1-pro-free"), settings);
        var client = new FishAudioClient(config, temporary, cache, network, loader);
        var request = new TtsRequest("别戳啦，我在呢。", "zh", config.getVoiceProfile());
        assertThrows(ExecutionException.class, () -> client.synthesize(request).get(3, TimeUnit.SECONDS));
        assertThrows(ExecutionException.class, () -> client.synthesizeFixedPhraseStream(request,
                audio -> fail("The blocked provider must not deliver audio")).get(3, TimeUnit.SECONDS));
        assertEquals(2, network.requests.get());
        assertEquals("https://api.fish.audio/v1/tts", network.lastRequest.get().uri().toString());
        assertEquals("s3-pro-free", network.lastRequest.get().headers().firstValue("model").orElseThrow());

        Files.createDirectory(cache);
        // A privately cached S2.1 clip must not masquerade as an S3 generation.
        Files.write(cache.resolve("51cf56df0c059a2b748b134338d7ae9e958c9039c7d8429f934fc0f086aaaa84.wav"), wav());
        ExecutionException miss = assertThrows(ExecutionException.class, () -> client.replayFixedPhraseStream(request,
                audio -> fail("Unexpected legacy cache hit")).get(3, TimeUnit.SECONDS));
        assertInstanceOf(VoiceSynthesisException.class, miss.getCause());
        Files.write(cache.resolve("94499826b006e1322a6ffc0d3b415b302b1af5ffbba54dda7cf04f326fcd13c9.wav"), wav());
        var delivered = new AtomicReference<Path>();
        client.replayFixedPhraseStream(request, audio -> delivered.set(((FileTtsAudioResult) audio).getAudioFile()))
                .get(3, TimeUnit.SECONDS);
        assertArrayEquals(wav(), Files.readAllBytes(delivered.get()));
        Files.delete(delivered.get());
        assertEquals(2, network.requests.get());

        var changed = new Properties(); changed.putAll(settings);
        changed.setProperty("fish.model", "drama-3");
        changed.setProperty("fish.referenceId", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
        changed.setProperty("fish.baseUrl", "https://example.invalid");
        var custom = new FishAudioClient(FishAudioConfig.fromProperties(changed), temporary, cache, network, loader);
        assertThrows(ExecutionException.class, () -> custom.synthesizeFixedPhraseStream(request,
                audio -> fail("A changed provider identity must not use the default cache")).get(3, TimeUnit.SECONDS));
        assertEquals(3, network.requests.get());
        assertEquals("https://example.invalid/v1/tts", network.lastRequest.get().uri().toString());
        assertEquals("drama-3", network.lastRequest.get().headers().firstValue("model").orElseThrow());
    }

    @Test
    void corruptMatchingBundledWavFailsWithoutCloudRetryOrCacheSubstitution() throws Exception {
        var network = new BlockedNetwork();
        var settings = new Properties(); settings.setProperty("fish.apiKey", "synthetic-test-token");
        FishAudioConfig config = FishAudioConfig.fromProperties(settings);
        var client = new FishAudioClient(config, directory, directory.resolve("fixed-lines"), network,
                path -> path.endsWith(".wav") ? new java.io.ByteArrayInputStream(wav())
                        : BundledFixedPhrases.class.getResourceAsStream(path));
        var request = new TtsRequest("别戳啦，我在呢。", "zh", config.getVoiceProfile());
        assertThrows(ExecutionException.class, () -> client.synthesizeFixedPhraseStream(request,
                audio -> fail("Corrupt bundled data must not play")).get(3, TimeUnit.SECONDS));
        assertEquals(0, network.requests.get());
        assertDirectoryEmpty();
    }

    /** The exact default public endpoint is tested without permitting any real HTTP request. */
    private static final class BlockedNetwork extends java.net.http.HttpClient {
        private final AtomicInteger requests = new AtomicInteger();
        private final AtomicReference<java.net.http.HttpRequest> lastRequest = new AtomicReference<>();
        public java.util.Optional<java.net.CookieHandler> cookieHandler() { return java.util.Optional.empty(); }
        public java.util.Optional<java.time.Duration> connectTimeout() { return java.util.Optional.empty(); }
        public Redirect followRedirects() { return Redirect.NEVER; }
        public java.util.Optional<java.net.ProxySelector> proxy() { return java.util.Optional.empty(); }
        public javax.net.ssl.SSLContext sslContext() { throw new UnsupportedOperationException(); }
        public javax.net.ssl.SSLParameters sslParameters() { return new javax.net.ssl.SSLParameters(); }
        public java.util.Optional<java.net.Authenticator> authenticator() { return java.util.Optional.empty(); }
        public Version version() { return Version.HTTP_1_1; }
        public java.util.Optional<java.util.concurrent.Executor> executor() { return java.util.Optional.empty(); }
        public <T> java.net.http.HttpResponse<T> send(java.net.http.HttpRequest request,
                java.net.http.HttpResponse.BodyHandler<T> handler) { throw new AssertionError("Synchronous network call"); }
        public <T> CompletableFuture<java.net.http.HttpResponse<T>> sendAsync(java.net.http.HttpRequest request,
                java.net.http.HttpResponse.BodyHandler<T> handler) {
            requests.incrementAndGet();
            lastRequest.set(request);
            return CompletableFuture.failedFuture(new IOException("All network access blocked by test"));
        }
        public <T> CompletableFuture<java.net.http.HttpResponse<T>> sendAsync(java.net.http.HttpRequest request,
                java.net.http.HttpResponse.BodyHandler<T> handler, java.net.http.HttpResponse.PushPromiseHandler<T> push) {
            return sendAsync(request, handler);
        }
    }

    private Path fixedAudio(FishAudioClient client, String text) throws Exception {
        AtomicReference<Path> result = new AtomicReference<>();
        client.synthesizeFixedPhraseStream(request(text),
                audio -> result.set(((FileTtsAudioResult) audio).getAudioFile())).get(3, TimeUnit.SECONDS);
        return result.get();
    }

    private FishAudioClient client() { return new FishAudioClient(FishAudioConfig.fromProperties(properties()), directory); }
    private Properties properties() {
        Properties properties = new Properties();
        properties.setProperty("fish.apiKey", "synthetic-test-token");
        properties.setProperty("fish.baseUrl", "http://127.0.0.1:" + server.getAddress().getPort());
        return properties;
    }
    private TtsRequest request(String text) {
        return new TtsRequest(text, "zh", FishAudioConfig.fromProperties(properties()).getVoiceProfile());
    }
    private void start(HttpHandler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", exchange -> {
            calls.incrementAndGet();
            handler.handle(exchange);
        });
        server.start();
    }
    private static void respond(HttpExchange exchange, int status, byte[] data) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "audio/wav");
        exchange.sendResponseHeaders(status, data.length == 0 ? -1 : data.length);
        try (var body = exchange.getResponseBody()) { body.write(data); }
    }
    private static byte[] wav() {
        return ByteBuffer.allocate(52).order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(44)
                .put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16)
                .putShort((short) 1).putShort((short) 1).putInt(44100).putInt(88200)
                .putShort((short) 2).putShort((short) 16)
                .put("data".getBytes(StandardCharsets.US_ASCII)).putInt(8)
                .putShort((short) 50).putShort((short) -50).putShort((short) 100).putShort((short) -100).array();
    }
    private static byte[] fishPlaceholderWav() {
        byte[] wav = wav();
        ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(4, 0xffff_ff24).putInt(40, 0xffff_ff00);
        return wav;
    }
    private static ByteBuffer littleEndian(byte[] bytes) {
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }
    private static byte[] extendedWav(int chunkSize, int totalBytes) {
        int data = 36 + 8 + chunkSize + (chunkSize & 1);
        ByteBuffer b = littleEndian(new byte[totalBytes]);
        b.put(wav(), 0, 36).putInt(4, 0xffff_ff00 + data);
        b.put("JUNK".getBytes(StandardCharsets.US_ASCII)).putInt(chunkSize);
        // The metadata contains a decoy tag. Only walk chunk boundaries.
        b.put("data".getBytes(StandardCharsets.US_ASCII)).putInt(0xffff_ff00);
        b.position(data).put("data".getBytes(StandardCharsets.US_ASCII)).putInt(0xffff_ff00);
        b.put(wav(), 44, 8);
        return b.array();
    }
    private static void await(CountDownLatch latch) {
        try { latch.await(5, TimeUnit.SECONDS); }
        catch (InterruptedException exception) { Thread.currentThread().interrupt(); }
    }
    private void assertDirectoryEmpty() throws IOException {
        try (var files = Files.list(directory)) { assertEquals(0, files.count()); }
    }
}
