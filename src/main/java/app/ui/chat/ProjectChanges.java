package app.ui.chat;

import app.service.ChatProjectMaterials;
import app.service.ChatProjectMaterials.Version;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Local, bounded Git reads. Only an explicitly picked version can become a review source. */
final class ProjectChanges implements AutoCloseable {
    static final int PREVIEW_LIMIT = 120_000;
    private static final int LIST_LIMIT = 2_000_000;
    private final Set<Process> active = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;

    record Count(long added, long removed, boolean binary) {
        static final Count ZERO = new Count(0, 0, false);
        Count plus(Count other) { return new Count(added + other.added, removed + other.removed, binary || other.binary); }
    }
    record Change(String path, String previousPath, String status, Count count) {
        boolean untracked() { return status.equals("??"); }
        boolean staged() { return !untracked() && status.charAt(0) != ' '; }
        boolean unstaged() { return !untracked() && status.charAt(1) != ' '; }
        boolean knownLines() { return !untracked() && !count.binary(); }
        String state() {
            if (untracked()) return "未跟踪";
            if (status.indexOf('U') >= 0 || status.equals("AA") || status.equals("DD")) return "冲突";
            return staged() && unstaged() ? "暂存及工作区" : staged() ? "已暂存" : "未暂存";
        }
    }
    record Snapshot(Path directory, boolean repository, List<Change> changes, String message) {
        Snapshot { changes = List.copyOf(changes); }
        long added() { return changes.stream().filter(Change::knownLines).mapToLong(c -> c.count().added()).sum(); }
        long removed() { return changes.stream().filter(Change::knownLines).mapToLong(c -> c.count().removed()).sum(); }
        long unknown() { return changes.stream().filter(c -> !c.knownLines()).count(); }
    }
    private record Output(int code, byte[] bytes, boolean truncated) {
        String text() throws IOException { return decode(bytes, truncated); }
    }

    Snapshot read(Path selected) throws IOException {
        Path directory = selected.toRealPath();
        if (!Files.isDirectory(directory)) throw new IOException("请选择项目目录。");
        Output top = command(directory, LIST_LIMIT, false, "rev-parse", "--show-toplevel");
        if (top.code() != 0) {
            if (top.text().contains("not a git repository"))
                return new Snapshot(directory, false, List.of(), "此目录未使用 Git，暂无改动摘要。");
            throw new IOException("无法读取 Git 项目，请检查目录与访问权限。");
        }
        String path = top.text();
        if (path.endsWith("\n")) path = path.substring(0, path.length() - 1);
        Path root = Path.of(path).toRealPath();
        String status = successful(command(root, LIST_LIMIT, false, "status", "--porcelain=v1", "-z", "--untracked-files=all", "--renames", "--ignore-submodules=all"));
        Map<String, Count> staged = counts(successful(command(root, LIST_LIMIT, false, "diff", "--cached", "--numstat", "-z", "--find-renames", "--no-ext-diff", "--no-textconv", "--")));
        Map<String, Count> working = counts(successful(command(root, LIST_LIMIT, false, "diff", "--numstat", "-z", "--find-renames", "--no-ext-diff", "--no-textconv", "--")));
        String[] fields = status.split("\\x00", -1);
        List<Change> changes = new ArrayList<>();
        for (int index = 0; index < fields.length; index++) {
            String field = fields[index];
            if (field.isEmpty()) continue;
            if (field.length() < 4 || field.charAt(2) != ' ') throw new IOException("无法解析项目改动。");
            String state = field.substring(0, 2), name = field.substring(3), previous = null;
            if (state.indexOf('R') >= 0 || state.indexOf('C') >= 0) {
                if (++index >= fields.length || fields[index].isEmpty()) throw new IOException("无法解析文件改名。");
                previous = fields[index];
            }
            relative(name); if (previous != null) relative(previous);
            Count count = staged.getOrDefault(name, Count.ZERO).plus(working.getOrDefault(name, Count.ZERO));
            changes.add(new Change(name, previous, state, count));
        }
        changes.sort(Comparator.comparing(c -> c.path().toLowerCase(Locale.ROOT)));
        return new Snapshot(root, true, changes, changes.isEmpty() ? "工作区干净，暂无改动。" : "点击文件查看差异；这里只预览，不会修改项目。");
    }

    record Candidate(Path relative, ChatProjectMaterials.Change change) {
        String label() {
            return switch (change.kind()) { case 'D' -> "删除"; case 'A' -> "新增"; default -> "修改"; };
        }
    }

    static List<Candidate> candidates(Snapshot snapshot, ChatProjectMaterials project) {
        if (!snapshot.repository()) return List.of();
        var candidates = new ArrayList<Candidate>();
        for (Change file : snapshot.changes()) {
            if (!file.knownLines() || file.previousPath() != null
                    || !file.status().matches("[ AMD]{2}") || Set.of("AA", "DD").contains(file.status())) continue;
            Path relative;
            try { relative = project.patchPath(snapshot.directory(), file.path()); }
            catch (IOException | java.nio.file.InvalidPathException outside) { continue; }
            for (Version version : Version.values()) {
                char kind = file.status().charAt(version == Version.STAGED ? 0 : 1);
                if (kind != ' ') candidates.add(new Candidate(relative,
                        new ChatProjectMaterials.Change(snapshot.directory(), file.path(), version, kind)));
            }
        }
        return List.copyOf(candidates);
    }

