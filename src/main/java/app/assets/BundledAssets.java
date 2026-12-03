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
                    var digest = algorithm(); long count = 0;
                    try (InputStream input = source.apply(entry.name)) {
                        if (input == null) throw new IOException("Missing bundled resource: " + entry.name);
                        try (OutputStream output = Files.newOutputStream(target, CREATE_NEW, WRITE)) {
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
                    receipt.setProperty("mtime." + number, Files.getLastModifiedTime(target, NOFOLLOW_LINKS).toString());
                }
                try (OutputStream out = Files.newOutputStream(staging.resolve(".ready.properties"), CREATE_NEW, WRITE)) {
                    receipt.store(out, "Verified bundle cache metadata");
                }
                if (Files.exists(root, NOFOLLOW_LINKS))
                    Files.move(root, cache.resolve(id + ".previous-" + UUID.randomUUID()), StandardCopyOption.ATOMIC_MOVE);
                Files.move(staging, root, StandardCopyOption.ATOMIC_MOVE);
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
            if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return false;
            Path marker = root.resolve(".ready.properties");
            if (!Files.isRegularFile(marker, NOFOLLOW_LINKS) || Files.size(marker) > MAX_INDEX) return false;
            Properties receipt = new Properties();
            try (InputStream input = Files.newInputStream(marker)) { receipt.load(input); }
            if (!id.equals(receipt.getProperty("index"))) return false;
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
