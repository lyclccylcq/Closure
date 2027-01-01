package app.platform;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Properties;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.*;

/** Login metadata lives outside both the application and the workspace. Call off the UI thread. */
public final class PlatformSessions {
    interface Vault {
        String read() throws IOException;
        void write(String value) throws IOException;
        void clear() throws IOException;
    }

    public static final class Unavailable extends RuntimeException {
        private Unavailable() { super("无法访问本机登录记录，请检查钥匙串与目录权限。"); }
    }

    public record Restored(String server, Evolve evolve, Logos logos) {
        public boolean expired() { return evolve == null && logos == null; }
        @Override public String toString() { return "Restored[redacted]"; }
    }

    private static final Base64.Encoder ENCODE = Base64.getUrlEncoder().withoutPadding();
    private static final Object EVOLVE_LOCK = new Object(), LOGOS_LOCK = new Object();
    private final boolean training;
    private final Path directory, file;
    private final Vault vault;
    private final Object lock;

    // Source builds and tests must never implicitly access the installed user's credentials.
    public static PlatformSessions local(boolean training) {
        if (!System.getProperty("os.name", "").startsWith("Mac")
                || System.getProperty("jpackage.app-path") == null) return null;
        return new PlatformSessions(Path.of(System.getProperty("user.home"), ".closure", "accounts"),
                training, new PlatformKeychain("com.closure.desktop.platform." + (training ? "evolve" : "logos")));
    }

    PlatformSessions(Path directory, boolean training, Vault vault) {
        this.training = training;
        this.directory = directory;
        this.file = directory.resolve(training ? "evolve.properties" : "logos.properties");
        this.vault = vault;
        this.lock = training ? EVOLVE_LOCK : LOGOS_LOCK;
    }

    private void checkPaths() throws IOException {
        if (Files.isSymbolicLink(directory.getParent()) || Files.isSymbolicLink(directory)
                || Files.isSymbolicLink(file)) throw new IOException();
    }

    // Bind the Keychain item to the exact platform, server and expiry. Editing a local
    // address must never cause the saved bearer token to be sent to a different host.
    private String binding(byte[] settings) {
        try {
            var hash = MessageDigest.getInstance("SHA-256");
            hash.update((byte) (training ? 1 : 0));
            return ENCODE.encodeToString(hash.digest(settings));
        } catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    public void remember(Evolve session) {
        if (!training) throw new IllegalArgumentException();
        save(session.client(), "", 0);
    }

    public void remember(Logos session) {
        if (training) throw new IllegalArgumentException();
        save(session.client(), session.username(), session.expiresAt());
    }

    private void save(PlatformClient client, String username, long expiry) {
        byte[] settings = ("server=" + client.server() + "\nexpiresAt=" + expiry + "\n").getBytes(UTF_8);
        String record = binding(settings) + "." + ENCODE.encodeToString(client.credential().getBytes(UTF_8))
                + "." + ENCODE.encodeToString(username.getBytes(UTF_8));
        synchronized (lock) {
            try {
                checkPaths();
                if (settings.length > 4096) throw new IOException();
                var ownerOnly = PosixFilePermissions.fromString("rwx------");
                Files.createDirectories(directory, PosixFilePermissions.asFileAttribute(ownerOnly));
                Files.setPosixFilePermissions(directory, ownerOnly);
                Path temporary = Files.createTempFile(directory, ".login-", ".tmp",
                        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
                try {
                    Files.write(temporary, settings);
                    vault.write(record);
                    try {
                        Files.move(temporary, file, ATOMIC_MOVE, REPLACE_EXISTING);
                    } catch (IOException failed) {
                        vault.clear();
                        throw failed;
                    }
                } finally { Files.deleteIfExists(temporary); }
            } catch (IOException | SecurityException e) { throw new Unavailable(); }
        }
    }

    public Restored restore() {
        return restore(System.currentTimeMillis());
    }

    Restored restore(long now) {
        synchronized (lock) {
            try {
                checkPaths();
                if (Files.notExists(file, NOFOLLOW_LINKS)) return null;
                if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.size(file) > 4096)
                    throw new IOException();
                byte[] settings = Files.readAllBytes(file);
                String secret = vault.read();
                if (secret == null) {
                    Files.deleteIfExists(file);
                    return null;
                }
                String[] parts = secret.split("\\.", -1);
                if (parts.length != 3 || !binding(settings).equals(parts[0])) throw new IOException();
                var properties = new Properties();
                properties.load(new ByteArrayInputStream(settings));
                String server = properties.getProperty("server");
                long expiresAt = Long.parseLong(properties.getProperty("expiresAt"));
                if (!training && expiresAt <= Math.max(now, System.currentTimeMillis())) {
                    clear();
                    return new Restored(server, null, null);
                }
                String token = new String(Base64.getUrlDecoder().decode(parts[1]), UTF_8);
                if (training) return new Restored(server, new Evolve(server, token), null);
                String user = new String(Base64.getUrlDecoder().decode(parts[2]), UTF_8);
                return new Restored(server, null, new Logos(server, token, user, expiresAt));
            } catch (IOException | IllegalArgumentException | SecurityException | PlatformClient.Problem e) {
                throw new Unavailable();
            }
        }
    }

    public void clear() {
        synchronized (lock) {
            try {
                checkPaths();
                // Remove the restore entry even if the system Keychain is locked.
                Files.deleteIfExists(file);
                vault.clear();
            } catch (IOException | SecurityException e) { throw new Unavailable(); }
        }
    }
}
