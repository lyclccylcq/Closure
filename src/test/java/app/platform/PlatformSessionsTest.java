package app.platform;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

public class PlatformSessionsTest {
    @TempDir Path temp;
    private static final String SERVER = "https://example.invalid";
    private static final String ACCESS = "synthetic-evolve-only";
    private static final String USER = "测试成员";
    private static final long EXPIRY = System.currentTimeMillis() + 3600000;

    private static final class Memory implements PlatformSessions.Vault {
        String value;
        boolean locked;
        @Override public String read() throws IOException {
            if (locked) throw new IOException(ACCESS);
            return value;
        }
        @Override public void write(String data) throws IOException {
            if (locked) throw new IOException(ACCESS);
            value = data;
        }
        @Override public void clear() throws IOException {
            if (locked) throw new IOException(ACCESS);
            value = null;
        }
    }

    /** An isolated namespace, used only from the macOS native test. */
    public static PlatformSessions nativeFixture(Path root, boolean training, UUID id) {
        return new PlatformSessions(root, training, new PlatformKeychain(
                "com.closure.desktop.platform.test." + id + (training ? ".evolve" : ".logos")));
    }

    @Test void separateSessionsSurviveRestartWithoutPuttingSecretsInTheFiles() throws Exception {
        Path dir = temp.resolve("accounts");
        var first = new Memory();
        var second = new Memory();
        var training = new PlatformSessions(dir, true, first);
        var study = new PlatformSessions(dir, false, second);
        assertNull(training.restore());
        assertFalse(Files.exists(dir));
        training.remember(new Evolve(SERVER, ACCESS));
        study.remember(new Logos(SERVER, PlatformClientTest.TOKEN, USER, EXPIRY));
        assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(dir)));
        try (var paths = Files.list(dir)) {
            var files = paths.toList();
            assertEquals(2, files.size());
            for (Path p : files) {
                assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(p)));
                String content = Files.readString(p);
                assertTrue(content.contains(SERVER));
                assertFalse(content.contains(ACCESS) || content.contains(PlatformClientTest.TOKEN)
                        || content.contains(USER) || content.contains(first.value) || content.contains(second.value));
            }
        }
        var evolve = new PlatformSessions(dir, true, first).restore();
        var logos = new PlatformSessions(dir, false, second).restore();
        assertEquals(SERVER, evolve.server());
        assertEquals(ACCESS, evolve.evolve().client().credential());
        assertNull(evolve.logos());
        assertEquals(USER, logos.logos().username());
        assertEquals(PlatformClientTest.TOKEN, logos.logos().client().credential());
        assertNull(logos.evolve());
        assertFalse(evolve.toString().contains(ACCESS));
        var expired = study.restore(EXPIRY);
        assertTrue(expired.expired());
        assertEquals(SERVER, expired.server());
        assertNull(study.restore());
        assertNull(second.value);
        assertFalse(Files.exists(dir.resolve("logos.properties")));
        assertNotNull(training.restore());
        training.clear();
        assertNull(first.value);
        assertNull(training.restore());
        training.clear();
    }

    @Test void editingTheServerOrSwappingAccountsCannotRedirectAStoredCredential() throws Exception {
        var one = new Memory();
        var two = new Memory();
        var training = new PlatformSessions(temp, true, one);
        training.remember(new Evolve(SERVER, ACCESS));
        new PlatformSessions(temp, false, two).remember(new Logos(SERVER, PlatformClientTest.TOKEN, USER, EXPIRY));
        assertThrows(PlatformSessions.Unavailable.class, () -> new PlatformSessions(temp, false, one).restore());
        var file = temp.resolve("evolve.properties");
        Files.writeString(file, Files.readString(file).replace(SERVER, "https://other.invalid"));
        assertThrows(PlatformSessions.Unavailable.class, training::restore);
        assertNotNull(one.value);
        Files.delete(file);
        Files.createSymbolicLink(file, temp.resolve("logos.properties"));
        assertThrows(PlatformSessions.Unavailable.class, training::restore);
        assertThrows(PlatformSessions.Unavailable.class, () -> training.remember(new Evolve(SERVER, ACCESS)));
        assertNotNull(new PlatformSessions(temp, false, two).restore());
    }

    @Test void aLockedStoreIsNotExpiryAndItsErrorNeverIncludesTheUnderlyingSecret() {
        var keychain = new Memory();
        var training = new PlatformSessions(temp, true, keychain);
        training.remember(new Evolve(SERVER, ACCESS));
        keychain.locked = true;
        var failure = assertThrows(PlatformSessions.Unavailable.class, training::restore);
        assertFalse(failure.toString().contains(ACCESS));
        assertNull(failure.getCause());
        assertThrows(PlatformSessions.Unavailable.class, () -> training.remember(new Evolve(SERVER, "replacement")));
        keychain.locked = false;
        assertEquals(ACCESS, training.restore().evolve().client().credential());
        keychain.locked = true;
        assertThrows(PlatformSessions.Unavailable.class, training::clear);
        keychain.locked = false;
        assertNull(training.restore());
    }

    @Test void rejectAnUnsafeOrOversizedRecordBeforeInvokingSecurity() {
        var vault = new PlatformKeychain("com.closure.desktop.platform.test." + UUID.randomUUID());
        assertThrows(IOException.class, () -> vault.write("line\nbreak"));
        assertThrows(IOException.class, () -> vault.write("x".repeat(1024)));
        assertThrows(IllegalArgumentException.class, () -> new PlatformKeychain("not a service"));
    }
}
