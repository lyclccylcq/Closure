package app.service;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

import static app.service.ChatProjectPolicy.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.READ;

/** One explicit directory selection. No directory walk or implicit project context. */
public final class ChatProjectMaterials {
    public static final int MAX_FILES = 6;
    public static final int MAX_BYTES = 20 * 1024;
    static final int MAX_FILE = 256 * 1024;
    private static final int MAX_LINES = 12_000;

    public enum Version {
        STAGED("已暂存"), WORKING("工作区");

        public final String label;
        Version(String label) { this.label = label; }
    }

    public record Change(Path repository, String path, Version version, char kind) { }

    @FunctionalInterface
    public interface DiffReader {
        String read(Change change) throws IOException;
    }

    private final Path selected;
    private final Path root;
    private final Object directoryId;

    public ChatProjectMaterials(Path directory) throws IOException {
        selected = directory.toAbsolutePath().normalize();
        if (selected.getParent() == null || Files.isSymbolicLink(selected)) throw unsafePath();
        path(selected.getFileName());
        root = selected.toRealPath();
        path(root.getFileName());
        directoryId = directoryIdentity(root);
    }

    public Path project() { return root; }

    public boolean sameProject(ChatProjectMaterials other) {
        return other != null && root.equals(other.root) && directoryId.equals(other.directoryId);
    }

