package app.service;

import app.service.ChatProjectMaterials.Source;
import app.service.ChatProjectMaterials.Target;
import app.service.ChatProjectProposal.Edit;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.*;
import static java.nio.file.StandardOpenOption.READ;
import static java.nio.file.StandardOpenOption.WRITE;

/** A checked, existing local file. Instances and original bytes never leave the execution service. */
final class ChatProjectFile {
    static final class Changed extends IOException { }
    static final class Stopped extends IOException { }
    static final class Uncertain extends IOException { }

    private record Rights(int uid, int gid, int mode) { }
    private record Metadata(Object key, FileTime changed, Rights rights) {
        static Metadata read(Path path) throws IOException {
            var a = Files.readAttributes(path, "unix:fileKey,ctime,uid,gid,mode,nlink,isRegularFile", NOFOLLOW_LINKS);
            int mode = (Integer)a.get("mode");
            if (!Boolean.TRUE.equals(a.get("isRegularFile")) || !Integer.valueOf(1).equals(a.get("nlink"))
                    || a.get("fileKey") == null || a.get("ctime") == null
                    || (mode & 07000) != 0 || (mode & 0600) != 0600) throw new Changed();
            return new Metadata(a.get("fileKey"), (FileTime)a.get("ctime"),
                    new Rights((Integer)a.get("uid"), (Integer)a.get("gid"), mode));
        }
    }

    private final Target target;
    private final Metadata metadata;
    private final byte[] bytes;

    private ChatProjectFile(Target target, Metadata metadata, byte[] bytes) {
        this.target = target;
        this.metadata = metadata;
        this.bytes = bytes;
    }

    static ChatProjectFile capture(Source source) throws IOException {
        var target = source.target();
        byte[] data = target.read();
        var file = new ChatProjectFile(target, Metadata.read(target.location()), data);
        file.checkIdentity();
        return file;
    }

    Path project() { return target.project(); }
    int length() { return bytes.length; }
    byte[] original() { return bytes.clone(); }

    byte[] apply(List<Edit> edits) throws IOException {
        String text = new String(bytes, StandardCharsets.UTF_8);
        String bom = text.startsWith("\uFEFF") ? "\uFEFF" : "";
        text = text.substring(bom.length());
        String separator = text.contains("\r\n") ? "\r\n" : text.contains("\r") ? "\r" : "\n";
        String rest = text.replace(separator, "");
        if (rest.contains("\n") || rest.contains("\r")) throw new IOException("混合换行的文件仅支持预览。");
        var lines = text.lines().toList();
        var output = new ArrayList<>(lines);
        int limit = lines.size();
        boolean terminated = text.endsWith(separator);
        for (Edit edit : edits.reversed()) {
            if (edit.first() < 1 || edit.before().isEmpty() || edit.last() > limit
                    || !lines.subList(edit.first() - 1, edit.last()).equals(edit.before())) throw new Changed();
            if (edit.last() == lines.size() && edit.after().isEmpty()) terminated = true;
            output.subList(edit.first() - 1, edit.last()).clear();
            output.addAll(edit.first() - 1, edit.after());
            limit = edit.first() - 1;
        }
        String body = String.join(separator, output) + (terminated ? separator : "");
        if (body.isBlank() || !body.lines().toList().equals(output)) throw new Changed();
        ChatProjectPolicy.text(body);
        byte[] result = (bom + body).getBytes(StandardCharsets.UTF_8);
        if (result.length > ChatProjectMaterials.MAX_FILE || Arrays.equals(bytes, result)) throw new Changed();
        return result;
    }

    private void checkIdentity() throws IOException {
        try {
            target.checkIdentity();
            if (!metadata.equals(Metadata.read(target.location()))) throw new Changed();
        } catch (IOException | RuntimeException stale) { throw new Changed(); }
    }

    boolean unchanged() {
        try {
            checkIdentity();
            return Arrays.equals(target.read(), bytes);
        } catch (IOException | RuntimeException changed) { return false; }
    }

    private FileChannel open() throws IOException {
        checkIdentity();
        return FileChannel.open(target.location(), READ, WRITE, NOFOLLOW_LINKS);
    }

    private static FileLock lock(FileChannel file) throws IOException {
        try {
            var lock = file.tryLock();
            if (lock == null) throw new Changed();
            return lock;
        } catch (OverlappingFileLockException busy) { throw new Changed(); }
    }