    String patch(ChatProjectMaterials.Change change) throws IOException {
        relative(change.path());
        Path root = change.repository();
        String current = successful(command(root, LIST_LIMIT, false, "rev-parse", "--show-toplevel"));
        if (!current.equals(root + "\n")) throw new IOException("Git 项目已变化，请重新选择项目。");
        var args = new ArrayList<>(List.of("diff"));
        if (change.version() == Version.STAGED) args.add("--cached");
        args.addAll(List.of("--no-ext-diff", "--no-textconv", "--no-color", "--no-relative", "--no-renames",
                "--ignore-submodules=all", "--src-prefix=a/", "--dst-prefix=b/", "--full-index", "--unified=3",
                "--", change.path()));
        Output result = command(root, 256 * 1024, false, args.toArray(String[]::new));
        String patch = successful(result);
        if (patch.isBlank()) throw new IOException("这个版本没有可用的文本差异，请刷新改动清单。");
        return patch;
    }

    String preview(Snapshot snapshot, Change change) throws IOException {
        if (!snapshot.repository() || !snapshot.changes().contains(change)) throw new IOException("该改动已失效，请刷新摘要。");
        relative(change.path());
        if (change.untracked()) return untracked(snapshot.directory(), change.path());
        List<String> paths = new ArrayList<>();
        if (change.previousPath() != null) { relative(change.previousPath()); paths.add(change.previousPath()); }
        paths.add(change.path());
        StringBuilder text = new StringBuilder();
        if (change.staged()) appendDiff(text, snapshot.directory(), paths, true);
        if (change.unstaged()) appendDiff(text, snapshot.directory(), paths, false);
        return text.isEmpty() ? "此项没有可显示的文本差异。请刷新确认当前改动。" : text.toString();
    }

    private void appendDiff(StringBuilder text, Path root, List<String> paths, boolean staged) throws IOException {
        List<String> arguments = new ArrayList<>(List.of("diff"));
        if (staged) arguments.add("--cached");
        arguments.addAll(List.of("--no-ext-diff", "--no-textconv", "--find-renames", "--"));
        arguments.addAll(paths);
        Output output = command(root, PREVIEW_LIMIT, true, arguments.toArray(String[]::new));
        String patch = successful(output);
        if (!patch.isBlank()) text.append(staged ? "已暂存的改动\n" : "工作区改动\n").append(patch)
                .append(output.truncated() ? "\n…差异较长，预览已截取。\n" : "\n");
    }

