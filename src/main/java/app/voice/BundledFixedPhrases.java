package app.voice;

import app.voice.model.FileTtsAudioResult;
import app.voice.model.TtsAudioResult;
import app.voice.model.VoiceProfile;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/** The finite public touch recordings, loaded equally from classes or a packaged JAR. */
public final class BundledFixedPhrases {
    private static final String ROOT = "/bundled/voice/";
    private static final String ENDPOINT = "https://api.fish.audio";
    private static final int CLIP_COUNT = 6;
    private final Function<String, InputStream> resources;
    private final Map<String, Clip> clips;

    public BundledFixedPhrases() {
        this(BundledFixedPhrases.class::getResourceAsStream);
    }

    BundledFixedPhrases(Function<String, InputStream> resources) {
        this.resources = resources;
        clips = loadManifest();
    }

    public static VoiceProfile profile() {
        return new VoiceProfile("bundled-fixed-fish", Path.of("bundled-voice", FishAudioConfig.DEFAULT_REFERENCE_ID),
                "Public fixed touch recordings", "zh", 1.0, 30, 0.7, 0.7);
    }

    static String identity(String text) {
        // The six shipped recordings retain their original generation identity.
        return ENDPOINT + "\n" + FishAudioConfig.LEGACY_FREE_MODEL + "\n"
                + FishAudioClient.requestJson(text, FishAudioConfig.DEFAULT_REFERENCE_ID);
    }

    public Set<String> texts() {
        return clips.values().stream().map(Clip::text).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    public boolean containsText(String text) {
        return text != null && containsIdentity(identity(text));
    }

    boolean containsIdentity(String identity) {
        return clips.containsKey(key(identity));
    }

    /** Each caller owns a temporary playback copy; cancellation never deletes a shared recording. */
    CompletableFuture<TtsAudioResult> render(String identity, Path temporaryDirectory) {
        Clip clip = clips.get(key(identity));
        if (clip == null) return CompletableFuture.failedFuture(unavailable());
        CompletableFuture<TtsAudioResult> result = new CompletableFuture<>();
        Thread.ofVirtual().name("bundled-fixed-voice").start(() -> {
            Path copy = null;
            try {
                byte[] wav = readClip(clip);
                if (result.isDone()) return;
                copy = temporaryDirectory == null ? Files.createTempFile("closure-bundled-fixed-", ".wav")
                        : Files.createTempFile(temporaryDirectory, "closure-bundled-fixed-", ".wav");
                Files.write(copy, wav);
                if (result.complete(new FileTtsAudioResult(copy))) copy = null;
            } catch (IOException | RuntimeException exception) {
                result.completeExceptionally(new VoiceSynthesisException("内置固定台词音频不可用，请检查安装资源。"));
            } finally {
                deleteQuietly(copy);
            }
        });
        return result;
    }

    private byte[] readClip(Clip clip) throws IOException {
        try (InputStream input = resources.apply(ROOT + clip.key() + ".wav")) {
            if (input == null) throw unavailable();
            byte[] wav = input.readNBytes(clip.bytes() + 1);
            if (wav.length != clip.bytes() || !sha256(wav).equals(clip.sha256())) throw unavailable();
            FishAudioClient.validateWav(wav);
            return wav;
        }
    }

    private Map<String, Clip> loadManifest() {
        Properties manifest = new Properties();
        try (InputStream input = resources.apply(ROOT + "manifest.properties")) {
            if (input == null) throw unavailable();
            byte[] bytes = input.readNBytes(16 * 1024 + 1);
            if (bytes.length > 16 * 1024) throw unavailable();
            manifest.load(new InputStreamReader(new java.io.ByteArrayInputStream(bytes), StandardCharsets.UTF_8));
            if (!"1".equals(manifest.getProperty("format.version"))
                    || !ENDPOINT.equals(manifest.getProperty("endpoint"))
                    || !FishAudioConfig.LEGACY_FREE_MODEL.equals(manifest.getProperty("model"))
                    || !FishAudioConfig.DEFAULT_REFERENCE_ID.equals(manifest.getProperty("referenceId"))
                    || !"44100".equals(manifest.getProperty("sampleRate"))
                    || !"1".equals(manifest.getProperty("channels"))
                    || !"16".equals(manifest.getProperty("bitsPerSample"))
                    || !Integer.toString(CLIP_COUNT).equals(manifest.getProperty("clip.count"))) throw unavailable();
            Map<String, Clip> loaded = new LinkedHashMap<>();
            for (int index = 0; index < CLIP_COUNT; index++) {
                String prefix = "clip." + index + ".";
                String key = manifest.getProperty(prefix + "key", "");
                String text = manifest.getProperty(prefix + "text", "");
                String hash = manifest.getProperty(prefix + "sha256", "");
                int size = Integer.parseInt(manifest.getProperty(prefix + "bytes", "0"));
                if (!key.matches("[0-9a-f]{64}") || !hash.matches("[0-9a-f]{64}")
                        || text.isBlank() || text.length() > 200 || !key.equals(key(identity(text)))
                        || size < 44 || size > FishAudioClient.MAX_WAV_BYTES
                        || loaded.putIfAbsent(key, new Clip(key, text, size, hash)) != null) throw unavailable();
            }
            return Map.copyOf(loaded);
        } catch (IOException | RuntimeException exception) {
            throw new VoiceSynthesisException("内置固定台词清单不可用，请检查安装资源。");
        }
    }

    private static String key(String identity) {
        return sha256(("fish-fixed-v1\n" + identity).getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    static VoiceSynthesisException unavailable() {
        return new VoiceSynthesisException("当前仅提供六条内置触碰台词，其他朗读需要配置语音服务。");
    }

    static void deleteQuietly(Path file) {
        if (file == null) return;
        try { Files.deleteIfExists(file); } catch (IOException ignored) { }
    }

    private record Clip(String key, String text, int bytes, String sha256) { }
}
