package app.ui.chat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import static org.junit.jupiter.api.Assertions.*;

class WorkbenchAssetsTest {
    @TempDir Path directory;
    @Test void portraitReadsOnlyTheDeclaredSquareOfAVerifiedPng() throws Exception {
        Path file = directory.resolve("avatar.png");
        var source = new java.awt.image.BufferedImage(160, 120, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        source.setRGB(15, 8, 0xffff0000);
        source.setRGB(98, 91, 0xff000000);
        javax.imageio.ImageIO.write(source, "png", file.toFile());
        var avatar = portrait("15", "8", "84").avatar().orElseThrow();
        assertEquals(84, avatar.getWidth());
        assertEquals(84, avatar.getHeight());
        assertEquals(0xffff0000, avatar.getRGB(0, 0));
        assertEquals(0xff000000, avatar.getRGB(83, 83));
        assertTrue(portrait("-1", "8", "84").avatar().isEmpty());
        assertTrue(portrait("15", "37", "84").avatar().isEmpty());
        assertTrue(portrait("2147483647", "0", "84").avatar().isEmpty());
        assertTrue(portrait("15", "8", "").avatar().isEmpty());
        var changed = portrait("15", "8", "84");
        Files.write(file, new byte[]{1, 2, 3});
        assertTrue(changed.avatar().isEmpty());
        assertTrue(portrait("15", "8", "84").avatar().isEmpty());
        assertTrue(new WorkbenchAssets(directory.resolve("missing")).avatar().isEmpty());
    }

    private WorkbenchAssets portrait(String x, String y, String size) throws Exception {
        byte[] bytes = Files.readAllBytes(directory.resolve("avatar.png"));
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        Files.writeString(directory.resolve("theme.properties"), """
                asset.avatar.file=avatar.png
                asset.avatar.sha256=%s
                avatar.x=%s
                avatar.y=%s
                avatar.size=%s
                """.formatted(hash, x, y, size));
        return new WorkbenchAssets(directory);
    }

    @Test void onlyCuratedNamesWithMatchingHashesCanBeLoaded() throws Exception {
        byte[] data="synthetic icon data".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(directory.resolve("new-session.png"),data);
        String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        Files.writeString(directory.resolve("theme.properties"),"asset.new-session.file=new-session.png\nasset.new-session.sha256="+hash+"\nasset.more.file=../outside.png\nasset.more.sha256="+hash+"\n");
        var assets=new WorkbenchAssets(directory);assertEquals(directory.resolve("new-session.png").toRealPath(),assets.path("new-session").orElseThrow());
        assertTrue(assets.path("more").isEmpty());assertTrue(assets.path("plugin-script").isEmpty());assertTrue(assets.path("coin").isEmpty());
        Files.write(directory.resolve("new-session.png"),new byte[]{1,2,3});assertTrue(new WorkbenchAssets(directory).path("new-session").isEmpty());
    }
    @Test void accentValidationIsIndependentPerIcon() throws Exception {
        byte[] bytes = "fixture".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        StringBuilder manifest = new StringBuilder();
        for (String key : java.util.List.of("memory", "reset-watch", "add-project", "read-only")) {
            Files.write(directory.resolve(key + ".png"), bytes);
            manifest.append("asset." + key + ".file=" + key + ".png\nasset." + key + ".sha256=" + hash + "\n");
        }
        Files.writeString(directory.resolve("theme.properties"), manifest);
        Files.writeString(directory.resolve("memory.png"), "damaged");
        var assets = new WorkbenchAssets(directory);
        assertTrue(assets.path("memory").isEmpty());
        for (String key : java.util.List.of("reset-watch", "add-project", "read-only")) {
            assertEquals(directory.resolve(key + ".png").toRealPath(), assets.path(key).orElseThrow());
        }
    }

    @Test void missingLocalArtFallsBackWithoutThrowing() { assertTrue(new WorkbenchAssets(directory.resolve("missing")).path("brand").isEmpty()); }
}
