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
    private byte[] index(String path) throws Exception {
        return ("format=1\nfile.count=1\nfile.0.path=" + path + "\nfile.0.size=" + payload.length
                + "\nfile.0.sha256=" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload)) + "\n")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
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
        Files.writeString(first.resolve("pet/page.png"), "bad");
        Path next = BundledAssets.install(data, name -> new ByteArrayInputStream(payload), temp.resolve("cache"));
        assertEquals(first, next); assertArrayEquals(payload, Files.readAllBytes(next.resolve("pet/page.png"))); assertEquals("user", Files.readString(user));
        try (var paths=Files.list(temp.resolve("cache"))) { assertTrue(paths.anyMatch(p -> p.getFileName().toString().contains(".previous-"))); }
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
    @Test void shippedIndexAndAllPayloadsAreCompleteAndContainTheRealTwelveClipModel() throws Exception {
        try (InputStream input=BundledAssets.class.getResourceAsStream("/bundled/art/index.properties")) {
            assertNotNull(input); byte[] data=input.readAllBytes(); Properties properties=new Properties(); properties.load(new ByteArrayInputStream(data));
            assertEquals("72", properties.getProperty("file.count"));
            Path root=BundledAssets.install(data, name -> BundledAssets.class.getResourceAsStream("/bundled/art/"+name), temp);
            var model=app.character.animation.sprite.SpriteModel.load(root.resolve("pet"));
            assertFalse(model.synthetic()); assertEquals(30, model.fps());
            int frames=0;
            for(String name:app.character.animation.sprite.SpriteModel.CLIPS){ frames+=model.frames(name); assertTrue(model.frame(name,0).getWidth()>0); }
            assertEquals(852,frames); assertTrue(Files.isRegularFile(root.resolve("theme/settings-bat.png")));
            assertTrue(Files.isRegularFile(root.resolve("mascot/idle.properties")));
        }
    }
}
