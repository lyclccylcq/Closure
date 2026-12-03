package app.assets;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.Function;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.*;

/** Versioned, verified classpath artwork; explicit user asset directories remain separate. */
public final class BundledAssets {
    private static final String PREFIX = "/bundled/art/";
    private static final int MAX_INDEX = 131_072, MAX_FILES = 128;
    private static final long MAX_FILE = 16_000_000, MAX_TOTAL = 200_000_000;
    private record Entry(String name, long size, String hash) { }
    private BundledAssets() { }

    public static Optional<Path> directory(String kind) {
        if (!Set.of("pet", "theme", "mascot").contains(kind)) throw new IllegalArgumentException("Unknown asset kind");
        try (InputStream stream = BundledAssets.class.getResourceAsStream(PREFIX + "index.properties")) {
            if (stream == null) return Optional.empty();
            byte[] index = stream.readNBytes(MAX_INDEX + 1);
            Path cache = Path.of(System.getProperty("user.home"), ".closure", "assets", "bundled");
            Path root = install(index, name -> BundledAssets.class.getResourceAsStream(PREFIX + name), cache);
            Path result = root.resolve(kind);
            return Files.isDirectory(result, NOFOLLOW_LINKS) ? Optional.of(result) : Optional.empty();
        } catch (IOException error) {
            throw new IllegalStateException("准备内置美术资源失败，请检查本机缓存目录。", error);
        }
    }

    static synchronized Path install(byte[] index, Function<String, InputStream> source, Path cache) throws IOException {
        List<Entry> entries = entries(index);
        String id = sha(index);
        Files.createDirectories(cache);
        if (Files.isSymbolicLink(cache)) throw new IOException("Symbolic asset cache");
        cache = cache.toRealPath();
        Path root = cache.resolve(id);
        if (valid(root, entries, id)) return root;
        Path lockFile = cache.resolve(".bundle.lock");
        try (FileChannel channel = FileChannel.open(lockFile, CREATE, WRITE, NOFOLLOW_LINKS);
             var lock = channel.lock()) {
            if (valid(root, entries, id)) return root;
            if (Files.isSymbolicLink(root)) throw new IOException("Symbolic bundle root");
            Path staging = Files.createTempDirectory(cache, ".extract-");
            try {
                Properties receipt = new Properties(); receipt.setProperty("index", id);
                for (int number = 0; number < entries.size(); number++) {
                    Entry entry = entries.get(number);
                    Path target = staging.resolve(entry.name);
                    Files.createDirectories(target.getParent());
                    copy(entry, source, target);
                    receipt.setProperty("mtime." + number, Files.getLastModifiedTime(target, NOFOLLOW_LINKS).toString());
                }
                try (OutputStream out = Files.newOutputStream(staging.resolve(".ready.properties"), CREATE_NEW, WRITE)) {
                    receipt.store(out, "Verified bundle cache metadata");
                }
                Path previous = null;
                if (Files.exists(root, NOFOLLOW_LINKS)) {
                    previous = cache.resolve(id + ".previous-" + UUID.randomUUID());
                    Files.move(root, previous, StandardCopyOption.ATOMIC_MOVE);
                }
                Files.move(staging, root, StandardCopyOption.ATOMIC_MOVE);
                pruneBackups(cache, entries, id, previous);
                System.out.println("CLOSURE_BUNDLED_ART_READY files=" + entries.size());
                return root;
            } finally {
                if (Files.exists(staging, NOFOLLOW_LINKS)) {
                    try (var paths = Files.walk(staging)) {
                        for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
                    }
                }
            }
        }
    }

    /** Repairs one indexed cache file; external paths are never written or installed. */
    public static boolean repair(Path file, String expectedHash) throws IOException {
        try (InputStream stream = BundledAssets.class.getResourceAsStream(PREFIX + "index.properties")) {
            if (stream == null) return false;
            return repair(stream.readNBytes(MAX_INDEX + 1),
                    name -> BundledAssets.class.getResourceAsStream(PREFIX + name),
                    Path.of(System.getProperty("user.home"), ".closure", "assets", "bundled"), file, expectedHash);
        }
    }

