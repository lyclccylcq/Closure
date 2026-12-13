package app.ui.chat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import static org.junit.jupiter.api.Assertions.*;

class WorkbenchAssetsTest {
    @TempDir Path directory;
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
