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
    @Test void missingLocalArtFallsBackWithoutThrowing() { assertTrue(new WorkbenchAssets(directory.resolve("missing")).path("brand").isEmpty()); }
}