    private static Object directoryIdentity(Path directory) throws IOException {
        var attr = Files.readAttributes(directory, BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (!attr.isDirectory() || attr.fileKey() == null) throw unsafePath();
        return attr.fileKey();
    }

    private void verifyDirectory() throws IOException {
        if (Files.isSymbolicLink(selected) || !selected.toRealPath().equals(root)
                || !directoryIdentity(root).equals(directoryId)) throw changed();
    }

    private record Stamp(List<Object> parents, Object key, FileTime modified, long length) { }

    private Stamp inspect(Path relative, boolean deletion) throws IOException {
        verifyDirectory();
        Path file = root;
        var parents = new ArrayList<>();
        for (int i = 0; i < relative.getNameCount() - 1; i++) {
            file = file.resolve(relative.getName(i));
            try { parents.add(directoryIdentity(file)); }
            catch (NoSuchFileException missing) {
                if (!deletion) throw missing;
                return new Stamp(List.copyOf(parents), relative, null, -1);
            }
            try {
                Files.readAttributes(file.resolve(".git"), BasicFileAttributes.class, NOFOLLOW_LINKS);
                throw new IOException("这个文件属于另一个 Git 项目，请单独打开该项目。");
            } catch (NoSuchFileException absent) {
                // Only an absent marker permits descending further.
            }
        }
        file = file.resolve(relative.getFileName());
        BasicFileAttributes attr;
        try { attr = Files.readAttributes(file, BasicFileAttributes.class, NOFOLLOW_LINKS); }
        catch (NoSuchFileException missing) {
            if (!deletion) throw missing;
            return new Stamp(List.copyOf(parents), relative, null, -1);
        }
        if (!attr.isRegularFile() || attr.fileKey() == null || !file.toRealPath().equals(file)) throw unsafePath();
        try {
            if (!Integer.valueOf(1).equals(Files.getAttribute(file, "unix:nlink", NOFOLLOW_LINKS))) throw unsafePath();
        } catch (UnsupportedOperationException | IllegalArgumentException unsupported) {
            throw new IOException("当前文件系统无法核对文件链接，请选择本机项目。");
        }
        if (attr.size() > MAX_FILE) throw tooLarge();
        return new Stamp(List.copyOf(parents), attr.fileKey(), attr.lastModifiedTime(), attr.size());
    }

    private static IOException tooLarge() {
        return new IOException("单个文件最多 256 KiB、12 000 行，请选择更小的文本文件。");
    }

    private static IOException changed() {
        return new IOException("文件或项目已变化，未发送。请移除旧材料并重新选择。");
    }

    private record Patch(Change change, DiffReader reader, List<ChatProjectPatch.Line> rows) { }
    private record FileData(Path relative, Stamp stamp, String digest, List<String> lines, Patch patch) { }

    private static String digest(byte[] data) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data)); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    private byte[] content(Path relative, Stamp before) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new IOException("已停止读取。");
        if (before.length() < 0) return new byte[0];
        byte[] data;
        try (var input = Files.newInputStream(root.resolve(relative), READ, NOFOLLOW_LINKS)) {
            data = input.readNBytes(MAX_FILE + 1);
        }
        if (data.length > MAX_FILE) throw tooLarge();
        if (before.length() != data.length || !before.equals(inspect(relative, false))) throw changed();
        return data;
    }

    private FileData read(Path relative) throws IOException {
        path(relative);
        Stamp before = inspect(relative, false);
        byte[] data = content(relative, before);
        String decoded;
        try {
            decoded = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();
        } catch (CharacterCodingException invalid) {
            throw new IOException("无法读取该文件，请选择 UTF-8 编码的文本。");
        }
        if (decoded.startsWith("\uFEFF")) decoded = decoded.substring(1);
        text(decoded);
        if (decoded.isBlank()) throw new IOException("这个文件没有可以分析的内容。");
        var lines = decoded.lines().limit(MAX_LINES + 1).toList();
        if (lines.size() > MAX_LINES) throw tooLarge();
        return new FileData(relative, before, digest(data), lines, null);
    }

    public Source select(Path chosen) throws IOException {
        try {
            if (!chosen.isAbsolute() || !chosen.normalize().equals(chosen)) throw unsafePath();
            Path relative = chosen.startsWith(selected) ? selected.relativize(chosen) :
                    chosen.startsWith(root) ? root.relativize(chosen) : null;
            if (relative == null) throw unsafePath();
            var file = read(relative);
            return new Source(file, 1, file.lines().size());
        } catch (java.nio.file.FileSystemException | SecurityException inaccessible) {
            throw new IOException("文件无法访问，请检查所选路径、权限和链接。");
        }
    }

    /** The repository may contain other projects outside the directory explicitly selected. */
    public Path patchPath(Path repository, String name) throws IOException {
        Path item = Path.of(name);
        path(item);
        if (!item.toString().equals(name) || !item.normalize().equals(item) || !repository.isAbsolute()
                || !repository.normalize().equals(repository) || !root.startsWith(repository)) throw unsafePath();
        Path absolute = repository.resolve(item);
        if (!absolute.startsWith(root)) throw unsafePath();
        Path relative = root.relativize(absolute);
        path(relative);
        return relative;
    }

    private FileData readPatch(Change change, DiffReader reader) throws IOException {
        Path relative = patchPath(change.repository(), change.path());
        if (change.version() == null || "AMD".indexOf(change.kind()) < 0) throw unsafePath();
        boolean deletion = change.kind() == 'D';
        Stamp before = inspect(relative, deletion);
        // Keep only a fingerprint of the working copy, never its text, when selecting a diff.
        String work = digest(content(relative, before));
        String patch = reader.read(change);
        if (!before.equals(inspect(relative, deletion))) throw changed();
        var lines = ChatProjectPatch.parse(change.path(), change.kind(), patch);
        String fingerprint = work + digest(patch.getBytes(StandardCharsets.UTF_8));
        return new FileData(relative, before, fingerprint, lines.stream().map(ChatProjectPatch.Line::display).toList(),
                new Patch(change, reader, lines));
    }

    public Source selectPatch(Change change, DiffReader reader) throws IOException {
        try {
            var file = readPatch(change, reader);
            return new Source(file, 1, file.lines().size());
        } catch (java.nio.file.FileSystemException | SecurityException inaccessible) {
            throw new IOException("无法核对改动路径。请刷新并确认文件、权限和链接。");
        }
    }

    /** File identity bound to the original selection. A response can never supply a path. */
    final class Target {
        private final Path relative;
        private final Stamp expected;
        private final String fingerprint;

        private Target(Path relative, Stamp expected, String fingerprint) {
            this.relative = relative;
            this.expected = expected;
            this.fingerprint = fingerprint;
        }

        Path project() { return root; }
        Path location() { return root.resolve(relative); }

        void checkIdentity() throws IOException {
            if (!expected.equals(inspect(relative, false))) throw changed();
        }

        byte[] read() throws IOException {
            checkIdentity();
            byte[] bytes = content(relative, expected);
            if (!digest(bytes).equals(fingerprint)) throw changed();
            return bytes;
        }

        Target replaced(Object key, byte[] result) throws IOException {
            Stamp now = inspect(relative, false);
            if (!expected.parents().equals(now.parents()) || !now.key().equals(key)
                    || !java.util.Arrays.equals(content(relative, now), result)) throw changed();
            return new Target(relative, now, digest(result));
        }
    }

    /** The selection retains original line numbers even when the visible slice changes. */
    public final class Source {
        private final FileData file;
        private final int first, last;

        private Source(FileData file, int first, int last) {
            this.file = file;
            this.first = first;
            this.last = last;
        }

        Target target() throws IOException {
            if (isPatch()) throw unsafePath();
            return new Target(file.relative(), file.stamp(), file.digest());
        }

        public String name() { return file.relative().toString(); }
        public boolean isPatch() { return file.patch() != null; }
        private Version version() { return isPatch() ? file.patch().change().version() : null; }
        public String kind() { return isPatch() ? version().label + "差异" : "文件"; }
        public String label() { return isPatch() ? kind() + " · " + name() : name(); }
        boolean sameExcerpt(Source other) {
            return file == other.file && first == other.first && last == other.last;
        }
        public boolean sameMaterial(Source other) { return version() == other.version() && name().equals(other.name()); }
        public String reference(int line) {
            if (!contains(line)) throw new IllegalArgumentException("引用行不在已选范围内。");
            return label() + "  ·  " + (isPatch() ? file.patch().rows().get(line - 1).position() : "第 " + line + " 行");
        }
        public int first() { return first; }
        public int last() { return last; }
        public int totalLines() { return file.lines().size(); }
        public boolean contains(int line) { return first <= line && line <= last; }
        public String line(int line) {
            if (!contains(line)) throw new IllegalArgumentException("引用行不在已选范围内。");
            return file.lines().get(line - 1);
        }
        public Source range(int from, int to) throws IOException {
            if (from < 1 || to > totalLines() || from > to)
                throw new IOException("行范围应在第 1 到第 " + totalLines() + " 行之间，起始行不能大于结束行。");
            return new Source(file, from, to);
        }

        public String numbered() {
            var text = new StringBuilder();
            for (int i = first; i <= last; i++) {
                if (i > first) text.append('\n');
                text.append(i).append(" │ ").append(line(i));
            }
            return text.toString();
        }
        public int size() { return bytes(numbered()); }
        // Check the complete in-memory result, including the seams with unselected lines.
        // No other lines are included in a proposal or sent to the model.
        void checkReplacement(List<String> replacement) throws IOException {
            if (isPatch()) throw unsafePath();
            var lines = new ArrayList<>(file.lines());
            lines.subList(first - 1, last).clear();
            lines.addAll(first - 1, replacement);
            String result = String.join("\n", lines);
            if (result.isBlank() || lines.size() > MAX_LINES || bytes(result) > MAX_FILE)
                throw new IOException("修改建议会清空文件或超出大小限制。");
            text(result);
        }

        ChatProjectMaterials owner() { return ChatProjectMaterials.this; }
        private void verify() throws IOException {
            var now = isPatch() ? readPatch(file.patch().change(), file.patch().reader()) : read(file.relative());
            if (!file.stamp().equals(now.stamp()) || !file.digest().equals(now.digest())) throw changed();
        }
    }

    /** Frozen bytes reviewed by the user. Verification never substitutes fresh text into this request. */
    public static final class Review {
        private final List<Source> sources;
        private final String payload;
        private final boolean proposal;
        private final java.util.concurrent.atomic.AtomicBoolean consumed = new java.util.concurrent.atomic.AtomicBoolean();
        private final java.util.concurrent.atomic.AtomicBoolean confirmed = new java.util.concurrent.atomic.AtomicBoolean();

        private Review(List<Source> sources, String payload, boolean proposal) {
            this.proposal = proposal;
            this.sources = List.copyOf(sources);
            this.payload = payload;
        }

        public List<Source> sources() { return sources; }
        public String payload() { return payload; }
        public boolean isProposal() { return proposal; }
        boolean confirmed() { return confirmed.get(); }
        boolean available() { return !consumed.get(); }
        boolean consume() { return consumed.compareAndSet(false, true); }
        public int size() { return bytes(payload); }
        boolean claim() { return confirmed.compareAndSet(false, true); }

        public void verify() throws IOException {
            try {
                for (var source : sources) source.verify();
            } catch (IOException | RuntimeException stale) { throw changed(); }
        }
    }

    private List<Source> checked(List<Source> sources) throws IOException {
        sources = List.copyOf(sources);
        if (sources.isEmpty() || sources.size() > MAX_FILES)
            throw new IOException("请加入 1 到 " + MAX_FILES + " 份项目材料。");
        record Identity(Version version, Object key) { }
        Set<Identity> names = new HashSet<>(), identities = new HashSet<>();
        for (Source source : sources) {
            if (source.owner() != this) throw unsafePath();
            if (!names.add(new Identity(source.version(), source.name()))
                    || !identities.add(new Identity(source.version(), source.file.stamp().key())))
                throw new IOException("同一份材料只需加入一次，可以调整已选行范围。");
        }
        return sources;
    }

    public ChatProjectStructure structure(List<Source> sources) throws IOException {
        return new ChatProjectStructure(checked(sources));
    }

    public Review preview(List<Source> sources, String error, String question) throws IOException {
        return preview(sources, error, question, null);
    }

    public Review preview(List<Source> sources, String error, String question, ChatProjectStructure structure) throws IOException {
        return prepare(sources, error, question, structure, false);
    }

    public Review previewProposal(List<Source> sources, String error, String question,
                                  ChatProjectStructure structure) throws IOException {
        return prepare(sources, error, question, structure, true);
    }

    private Review prepare(List<Source> sources, String error, String question,
                           ChatProjectStructure structure, boolean proposal) throws IOException {
        sources = checked(sources);
        if (proposal && sources.stream().allMatch(Source::isPatch))
            throw new IOException("请用「选择文件」加入要修改的原文。Git 差异只能作为参考。");
        var problem = pasted(question, selected, root);
        if (problem.isBlank()) throw new IOException("请先写下希望可露检查的问题。");
        var trace = pasted(error, selected, root);
        StringBuilder payload = new StringBuilder("我的问题\n").append(problem);
        if (!trace.isBlank()) payload.append("\n\n附上的报错\n").append(trace);
        int index = 0;
        for (Source source : sources) {
            if (source.size() > MAX_BYTES) throw overBudget();
            payload.append("\n\n材料 ").append(++index).append(" · ").append(source.label())
                    .append(source.isPatch() ? " · 差异第 " : " · 第 ").append(source.first()).append("–").append(source.last()).append(" 行\n")
                    .append(source.numbered());
        }
        if (structure != null) {
            if (!structure.describes(sources)) throw new IOException("已选材料变化，请重新查看结构后再附上。");
            payload.append("\n\n").append(structure.summary());
        }
        String exact = payload.toString();
        outgoing(exact, selected, root);
        return new Review(sources, exact, proposal);
    }
}
