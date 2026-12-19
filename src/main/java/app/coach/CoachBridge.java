package app.coach;

import java.io.*;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.concurrent.*;
import java.util.function.Consumer;
import static app.coach.Practice.Event.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Opt-in user-local server. One top-level document owns a connection until END or EOF. */
public final class CoachBridge implements AutoCloseable {
    private final Path folder;
    private final Consumer<Practice.Signal> receive;
    private final Thread worker;
    private final ScheduledThreadPoolExecutor expiry = new ScheduledThreadPoolExecutor(1,
            Thread.ofPlatform().daemon().name("practice-timeout").factory());

    public CoachBridge(Path folder, Consumer<Practice.Signal> receive, Consumer<Boolean> listening) {
        this.folder = folder;
        this.receive = receive;
        expiry.setRemoveOnCancelPolicy(true);
        worker = Thread.ofVirtual().name("practice-listener").unstarted(() -> {
            try { listen(listening); }
            catch (IOException | RuntimeException unavailable) { /* Only a fixed status is exposed. */ }
            finally {
                expiry.shutdownNow();
                listening.accept(false);
            }
        });
    }

    public void start() { worker.start(); }

    private void listen(Consumer<Boolean> state) throws IOException {
        var privateMode = PosixFilePermissions.fromString("rwx------");
        if (!Files.exists(folder, NOFOLLOW_LINKS)) {
            Files.createDirectory(folder, PosixFilePermissions.asFileAttribute(privateMode));
        }
        if (!Files.isDirectory(folder, NOFOLLOW_LINKS) ||
                !Files.getPosixFilePermissions(folder, NOFOLLOW_LINKS).equals(privateMode) ||
                !Files.getOwner(folder, NOFOLLOW_LINKS).equals(Files.getOwner(folder.getParent()))) {
            throw new IOException();
        }
        Path path = folder.resolve("coach.sock");
        try (var lockFile = FileChannel.open(folder.resolve("listener.lock"), NOFOLLOW_LINKS,
                     StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var lock = lockFile.tryLock();
             var server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            if (lock == null) return;
            if (Files.exists(path, NOFOLLOW_LINKS)) {
                if (((int) Files.getAttribute(path, "unix:mode", NOFOLLOW_LINKS) & 0170000) != 0140000)
                    throw new IOException();
                Files.delete(path); // Only a stale socket inside our locked, private directory.
            }
            server.bind(UnixDomainSocketAddress.of(path));
            try {
                state.accept(true);
                while (!Thread.currentThread().isInterrupted() && server.isOpen()) {
                    try (var peer = server.accept()) {
                        session(peer);
                    } catch (IOException | IllegalArgumentException invalid) {
                        // A bad or disconnected peer loses the session, never the whole desktop.
                    }
                }
            } finally { Files.deleteIfExists(path); }
        }
    }

    private void session(SocketChannel peer) throws IOException {
        var in = new DataInputStream(Channels.newInputStream(peer));
        var out = Channels.newOutputStream(peer);
        String slug = null;
        boolean sync = false, foreground = false;
        try {
            while (!Thread.currentThread().isInterrupted()) {
                var watchdog = expiry.schedule(() -> {
                    try { peer.close(); } catch (IOException ignored) { }
                }, 10, TimeUnit.SECONDS);
                try {
                    int size = in.readInt();
                    if (size < 1 || size > (sync && foreground ? 81920 : 512)) return;
                    byte[] bytes = new byte[size];
                    in.readFully(bytes);
                    var signal = Practice.Signal.parse(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
                    var event = signal.event();
                    if (size > 512 && event != SOURCE) return;
                    if (slug == null) {
                        if (!event.opens()) return;
                        sync = event == START_SYNC;
                        slug = signal.problem();
                    } else if (!slug.equals(signal.problem()) || event.opens()) return;
                    if (event == END || event.snapshot() && (!sync || !foreground)
                            || (event == EDITOR_FOCUS || event == EDITOR_BLUR) && !foreground) return;
                    if (event == ACTIVE) foreground = true;
                    if (event == BLUR || event == HIDDEN) foreground = false;
                    receive.accept(signal);
                    out.write(1);
                } finally { watchdog.cancel(false); }
            }
        } finally {
            if (slug != null) receive.accept(new Practice.Signal(slug, END));
        }
    }

    @Override public void close() { worker.interrupt(); }
}