    private static String untracked(Path root, String name) throws IOException {
        Path file = root.resolve(relative(name));
        if (Files.isSymbolicLink(file)) return "未跟踪的符号链接\n" + name + " → " + Files.readSymbolicLink(file);
        Path actual = file.toRealPath();
        if (!actual.startsWith(root) || !Files.isRegularFile(actual, LinkOption.NOFOLLOW_LINKS)) throw new IOException("无法预览项目外的文件。");
        byte[] bytes;
        try (var input = Files.newInputStream(actual)) { bytes = input.readNBytes(PREVIEW_LIMIT + 1); }
        if (containsZero(bytes)) return "未跟踪的二进制文件，暂无文本差异预览。";
        boolean truncated = bytes.length > PREVIEW_LIMIT;
        if (truncated) bytes = Arrays.copyOf(bytes, PREVIEW_LIMIT);
        String content;
        try { content = decode(bytes, truncated); }
        catch (IOException nonText) { return "此文件无法按 UTF-8 文本预览。"; }
        if (content.isEmpty()) return "新增空文件：" + name;
        return "未跟踪文件：" + name + "\n\n" + content.lines().map(line -> "+" + line).collect(java.util.stream.Collectors.joining("\n"))
                + (truncated ? "\n\n…文件较长，预览已截取。" : "");
    }
    private static boolean containsZero(byte[] bytes) { for (byte value : bytes) if (value == 0) return true; return false; }
    private static Path relative(String path) throws IOException {
        Path value = Path.of(path).normalize();
        if (value.isAbsolute() || value.startsWith("..") || path.isEmpty()) throw new IOException("文件路径不属于当前项目。");
        return value;
    }
    private static Map<String, Count> counts(String text) throws IOException {
        Map<String, Count> result = new HashMap<>();
        String[] fields = text.split("\\x00", -1);
        for (int i = 0; i < fields.length; i++) {
            String field = fields[i]; if (field.isEmpty()) continue;
            int first = field.indexOf('\t'), second = field.indexOf('\t', first + 1);
            if (first < 0 || second < 0) throw new IOException("无法解析改动行数。");
            String plus = field.substring(0, first), minus = field.substring(first + 1, second), path = field.substring(second + 1);
            if (path.isEmpty()) { // -z rename records contain two additional NUL-delimited paths.
                if (i + 2 >= fields.length) throw new IOException("无法解析改名行数。");
                i++; path = fields[++i];
            }
            try { result.put(path, plus.equals("-") || minus.equals("-") ? new Count(0, 0, true) : new Count(Long.parseLong(plus), Long.parseLong(minus), false)); }
            catch (NumberFormatException invalid) { throw new IOException("无法解析改动行数。"); }
        }
        return result;
    }
    private static String successful(Output output) throws IOException {
        if (output.code() != 0 && !output.truncated()) throw new IOException("暂时无法读取项目差异，请刷新重试。");
        return output.text();
    }
    private static String decode(byte[] bytes, boolean truncated) throws IOException {
        for (int trim = 0; trim <= (truncated ? Math.min(3, bytes.length) : 0); trim++) {
            try { return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, 0, bytes.length - trim)).toString(); }
            catch (CharacterCodingException invalid) { if (!truncated || trim == Math.min(3, bytes.length)) throw new IOException("差异包含非 UTF-8 内容，暂时无法预览。"); }
        }
        throw new IOException("无法读取文本差异。");
    }

    private Output command(Path directory, int limit, boolean truncate, String... arguments) throws IOException {
        if (closed || Thread.currentThread().isInterrupted()) throw new IOException("项目改动读取已取消。");
        List<String> command = new ArrayList<>(List.of("git", "--no-pager", "--no-optional-locks", "--literal-pathspecs",
                "-c", "core.fsmonitor=false", "-c", "core.hooksPath=/dev/null", "-c", "core.quotePath=false",
                "-c", "color.ui=false", "-c", "diff.ignoreSubmodules=all", "-c", "protocol.allow=never"));
        if (arguments.length > 0 && (arguments[0].equals("status") || arguments[0].equals("diff"))) {
            Output filters = command(directory, LIST_LIMIT, false, "config", "--null", "--name-only", "--get-regexp", "^filter\\..*\\.(clean|smudge|process|required)$");
            if (filters.code() != 0 && filters.code() != 1) throw new IOException("无法读取项目 Git 设置，请检查配置后重试。");
            for (String key : filters.text().split("\\x00", -1)) {
                if (key.startsWith("filter.") && (key.endsWith(".clean") || key.endsWith(".smudge") || key.endsWith(".process") || key.endsWith(".required"))) {
                    if (key.contains("=") || key.contains("\n") || key.contains("\r"))
                        throw new IOException("无法安全读取 Git 过滤器设置。");
                    command.add("-c"); command.add(key + (key.endsWith(".required") ? "=false" : "="));
                } else if (!key.isEmpty()) throw new IOException("无法核对 Git 过滤器设置。");
            }
        }
        command.addAll(List.of(arguments));
        ProcessBuilder builder = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true);
        builder.environment().entrySet().removeIf(e -> e.getKey().matches("(?i).*(TOKEN|SECRET|PASSWORD|API_KEY|CREDENTIAL).*") || e.getKey().startsWith("GIT_")
                || e.getKey().matches("^(CLOSURE_|OPENAI_|ANTHROPIC_|FISH_|SSH_ASKPASS|SSH_AUTH_SOCK).*"));
        builder.environment().put("GIT_ALLOW_PROTOCOL", "");
        builder.environment().put("GIT_TERMINAL_PROMPT", "0"); builder.environment().put("GIT_NO_LAZY_FETCH", "1"); builder.environment().put("LC_ALL", "C");
        Process process;
        try { process = builder.start(); }
        catch (IOException missing) { throw new IOException("未找到 Git 或无法打开项目，请检查 Git 安装与目录权限。"); }
        active.add(process);
        FutureTask<byte[]> reader = new FutureTask<>(() -> {
            try (var stream = process.getInputStream()) {
                byte[] data = stream.readNBytes(limit + 1);
                if (data.length > limit) process.destroyForcibly();
                return data;
            }
        });
        Thread.ofVirtual().name("closure-git-output").start(reader);
        try {
            if (closed || !process.waitFor(8, TimeUnit.SECONDS)) throw new IOException("读取项目改动超时，请稍后刷新。");
            byte[] data = reader.get(2, TimeUnit.SECONDS);
            boolean over = data.length > limit;
            if (over && !truncate) throw new IOException("改动较多，无法完整读取。请改选普通文件并缩小行范围。");
            return new Output(process.exitValue(), over ? Arrays.copyOf(data, limit) : data, over);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt(); throw new IOException("项目改动读取已取消。");
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException failed) {
            throw new IOException("暂时无法读取项目改动，请刷新重试。");
        } finally { active.remove(process); process.destroyForcibly(); reader.cancel(true); }
    }
    @Override public void close() { closed = true; active.forEach(Process::destroyForcibly); }
}