    static synchronized boolean repair(byte[] index, Function<String, InputStream> source,
                                       Path cache, Path file, String expectedHash) throws IOException {
        List<Entry> entries = entries(index); String id = sha(index);
        if (!Files.isDirectory(cache, NOFOLLOW_LINKS) || Files.isSymbolicLink(cache)) return false;
        cache = cache.toRealPath(); Path root = cache.resolve(id);
        Path target = file.toAbsolutePath().normalize(); int number = -1;
        for (int i = 0; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            if (root.resolve(entry.name).equals(target) && entry.hash.equals(expectedHash)) { number = i; break; }
        }
        if (number < 0) return false;
        try (FileChannel channel = FileChannel.open(cache.resolve(".bundle.lock"), CREATE, WRITE, NOFOLLOW_LINKS);
             var lock = channel.lock()) {
            Properties receipt = receipt(root, id);
            // Ancestors above the canonical cache may be data-directory aliases. Below it,
            // only real directories and the exact indexed leaf may participate in repair.
            Path parent = root;
            for (Path part : root.relativize(target.getParent())) {
                parent = parent.resolve(part);
                if (!Files.exists(parent, NOFOLLOW_LINKS)) Files.createDirectory(parent);
                if (!Files.isDirectory(parent, NOFOLLOW_LINKS)) throw new IOException("Unsafe repair directory");
            }
            if (Files.exists(target, NOFOLLOW_LINKS) && !Files.isRegularFile(target, NOFOLLOW_LINKS))
                throw new IOException("Unsafe repair target");
            Path replacement = target.resolveSibling(".repair-" + UUID.randomUUID());
            Path marker = root.resolve(".receipt-" + UUID.randomUUID());
            try {
                Entry entry = entries.get(number);
                copy(entry, source, replacement);
                receipt.setProperty("mtime." + number, Files.getLastModifiedTime(replacement, NOFOLLOW_LINKS).toString());
                try (OutputStream output = Files.newOutputStream(marker, CREATE_NEW, WRITE, NOFOLLOW_LINKS)) {
                    receipt.store(output, "Verified bundle cache metadata");
                }
                Files.move(replacement, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                Files.move(marker, root.resolve(".ready.properties"), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                System.out.println("CLOSURE_BUNDLED_ART_REPAIRED file=" + entry.name);
                return true;
            } finally {
                Files.deleteIfExists(replacement); Files.deleteIfExists(marker);
            }
        }
    }

    private static void copy(Entry entry, Function<String, InputStream> source, Path target) throws IOException {
        var digest = algorithm(); long count = 0;
        try (InputStream input = source.apply(entry.name)) {
            if (input == null) throw new IOException("Missing bundled resource: " + entry.name);
            try (OutputStream output = Files.newOutputStream(target, CREATE_NEW, WRITE, NOFOLLOW_LINKS)) {
                byte[] buffer = new byte[65_536]; int length;
                while ((length = input.read(buffer)) != -1) {
                    count += length;
                    if (count > entry.size) throw new IOException("Oversized bundled resource");
                    digest.update(buffer, 0, length); output.write(buffer, 0, length);
                }
            }
        }
        if (count != entry.size || !HexFormat.of().formatHex(digest.digest()).equals(entry.hash))
            throw new IOException("Bundled resource checksum differs: " + entry.name);
    }

    private static Properties receipt(Path root, String id) throws IOException {
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) throw new IOException("Unsafe bundle root");
        Path marker = root.resolve(".ready.properties");
        if (!Files.isRegularFile(marker, NOFOLLOW_LINKS) || Files.size(marker) > MAX_INDEX)
            throw new IOException("Missing bundle receipt");
        Properties receipt = new Properties();
        try (InputStream input = Files.newInputStream(marker, NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(MAX_INDEX + 1);
            if (bytes.length > MAX_INDEX) throw new IOException("Oversized bundle receipt");
            try { receipt.load(new ByteArrayInputStream(bytes)); }
            catch (IllegalArgumentException error) { throw new IOException("Invalid bundle receipt", error); }
        }
        if (!id.equals(receipt.getProperty("index"))) throw new IOException("Unknown bundle receipt");
        return receipt;
    }

    private static void pruneBackups(Path cache, List<Entry> entries, String id, Path keep) throws IOException {
        Set<String> allowed = new HashSet<>(Set.of(".ready.properties"));
        for (Entry entry : entries) {
            for (Path path = Path.of(entry.name); path != null; path = path.getParent())
                allowed.add(path.toString().replace('\\', '/'));
        }
        try (var backups = Files.newDirectoryStream(cache, id + ".previous-*")) {
            for (Path backup : backups) {
                if (backup.equals(keep) || !backup.getFileName().toString().substring(id.length() + 10)
                        .matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) continue;
                try { receipt(backup, id); } catch (IOException unrecognized) { continue; }
                boolean known;
                try (var paths = Files.walk(backup)) {
                    known = paths.filter(path -> !path.equals(backup)).allMatch(path ->
                            allowed.contains(backup.relativize(path).toString().replace('\\', '/')));
                }
                if (!known) continue; // Preserve unexpected user additions, including empty directories.
                try (var paths = Files.walk(backup)) {
                    for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
                }
            }
        }
    }

    private static List<Entry> entries(byte[] index) throws IOException {
        if (index.length == 0 || index.length > MAX_INDEX) throw new IOException("Invalid bundle index size");
        Properties data = new Properties();
        try { data.load(new ByteArrayInputStream(index)); }
        catch (IllegalArgumentException error) { throw new IOException("Invalid bundle properties", error); }
        try {
            if (!"1".equals(data.getProperty("format"))) throw new IllegalArgumentException();
            int count = Integer.parseInt(data.getProperty("file.count"));
            if (count < 1 || count > MAX_FILES) throw new IllegalArgumentException();
            List<Entry> result = new ArrayList<>(); Set<String> names = new HashSet<>(); long total = 0;
            for (int i = 0; i < count; i++) {
                String name = data.getProperty("file." + i + ".path", "");
                String hash = data.getProperty("file." + i + ".sha256", "");
                long size = Long.parseLong(data.getProperty("file." + i + ".size")); total += size;
                if (!name.matches("[a-zA-Z0-9_./-]+") || name.startsWith("/") || name.startsWith(".")
                        || Arrays.stream(name.split("/", -1)).anyMatch(value -> value.isBlank() || value.equals(".") || value.equals(".."))
                        || !names.add(name) || !hash.matches("[0-9a-f]{64}") || size < 0 || size > MAX_FILE || total > MAX_TOTAL)
                    throw new IllegalArgumentException();
                result.add(new Entry(name, size, hash));
            }
            return List.copyOf(result);
        } catch (RuntimeException error) { throw new IOException("Invalid bundle index", error); }
    }

    private static boolean valid(Path root, List<Entry> entries, String id) {
        try {
            Properties receipt = receipt(root, id);
            for (int i = 0; i < entries.size(); i++) {
                Entry entry = entries.get(i); Path target = root.resolve(entry.name);
                for (Path part = target; !part.equals(root); part = part.getParent())
                    if (Files.isSymbolicLink(part)) return false;
                if (!Files.isRegularFile(target, NOFOLLOW_LINKS) || Files.size(target) != entry.size
                        || !Files.getLastModifiedTime(target, NOFOLLOW_LINKS).toString().equals(receipt.getProperty("mtime." + i))) return false;
            }
            return true;
        } catch (IOException | RuntimeException error) { return false; }
    }

    private static MessageDigest algorithm() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (java.security.NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }
    private static String sha(byte[] bytes) { return HexFormat.of().formatHex(algorithm().digest(bytes)); }
}
