package app.voice;

import app.ui.PetWindow;
import app.voice.model.FileTtsAudioResult;
import app.voice.model.TtsRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.InputStream;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class BundledFixedPhrasesTest {
    @TempDir Path directory;

    @Test
    void allCurrentPublicTouchLinesHaveCompleteValidatedPlaybackCopies() throws Exception {
        var phrases = new BundledFixedPhrases();
        var field = PetWindow.class.getDeclaredField("INTERACTION_BUBBLE_LINES");
        field.setAccessible(true);
        assertEquals(Set.of((String[]) field.get(null)), phrases.texts());
        assertEquals(6, phrases.texts().size());
        for (String text : phrases.texts()) {
            Path copy = ((FileTtsAudioResult) phrases.render(BundledFixedPhrases.identity(text), directory)
                    .get(3, TimeUnit.SECONDS)).getAudioFile();
            byte[] wav = Files.readAllBytes(copy);
            assertDoesNotThrow(() -> FishAudioClient.validateWav(wav));
            Files.delete(copy);
        }
        assertFalse(phrases.containsText("任意聊天正文。"));
        assertFalse(phrases.containsIdentity(BundledFixedPhrases.identity("别戳啦，我在呢。")
                .replace("s2.1-pro-free", "drama-3")));
        assertEmpty();
    }

    @Test
    void resourcesLoadFromAJarWithoutARepositoryOrExtractedCache() throws Exception {
        Path jar = directory.resolve("voice.jar");
        try (var output = new JarOutputStream(Files.newOutputStream(jar))) {
            String manifest;
            try (InputStream input = getClass().getResourceAsStream("/bundled/voice/manifest.properties")) {
                manifest = new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            }
            java.util.List<String> names = new java.util.ArrayList<>();
            names.add("manifest.properties");
            for (String line : manifest.split("\\n")) {
                if (line.matches("clip\\.\\d+\\.key=[0-9a-f]{64}")) names.add(line.substring(line.indexOf('=') + 1) + ".wav");
            }
            assertEquals(7, names.size());
            for (String name : names) {
                output.putNextEntry(new JarEntry("bundled/voice/" + name));
                try (InputStream input = getClass().getResourceAsStream("/bundled/voice/" + name)) { input.transferTo(output); }
                output.closeEntry();
            }
        }
        try (var loader = new URLClassLoader(new java.net.URL[]{jar.toUri().toURL()}, null)) {
            var phrases = new BundledFixedPhrases(path -> loader.getResourceAsStream(path.substring(1)));
            Path copy = ((FileTtsAudioResult) phrases.render(BundledFixedPhrases.identity("别戳啦，我在呢。"), directory)
                    .get(3, TimeUnit.SECONDS)).getAudioFile();
            assertTrue(Files.size(copy) > 44);
            Files.delete(copy);
        }
    }

    @Test
    void corruptOrMissingAudioFailsWithoutDeliveringOrCreatingPlaybackFiles() throws Exception {
        var corrupt = new BundledFixedPhrases(path -> {
            InputStream input = getClass().getResourceAsStream(path);
            if (!path.endsWith(".wav")) return input;
            try (input) {
                byte[] bytes = input.readAllBytes(); bytes[bytes.length - 1] ^= 1;
                return new ByteArrayInputStream(bytes);
            } catch (java.io.IOException error) { throw new RuntimeException(error); }
        });
        assertThrows(ExecutionException.class, () -> corrupt.render(BundledFixedPhrases.identity("别戳啦，我在呢。"), directory)
                .get(3, TimeUnit.SECONDS));
        var missing = new BundledFixedPhrases(path -> path.endsWith(".wav") ? null : getClass().getResourceAsStream(path));
        assertThrows(ExecutionException.class, () -> missing.render(BundledFixedPhrases.identity("别戳啦，我在呢。"), directory)
                .get(3, TimeUnit.SECONDS));
        assertEmpty();
    }

    @Test
    void cancellationWhileLoadingNeverLeavesALatePlaybackCopy() throws Exception {
        var opened = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var closed = new CountDownLatch(1);
        var phrases = new BundledFixedPhrases(path -> {
            if (!path.endsWith(".wav")) return getClass().getResourceAsStream(path);
            opened.countDown();
            try { if (!release.await(3, TimeUnit.SECONDS)) throw new AssertionError("Resource load was not released"); }
            catch (InterruptedException error) { throw new RuntimeException(error); }
            return new FilterInputStream(getClass().getResourceAsStream(path)) {
                @Override public void close() throws java.io.IOException { super.close(); closed.countDown(); }
            };
        });
        var pending = phrases.render(BundledFixedPhrases.identity("别戳啦，我在呢。"), directory);
        try {
            assertTrue(opened.await(3, TimeUnit.SECONDS));
            assertTrue(pending.cancel(true));
        } finally { release.countDown(); }
        assertTrue(closed.await(3, TimeUnit.SECONDS));
        assertEmpty();
    }

    @Test
    void finiteClientKeepsDynamicUnavailableErrorsAndRejectsUnknownFixedText() {
        var cause = new VoiceSynthesisException("Dynamic speech is not configured");
        var client = new BundledVoiceClient(cause);
        var request = new TtsRequest("别戳啦，我在呢。", "zh", BundledFixedPhrases.profile());
        assertSame(cause, assertThrows(java.util.concurrent.CompletionException.class,
                () -> client.synthesize(request).join()).getCause());
        assertThrows(java.util.concurrent.CompletionException.class, () -> client.synthesizeFixedPhraseStream(
                new TtsRequest("任意聊天正文。", "zh", BundledFixedPhrases.profile()), audio -> fail("Unexpected audio")).join());
    }

    private void assertEmpty() throws Exception {
        try (var files = Files.list(directory)) { assertEquals(0, files.count()); }
    }
}
