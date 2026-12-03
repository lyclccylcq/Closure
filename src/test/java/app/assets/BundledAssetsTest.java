package app.assets;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class BundledAssetsTest {
    @TempDir Path temp;
    private final byte[] payload = "public synthetic artwork".getBytes(java.nio.charset.StandardCharsets.UTF_8);
    private byte[] index(String... paths) throws Exception {
        StringBuilder value = new StringBuilder("format=1\nfile.count=" + paths.length + "\n");
        for (int i = 0; i < paths.length; i++)
            value.append("file.").append(i).append(".path=").append(paths[i]).append("\nfile.").append(i)
                    .append(".size=").append(payload.length).append("\nfile.").append(i).append(".sha256=")
                    .append(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload))).append('\n');
        return value.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }
    private String hash(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
    @Test void firstInstallVerifiesBytesAndCachedUseDoesNotReadMediaAgain() throws Exception {
        var reads = new AtomicInteger(); var data = index("pet/page.png");
        Path first = BundledAssets.install(data, name -> { reads.incrementAndGet(); return new ByteArrayInputStream(payload); }, temp);
        assertArrayEquals(payload, Files.readAllBytes(first.resolve("pet/page.png"))); assertEquals(1, reads.get());
        Path second = BundledAssets.install(data, name -> { fail("Valid cache must not reopen media"); return null; }, temp);
        assertEquals(first, second); assertEquals(1, reads.get());
    }
    @Test void damagedOrMissingCacheIsRebuiltWithoutChangingOtherUserAssets() throws Exception {
        Path user = temp.resolve("personal/model.properties"); Files.createDirectories(user.getParent()); Files.writeString(user, "user");
        byte[] data = index("pet/page.png"); Path first = BundledAssets.install(data, name -> new ByteArrayInputStream(payload), temp.resolve("cache"));
        for (int i = 0; i < 3; i++) {
            Files.writeString(first.resolve("pet/page.png"), "bad");
            Path next = BundledAssets.install(data, name -> new ByteArrayInputStream(payload), temp.resolve("cache"));
            assertEquals(first, next); assertArrayEquals(payload, Files.readAllBytes(next.resolve("pet/page.png")));
            assertEquals("user", Files.readString(user));
            try (var paths = Files.list(temp.resolve("cache"))) {
                assertEquals(1, paths.filter(p -> p.getFileName().toString().contains(".previous-")).count());
            }
        }
    }
    @Test void unsafeNamesSizesAndHashesFailBeforeResourceRead() throws Exception {
        for (String path : List.of("../escape", "/absolute", "pet/../escape", "pet//file", "pet/./file", "C:/file", "pet/")) {
            byte[] data = index(path);
            assertThrows(IOException.class, () -> BundledAssets.install(data, name -> { fail("Unsafe path read"); return null; }, temp));
        }
        String text = new String(index("pet/page.png"), java.nio.charset.StandardCharsets.UTF_8);
        for (String bad : List.of(text.replace("file.count=1", "file.count=999"), text.replace("file.0.size=" + payload.length, "file.0.size=999999999"), text.replace("format=1", "format=9")))
            assertThrows(IOException.class, () -> BundledAssets.install(bad.getBytes(), name -> null, temp));
    }
    @Test void incompleteOrCorruptClasspathInputNeverPublishesReadyCache() throws Exception {
        byte[] data = index("pet/page.png");
        for (byte[] invalid : new byte[][]{new byte[0], new byte[payload.length], Arrays.copyOf(payload, payload.length + 1)}) {
            assertThrows(IOException.class, () -> BundledAssets.install(data, name -> new ByteArrayInputStream(invalid), temp));
        }
        assertThrows(IOException.class, () -> BundledAssets.install(data, name -> null, temp));
        try (var paths = Files.walk(temp)) { assertFalse(paths.anyMatch(p -> p.getFileName().toString().equals(".ready.properties"))); }
    }
    @Test void symbolicBundleRootIsRejectedRatherThanWrittenThrough() throws Exception {
        byte[] data = index("pet/page.png"); String id=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        Path outside=Files.createDirectory(temp.resolve("outside")); Path cache=Files.createDirectory(temp.resolve("cache"));
        Files.createSymbolicLink(cache.resolve(id), outside);
        assertThrows(IOException.class, () -> BundledAssets.install(data, name -> new ByteArrayInputStream(payload), cache));
        assertFalse(Files.exists(outside.resolve("pet")));
    }
    @Test void onePageRepairReadsOnlyItsResourceAndRejectsExternalAndSymbolicTargets() throws Exception {
        byte[] data = index("pet/first.png", "pet/second.png"); Path cache = temp.resolve("cache");
        Path root = BundledAssets.install(data, name -> new ByteArrayInputStream(payload), cache);
        Path page = root.resolve("pet/first.png"), other = root.resolve("pet/second.png");
        var otherTime = Files.getLastModifiedTime(other); byte[] damaged = payload.clone(); damaged[0] ^= 1;
        var originalTime = Files.getLastModifiedTime(page); Files.write(page, damaged); Files.setLastModifiedTime(page, originalTime);
        var reads = new AtomicInteger();
        assertTrue(BundledAssets.repair(data, name -> {
            assertEquals("pet/first.png", name); reads.incrementAndGet(); return new ByteArrayInputStream(payload);
        }, cache, page, hash(payload)));
        assertEquals(1, reads.get()); assertArrayEquals(payload, Files.readAllBytes(page));
        assertEquals(otherTime, Files.getLastModifiedTime(other));
        BundledAssets.install(data, name -> { fail("Page receipt must allow cache reuse"); return null; }, cache);
        Path external = temp.resolve("personal.png"); Files.write(external, damaged);
        assertFalse(BundledAssets.repair(data, name -> { fail("External resource read"); return null; }, cache, external, hash(payload)));
        assertArrayEquals(damaged, Files.readAllBytes(external));
        Files.delete(page); Files.createSymbolicLink(page, external);
        assertThrows(IOException.class, () -> BundledAssets.repair(data, name -> new ByteArrayInputStream(payload), cache, page, hash(payload)));
        assertArrayEquals(damaged, Files.readAllBytes(external));
    }
    @Test void corruptRepairSourceDoesNotReplaceCacheAndUnknownBackupAdditionsArePreserved() throws Exception {
        byte[] data = index("pet/page.png"); Path cache = temp.resolve("cache");
        Path root = BundledAssets.install(data, name -> new ByteArrayInputStream(payload), cache);
        Path page = root.resolve("pet/page.png"); Files.writeString(page, "broken");
        assertThrows(IOException.class, () -> BundledAssets.repair(data, name -> new ByteArrayInputStream(new byte[0]), cache, page, hash(payload)));
        assertEquals("broken", Files.readString(page));
        BundledAssets.install(data, name -> new ByteArrayInputStream(payload), cache);
        Path backup;
        try (var paths = Files.list(cache)) { backup = paths.filter(p -> p.getFileName().toString().contains(".previous-")).findFirst().orElseThrow(); }
        Path personal = backup.resolve("personal.txt"); Files.writeString(personal, "preserved");
        Files.writeString(page, "broken again"); BundledAssets.install(data, name -> new ByteArrayInputStream(payload), cache);
        assertEquals("preserved", Files.readString(personal));
    }
    @Test void explicitExternalModelCorruptionIsNeverRepaired() throws Exception {
        Path external = app.character.animation.sprite.SpriteFixtures.create(temp.resolve("personal-model"));
        var model = app.character.animation.sprite.SpriteModel.load(external);
        Path page = external.resolve("idle-0.png"); byte[] damaged = Files.readAllBytes(page); damaged[0] ^= 1;
        Files.write(page, damaged);
        assertThrows(IllegalArgumentException.class, () -> model.frame("idle", 0));
        assertArrayEquals(damaged, Files.readAllBytes(page));
    }
    @Test void shippedIndexAndAllPayloadsAreCompleteAndContainTheRealTwelveClipModel() throws Exception {
        String previousHome = System.getProperty("user.home"); System.setProperty("user.home", temp.toString());
        try (InputStream input=BundledAssets.class.getResourceAsStream("/bundled/art/index.properties")) {
            assertNotNull(input); byte[] data=input.readAllBytes(); Properties properties=new Properties(); properties.load(new ByteArrayInputStream(data));
            assertEquals("72", properties.getProperty("file.count"));
            Path cache = temp.resolve(".closure/assets/bundled");
            Path root=BundledAssets.install(data, name -> BundledAssets.class.getResourceAsStream("/bundled/art/"+name), cache);
            var model=app.character.animation.sprite.SpriteModel.load(root.resolve("pet"));
            assertFalse(model.synthetic()); assertEquals(30, model.fps());
            int frames=0;
            for(String name:app.character.animation.sprite.SpriteModel.CLIPS){ frames+=model.frames(name); assertTrue(model.frame(name,0).getWidth()>0); }
            assertEquals(852,frames); assertTrue(Files.isRegularFile(root.resolve("theme/settings-bat.png")));
            assertTrue(Files.isRegularFile(root.resolve("mascot/idle.properties")));
            Properties manifest = new Properties();
            try (InputStream stream = Files.newInputStream(root.resolve("pet/model.properties"))) { manifest.load(stream); }
            Path page = root.resolve("pet").resolve(manifest.getProperty("talk.page.1"));
            Path other = root.resolve("theme/settings-bat.png"); var otherTime = Files.getLastModifiedTime(other);
            byte[] original = Files.readAllBytes(page), damaged = original.clone(); damaged[0] ^= 1;
            var originalTime = Files.getLastModifiedTime(page); Files.write(page, damaged); Files.setLastModifiedTime(page, originalTime);
            assertEquals(root.resolve("pet"), BundledAssets.directory("pet").orElseThrow());
            assertTrue(model.frame("talk", 16).getWidth() > 0);
            assertArrayEquals(original, Files.readAllBytes(page)); assertEquals(otherTime, Files.getLastModifiedTime(other));
            model.clearCache(); Files.delete(page); assertTrue(model.frame("talk", 16).getWidth() > 0);
            assertArrayEquals(original, Files.readAllBytes(page));
        } finally { System.setProperty("user.home", previousHome); }
    }
}
