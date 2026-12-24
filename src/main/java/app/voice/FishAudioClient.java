package app.voice;

import app.voice.model.FileTtsAudioResult;
import app.voice.model.TtsAudioResult;
import app.voice.model.TtsRequest;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;

/** One complete hosted WAV per utterance; no synthesis on readiness and no automatic retries. */
public final class FishAudioClient implements VoiceSynthesisClient {
    static final int MAX_WAV_BYTES = 32 * 1024 * 1024;
    private static final long FISH_STREAM_DATA_SIZE = 0xffff_ff00L;
    private final FishAudioConfig config;
    private final HttpClient httpClient;
    private final Path temporaryDirectory;
    private final FixedPhraseAudioCache fixedPhraseCache;
    private final BundledFixedPhrases bundledPhrases;

    public FishAudioClient(FishAudioConfig config) {
        this(config, null, Path.of(".runtime", "fish-voice", "fixed-lines"));
    }

    FishAudioClient(FishAudioConfig config, Path temporaryDirectory) {
        this(config, temporaryDirectory, temporaryDirectory.resolve("fixed-lines"));
    }

    FishAudioClient(FishAudioConfig config, Path temporaryDirectory, Path fixedPhraseDirectory) {
        this(config, temporaryDirectory, fixedPhraseDirectory, HttpClient.newBuilder()
                .connectTimeout(config.getConnectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .version(HttpClient.Version.HTTP_1_1)
                .build());
    }

    FishAudioClient(FishAudioConfig config, Path temporaryDirectory, Path fixedPhraseDirectory, HttpClient httpClient) {
        this(config, temporaryDirectory, fixedPhraseDirectory, httpClient, BundledFixedPhrases.class::getResourceAsStream);
    }

    FishAudioClient(FishAudioConfig config, Path temporaryDirectory, Path fixedPhraseDirectory, HttpClient httpClient,
                    Function<String, InputStream> bundledResources) {
        this.config = Objects.requireNonNull(config, "config");
        this.temporaryDirectory = temporaryDirectory;
        fixedPhraseCache = new FixedPhraseAudioCache(fixedPhraseDirectory, temporaryDirectory);
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
        BundledFixedPhrases available;
        try {
            available = new BundledFixedPhrases(Objects.requireNonNull(bundledResources, "bundledResources"));
        } catch (VoiceSynthesisException exception) {
            // The optional recording index must not disable a configured provider or its existing cache.
            available = null;
        }
        bundledPhrases = available;
    }

    @Override
    public CompletableFuture<Void> checkAvailable() {
        // Construction validates configuration only. Authentication/reference access remain unverified.
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public CompletableFuture<Void> initializeModels() {
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public CompletableFuture<TtsAudioResult> synthesize(TtsRequest request) {
        Objects.requireNonNull(request, "request");
        if (request.getText().codePointCount(0, request.getText().length()) > 2000) {
            return CompletableFuture.failedFuture(new VoiceSynthesisException("Fish 单次朗读不能超过 2000 字。"));
        }
        HttpRequest httpRequest = HttpRequest.newBuilder(config.getBaseUri().resolve("/v1/tts"))
                .timeout(config.getRequestTimeout())
                .header("Authorization", "Bearer " + config.getApiKey())
                .header("model", config.getModel())
                .header("Content-Type", "application/json; charset=utf-8")
                .header("Accept", "audio/wav")
                .POST(HttpRequest.BodyPublishers.ofString(requestJson(request.getText()), StandardCharsets.UTF_8))
                .build();
        CompletableFuture<TtsAudioResult> completion = new CompletableFuture<>();
        AtomicReference<InputStream> body = new AtomicReference<>();
        System.out.println("CLOSURE_FISH_SYNTHESIS_REQUEST");
        CompletableFuture<HttpResponse<InputStream>> headers = httpClient.sendAsync(httpRequest,
                HttpResponse.BodyHandlers.ofInputStream());
        completion.whenComplete((audio, error) -> {
            if (error != null) {
                headers.cancel(true);
                closeQuietly(body.get());
            }
        });
        CompletableFuture.delayedExecutor(config.getRequestTimeout().toMillis(), TimeUnit.MILLISECONDS)
                .execute(() -> completion.completeExceptionally(
                        new VoiceSynthesisException("Fish 语音请求超时，请稍后手动重试。")));
        headers.whenComplete((response, error) -> {
            if (error != null) {
                completion.completeExceptionally(new VoiceSynthesisException("无法连接 Fish 语音服务，请检查网络后手动重试。"));
                return;
            }
            InputStream stream = response.body();
            body.set(stream);
            if (completion.isDone()) {
                closeQuietly(stream);
                return;
            }
            Thread.ofVirtual().name("fish-audio-response").start(() -> {
                Path temporary = null;
                try (stream) {
                    if (response.statusCode() != 200) throw statusError(response.statusCode());
                    long declaredLength = response.headers().firstValueAsLong("Content-Length").orElse(-1);
                    if (declaredLength > MAX_WAV_BYTES) throw invalidAudio("音频超过大小上限");
                    byte[] wav = readBounded(stream, completion);
                    if (declaredLength >= 0 && declaredLength != wav.length) throw invalidAudio("HTTP 音频长度不完整");
                    WavHeader header = new WavHeader(wav);
                    try {
                        validateWav(wav, header);
                    } catch (VoiceSynthesisException invalid) {
                        System.out.println("CLOSURE_FISH_WAV_REJECTED bytes=" + wav.length + header.diagnostics());
                        throw invalid;
                    }
                    if (header.dataSize == FISH_STREAM_DATA_SIZE) {
                        System.out.println("CLOSURE_FISH_WAV_PLACEHOLDER_NORMALIZED bytes=" + wav.length + header.diagnostics());
                    }
                    if (completion.isDone()) return;
                    temporary = temporaryDirectory == null ? Files.createTempFile("closure-fish-", ".wav")
                            : Files.createTempFile(temporaryDirectory, "closure-fish-", ".wav");
                    Files.write(temporary, wav);
                    if (completion.complete(new FileTtsAudioResult(temporary))) temporary = null;
                } catch (VoiceSynthesisException exception) {
                    completion.completeExceptionally(exception);
                } catch (Exception exception) {
                    // HTTP response bodies, user text and credential-bearing exceptions are never echoed.
                    completion.completeExceptionally(new VoiceSynthesisException("读取 Fish 语音响应失败，请稍后手动重试。"));
                } finally {
                    body.compareAndSet(stream, null);
                    deleteQuietly(temporary);
                }
            });
        });
        return completion;
    }

    @Override
    public CompletableFuture<Void> synthesizeStream(TtsRequest request, Consumer<TtsAudioResult> consumer) {
        Objects.requireNonNull(consumer, "consumer");
        return deliverAudio(synthesize(request), consumer);
    }

    @Override
    public CompletableFuture<Void> synthesizeFixedPhraseStream(TtsRequest request, Consumer<TtsAudioResult> consumer) {
        return fixedPhraseStream(request, consumer, true);
    }

    /** Manual cache verification must fail on a miss rather than silently make another cloud request. */
    CompletableFuture<Void> replayFixedPhraseStream(TtsRequest request, Consumer<TtsAudioResult> consumer) {
        return fixedPhraseStream(request, consumer, false);
    }

    private CompletableFuture<Void> fixedPhraseStream(TtsRequest request, Consumer<TtsAudioResult> consumer,
                                                       boolean allowSynthesis) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(consumer, "consumer");
        if (request.getText().codePointCount(0, request.getText().length()) > 2000) {
            return CompletableFuture.failedFuture(new VoiceSynthesisException("Fish 单次朗读不能超过 2000 字。"));
        }
        if (bundledPhrases != null && config.usesBundledVoice()) {
            String bundledIdentity = BundledFixedPhrases.identity(request.getText());
            if (bundledPhrases.containsIdentity(bundledIdentity)) {
                return deliverAudio(bundledPhrases.render(bundledIdentity, temporaryDirectory), consumer);
            }
        }
        String identity = config.getBaseUri() + "\n" + config.getModel() + "\n" + requestJson(request.getText());
        return deliverAudio(fixedPhraseCache.synthesize(identity, () -> allowSynthesis ? synthesize(request)
                : CompletableFuture.failedFuture(new VoiceSynthesisException("固定台词缓存未命中，未请求云端。"))), consumer);
    }

    private CompletableFuture<Void> deliverAudio(CompletableFuture<TtsAudioResult> rendered,
                                                Consumer<TtsAudioResult> consumer) {
        Object deliveryLock = new Object();
        CompletableFuture<Void> delivered = new CompletableFuture<>() {
            @Override
            public boolean cancel(boolean mayInterruptIfRunning) {
                synchronized (deliveryLock) {
                    return super.cancel(mayInterruptIfRunning);
                }
            }
        };
        delivered.whenComplete((unused, error) -> {
            if (error != null) rendered.cancel(true);
        });
        rendered.whenComplete((audio, error) -> {
            synchronized (deliveryLock) {
                if (error != null) {
                    delivered.completeExceptionally(error);
                } else if (delivered.isDone()) {
                    deleteAudio(audio);
                } else {
                    try {
                        consumer.accept(audio);
                        delivered.complete(null);
                    } catch (RuntimeException | Error exception) {
                        deleteAudio(audio);
                        delivered.completeExceptionally(exception);
                    }
                }
            }
        });
        return delivered;
    }

    private String requestJson(String text) {
        return requestJson(text, config.getReferenceId());
    }

    static String requestJson(String text, String referenceId) {
        return "{\"text\":\"" + escapeJson(text) + "\",\"reference_id\":\"" + referenceId
                + "\",\"format\":\"wav\",\"sample_rate\":44100,\"latency\":\"normal\","
                + "\"temperature\":0.7,\"top_p\":0.7,\"prosody\":{\"speed\":1.0}}";
    }

    private static byte[] readBounded(InputStream stream, CompletableFuture<?> completion) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[16 * 1024];
        for (int count; (count = stream.read(buffer)) != -1; ) {
            if (completion.isDone()) throw new IOException("Request no longer active");
            if (count > MAX_WAV_BYTES - output.size()) throw invalidAudio("音频超过大小上限");
            output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }

    /** Original length fields only. Never log chunk contents or assume a 44-byte header. */
    private static final class WavHeader {
        final long riffSize;
        int dataOffset = -1;
        long dataSize = -1;

        WavHeader(byte[] wav) {
            riffSize = wav.length >= 12 && tag(wav, 0, "RIFF") && tag(wav, 8, "WAVE") ? unsignedInt(wav, 4) : -1;
        }

        String diagnostics() {
            return " riff_size=" + riffSize + " data_size=" + dataSize + " data_offset=" + dataOffset;
        }
    }

    static void validateWav(byte[] wav) {
        validateWav(wav, new WavHeader(wav));
    }

    /** Accept complete PCM WAV, repairing only conventional unknown-length streaming headers at EOF. */
    private static void validateWav(byte[] wav, WavHeader header) {
        if (wav.length < 44 || header.riffSize < 0) {
            throw invalidAudio("不是有效的 WAV");
        }
        boolean format = false;
        int offset = 12;
        while (offset < wav.length) {
            if (wav.length - offset < 8) throw invalidAudio("WAV 区块不完整");
            long size = unsignedInt(wav, offset + 4);
            if (tag(wav, offset, "data")) {
                if (!format || header.dataOffset >= 0) throw invalidAudio("WAV 数据区块顺序错误或重复");
                header.dataOffset = offset;
                header.dataSize = size;
                // RIFF excludes its first 8 bytes and includes the 8-byte data chunk header.
                // Their sizes cancel, so the difference must equal the actual offset of 'data'.
                if (size == FISH_STREAM_DATA_SIZE && header.riffSize != size + offset) {
                    throw invalidAudio("Fish 流式 WAV 占位头不匹配");
                }
                if (size == FISH_STREAM_DATA_SIZE || unknownLength(size)) size = wav.length - offset - 8L;
                if (size == 0 || (size & 1) != 0) throw invalidAudio("WAV 没有完整 PCM 音频");
            }
            long next = offset + 8L + size + (size & 1);
            if (next > wav.length) throw invalidAudio("WAV 区块被截断");
            if (tag(wav, offset, "fmt ")) {
                if (format || size < 16 || unsignedShort(wav, offset + 8) != 1
                        || unsignedShort(wav, offset + 10) != 1
                        || unsignedInt(wav, offset + 12) != 44100
                        || unsignedInt(wav, offset + 16) != 88200
                        || unsignedShort(wav, offset + 20) != 2
                        || unsignedShort(wav, offset + 22) != 16) {
                    throw invalidAudio("仅支持 44.1kHz 单声道 PCM16 WAV");
                }
                format = true;
            }
            offset = (int) next;
        }
        if (header.dataOffset < 0) throw invalidAudio("WAV 缺少声音数据");
        boolean fish = header.dataSize == FISH_STREAM_DATA_SIZE;
        if (!fish && !unknownLength(header.riffSize) && header.riffSize != wav.length - 8L) {
            throw invalidAudio("WAV 长度不完整");
        }
        // Mutate only after the entire structure and the PCM payload have passed validation.
        if (fish || unknownLength(header.dataSize)) {
            writeInt(wav, header.dataOffset + 4, wav.length - header.dataOffset - 8L);
        }
        if (fish || unknownLength(header.riffSize)) writeInt(wav, 4, wav.length - 8L);
    }

    private static boolean unknownLength(long size) { return size == 0xffffffffL || size == 0x7fffffffL; }
    private static int unsignedShort(byte[] bytes, int offset) {
        return (bytes[offset] & 255) | ((bytes[offset + 1] & 255) << 8);
    }
    private static long unsignedInt(byte[] bytes, int offset) {
        return Integer.toUnsignedLong((bytes[offset] & 255) | ((bytes[offset + 1] & 255) << 8)
                | ((bytes[offset + 2] & 255) << 16) | ((bytes[offset + 3] & 255) << 24));
    }
    private static void writeInt(byte[] bytes, int offset, long number) {
        for (int index = 0; index < 4; index++) bytes[offset + index] = (byte) (number >>> (8 * index));
    }
    private static boolean tag(byte[] bytes, int offset, String value) {
        for (int index = 0; index < 4; index++) if (bytes[offset + index] != value.charAt(index)) return false;
        return true;
    }
    private static VoiceSynthesisException invalidAudio(String reason) {
        return new VoiceSynthesisException("Fish 返回的音频不可播放：" + reason + "。");
    }
    private static VoiceSynthesisException statusError(int code) {
        String reason = switch (code) {
            case 401 -> "API 凭据无效或已过期，请检查本机配置";
            case 402 -> "API 额度不足，请检查 Fish 账户额度";
            case 403 -> "无权调用该音源或模型，请检查音源权限";
            case 404 -> "音源或接口不存在，请检查 reference_id 和服务地址";
            case 429 -> "请求过于频繁，请稍后手动重试";
            default -> code >= 500 ? "服务暂时不可用，请稍后手动重试" : "请求被拒绝，请检查音源和请求设置";
        };
        return new VoiceSynthesisException("Fish 语音请求失败（HTTP " + code + "）：" + reason + "。");
    }
    private static void closeQuietly(InputStream stream) {
        if (stream != null) try { stream.close(); } catch (IOException ignored) { }
    }
    private static void deleteAudio(TtsAudioResult audio) {
        if (audio instanceof FileTtsAudioResult file) deleteQuietly(file.getAudioFile());
    }
    private static void deleteQuietly(Path path) {
        if (path != null) try { Files.deleteIfExists(path); } catch (IOException ignored) { }
    }
    private static String escapeJson(String text) {
        StringBuilder escaped = new StringBuilder();
        for (char value : text.toCharArray()) {
            switch (value) {
                case '"' -> escaped.append("\\\"");
                case '\\' -> escaped.append("\\\\");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> {
                    if (value < 32) escaped.append(String.format("\\u%04x", (int) value));
                    else escaped.append(value);
                }
            }
        }
        return escaped.toString();
    }
}