    private static void verifyBytes(FileChannel file, byte[] expected) throws IOException {
        var buffer = ByteBuffer.allocate(expected.length);
        file.position(0);
        if (file.size() != expected.length) throw new Changed();
        while (buffer.hasRemaining()) if (file.read(buffer) <= 0) throw new Changed();
        if (file.size() != expected.length || !Arrays.equals(buffer.array(), expected)) throw new Changed();
    }

    void verify() throws IOException {
        try (var file = open(); var ignored = lock(file)) {
            verifyBytes(file, bytes);
            checkIdentity();
        }
    }

    /** Private staging under the same parent. No fallback to truncating the target. */
    private final class Stage implements AutoCloseable {
        final Path folder;
        final Path pending;
        private final Object key;
        private Object copyKey;

        Stage() throws IOException {
            checkIdentity();
            folder = Files.createTempDirectory(target.location().getParent(), ".closure-edit-",
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            pending = folder.resolve("content");
            key = directoryKey();
        }

        private Object directoryKey() throws IOException {
            var info = Files.readAttributes(folder, BasicFileAttributes.class, NOFOLLOW_LINKS);
            if (!info.isDirectory() || info.fileKey() == null || !folder.equals(folder.toRealPath())) throw new Changed();
            return info.fileKey();
        }

        private void checkFolder() throws IOException {
            if (!key.equals(directoryKey())) throw new Changed();
        }

        Metadata prepare(byte[] result) throws IOException {
            checkIdentity();
            checkFolder();
            Files.copy(target.location(), pending, COPY_ATTRIBUTES, NOFOLLOW_LINKS);
            copyKey = Files.readAttributes(pending, BasicFileAttributes.class, NOFOLLOW_LINKS).fileKey();
            var copied = Metadata.read(pending);
            if (!copied.rights().equals(metadata.rights()) || copied.key().equals(metadata.key())) throw new Changed();
            try (var channel = FileChannel.open(pending, READ, WRITE, NOFOLLOW_LINKS)) {
                verifyBytes(channel, bytes);
                checkFolder();
                if (!copied.equals(Metadata.read(pending))) throw new Changed();
                channel.truncate(0);
                ByteBuffer buffer = ByteBuffer.wrap(result);
                while (buffer.hasRemaining()) if (channel.write(buffer) <= 0) throw new IOException();
                channel.force(true);
                verifyBytes(channel, result);
            }
            var ready = Metadata.read(pending);
            if (!ready.rights().equals(metadata.rights()) || !copied.key().equals(ready.key())) throw new Changed();
            return ready;
        }

        @Override public void close() throws IOException {
            checkFolder();
            try {
                var current = Files.readAttributes(pending, BasicFileAttributes.class, NOFOLLOW_LINKS);
                if (copyKey == null || !copyKey.equals(current.fileKey())) throw new Changed();
                Files.delete(pending);
            } catch (java.nio.file.NoSuchFileException absent) {
                // Already moved or no copy was made.
            }
            Files.delete(folder);
        }
    }

    ChatProjectFile replace(byte[] result, BooleanSupplier cancelled) throws IOException {
        boolean attempted = false, moved = false;
        try (var stage = new Stage()) {
            var ready = stage.prepare(result);
            // Copying or opening a second handle during a POSIX lock can release it on close.
            try (var file = open(); var ignored = lock(file)) {
                if (cancelled.getAsBoolean()) throw new Stopped();
                stage.checkFolder();
                if (!ready.equals(Metadata.read(stage.pending))) throw new Changed();
                try (var staged = FileChannel.open(stage.pending, READ, NOFOLLOW_LINKS)) {
                    verifyBytes(staged, result);
                }
                verifyBytes(file, bytes);
                if (!ready.equals(Metadata.read(stage.pending))) throw new Changed();
                checkIdentity();
                attempted = true;
                Files.move(stage.pending, target.location(), ATOMIC_MOVE, REPLACE_EXISTING);
                moved = true;
            }
            var updated = target.replaced(ready.key(), result);
            var installed = Metadata.read(updated.location());
            if (!installed.key().equals(ready.key()) || !installed.rights().equals(metadata.rights()))
                throw new Uncertain();
            return new ChatProjectFile(updated, installed, result);
        } catch (IOException | RuntimeException failure) {
            if (moved) throw new Uncertain();
            if (attempted) {
                try { verify(); }
                catch (IOException | RuntimeException unverified) { throw new Uncertain(); }
            }
            throw failure;
        }
    }
}
