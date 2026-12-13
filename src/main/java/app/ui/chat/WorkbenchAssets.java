package app.ui.chat;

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
            "memory", "reset-watch", "add-project", "read-only");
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
