package app.ui.chat;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;

/** Only curated local UI data is read; plugin scripts, fonts and voice clips are never loaded. */
final class WorkbenchAssets {
    private static final Set<String> KEYS = Set.of("new-session", "folder-open", "folder-closed", "brand", "refresh", "more", "settings-bat",
            "memory", "reset-watch", "add-project", "read-only", "avatar");
    private final Path root;
    private final Properties manifest = new Properties();
    private final Map<String, Optional<Path>> verified = new HashMap<>();

    WorkbenchAssets(Path directory) {
        root = directory.toAbsolutePath().normalize();
        try (InputStream input = Files.newInputStream(root.resolve("theme.properties"))) { manifest.load(input); }
        catch (Exception unavailable) { manifest.clear(); }
    }
    static WorkbenchAssets local() {
        String override = System.getProperty("closure.workbenchThemeDirectory");
        return new WorkbenchAssets(override == null || override.isBlank()
                ? app.assets.BundledAssets.directory("theme").orElseGet(() -> Path.of(System.getProperty("user.home"), ".closure/assets/workbench/theme")) : Path.of(override));
    }
    static WorkbenchAssets accents() {
        String override = System.getProperty("closure.workbenchThemeDirectory");
        return new WorkbenchAssets(override == null || override.isBlank()
                ? Path.of(System.getProperty("user.home"), ".closure/assets/workbench/accents") : Path.of(override));
    }

    static WorkbenchAssets portraits() {
        String override = System.getProperty("closure.workbenchAvatarDirectory");
        return new WorkbenchAssets(override == null || override.isBlank()
                ? Path.of(System.getProperty("user.home"), ".closure/assets/workbench/avatar") : Path.of(override));
    }

    // Only the explicitly selected square should reach the chat, even for a larger source PNG.
    Optional<BufferedImage> avatar() {
        return path("avatar").flatMap(file -> {
            try (var stream = Files.newInputStream(file);
                 var input = new MemoryCacheImageInputStream(stream)) {
                int x = Integer.parseInt(manifest.getProperty("avatar.x"));
                int y = Integer.parseInt(manifest.getProperty("avatar.y"));
                int size = Integer.parseInt(manifest.getProperty("avatar.size"));
                if (x < 0 || y < 0 || size < ChatStyles.AVATAR_SIZE || size > 512) return Optional.empty();
                var reader = ImageIO.getImageReadersByFormatName("png").next();
                try {
                    reader.setInput(input, true, true);
                    int width = reader.getWidth(0), height = reader.getHeight(0);
                    if (width > 4096 || height > 4096 || x > width - size || y > height - size) return Optional.empty();
                    var params = reader.getDefaultReadParam();
                    params.setSourceRegion(new Rectangle(x, y, size, size));
                    return Optional.of(reader.read(0, params));
                } finally {
                    reader.dispose();
                }
            } catch (java.io.IOException | RuntimeException invalid) {
                return Optional.empty();
            }
        });
    }

    synchronized Optional<Path> path(String key) {
        if (!KEYS.contains(key)) return Optional.empty();
        return verified.computeIfAbsent(key, this::verify);
    }
    private Optional<Path> verify(String key) {
        String file = manifest.getProperty("asset." + key + ".file", "");
        String hash = manifest.getProperty("asset." + key + ".sha256", "");
        String suffix = ".png";
        if (!file.equals(key + suffix) || !hash.matches("[0-9a-f]{64}")) return Optional.empty();
        try {
            Path asset = root.resolve(file).toRealPath();
            if (!asset.getParent().equals(root.toRealPath()) || Files.size(asset) > 1024 * 1024) return Optional.empty();
            String actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(asset)));
            return actual.equals(hash) ? Optional.of(asset) : Optional.empty();
        } catch (Exception unavailable) { return Optional.empty(); }
    }
}
