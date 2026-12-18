package app.coach;

import java.io.DataOutputStream;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(12)
class CoachBridgeTest {
    @TempDir Path temp;
    final LinkedBlockingQueue<Practice.Signal> events = new LinkedBlockingQueue<>();
    final LinkedBlockingQueue<Boolean> states = new LinkedBlockingQueue<>();

    @Test void privateFramesRequireStartOneProblemAndNoExtraContent() throws Exception {
        Path dir = temp.resolve("c");
        try (var server = new CoachBridge(dir, events::add, states::add)) {
            server.start();
            assertEquals(true, states.poll(3, TimeUnit.SECONDS));
            var endpoint = UnixDomainSocketAddress.of(dir.resolve("coach.sock"));
            for (String bad : new String[]{"{\"problem\":\"demo\",\"event\":\"START\"}",
                    "{\"problem\":\"demo\",\"event\":\"EDIT\",\"code\":\"abc\"}",
                    "{\"problem\":\"another\",\"event\":\"EDIT\"}", "{\"problem\":\"demo\",\"event\":\"EVIL\"}",
                    "x".repeat(513)}) {
                try (var peer = SocketChannel.open(endpoint)) {
                    var in = Channels.newInputStream(peer);
                    var out = new DataOutputStream(Channels.newOutputStream(peer));
                    for (String event : new String[]{"START", "EDIT", "RUN", "WRONG"}) {
                        send(out, "{\"problem\":\"demo\",\"event\":\"" + event + "\"}");
                        assertEquals(1, in.read());
                        assertEquals(event, events.poll(2, TimeUnit.SECONDS).event().name());
                    }
                    send(out, bad);
                    assertEquals(Practice.Event.END, events.poll(2, TimeUnit.SECONDS).event());
                }
            }
            try (var peer = SocketChannel.open(endpoint)) {
                send(new DataOutputStream(Channels.newOutputStream(peer)), "{\"problem\":\"demo\",\"event\":\"EDIT\"}");
                assertEquals(-1, Channels.newInputStream(peer).read());
                assertTrue(events.isEmpty());
            }
        }
        assertEquals(false, states.poll(3, TimeUnit.SECONDS));
        assertFalse(Files.exists(dir.resolve("coach.sock")));
    }

    private static void send(DataOutputStream out, String json) throws Exception {
        byte[] bytes = json.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    @Test void refusesPublicDirectoryAndNeverReplacesAFile() throws Exception {
        Path dir = Files.createDirectory(temp.resolve("c"));
        var file = Files.writeString(dir.resolve("coach.sock"), "preserve");
        for (String mode : new String[]{"rwxr-xr-x", "rwx------"}) {
            Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString(mode));
            try (var server = new CoachBridge(dir, events::add, states::add)) {
                server.start();
                assertEquals(false, states.poll(3, TimeUnit.SECONDS));
            }
            assertEquals("preserve", Files.readString(file));
        }
    }
}
