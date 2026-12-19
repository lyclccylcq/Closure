package app.service;

import app.service.ChatProjectProposal.Edit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class ChatProjectFileTest {
    @TempDir Path temp;

    private ChatProjectFile capture(Path file) throws IOException {
        return ChatProjectFile.capture(new ChatProjectMaterials(temp).select(file));
    }

    private static Edit edit(int line, String before, String... after) {
        return new Edit(line, List.of(before), List.of(after), "合成用例");
    }

    private void clean() throws IOException {
        try (var tree = Files.walk(temp)) {
            assertTrue(tree.noneMatch(path -> path.getFileName().toString().startsWith(".closure-edit-")));
        }
    }

    @Test void roundTripsUtf8AndLeavesEveryUntouchedLineAndItsTerminatorAlone() throws Exception {
        var file = temp.resolve("example.txt");
        for (String separator : List.of("\n", "\r\n", "\r")) {
            for (String end : List.of("", separator)) {
                for (String prefix : List.of("", "\uFEFF")) {
                    String original = prefix + "开头" + separator + "👋" + separator + "尾行" + end;
                    Files.writeString(file, original);
                    var saved = capture(file);
                    var changed = saved.apply(List.of(edit(2, "👋", "", "\t新行  ")));
                    var updated = saved.replace(changed, () -> false);
                    assertEquals(prefix + "开头" + separator + separator + "\t新行  " + separator
                            + "尾行" + end, Files.readString(file));
                    updated.replace(saved.original(), () -> false);
                    assertEquals(original, Files.readString(file));
                    var current = capture(file);
                    var deleted = current.apply(List.of(edit(3, "尾行")));
                    assertEquals(prefix + "开头" + separator + "👋" + separator,
                            new String(deleted, StandardCharsets.UTF_8));
                }
            }
        }
        clean();
    }

    @Test void rejectsMixedEndingsUnsafeModesOversizeAndUnrepresentableTrailingEmptyRow() throws Exception {
        var file = Files.writeString(temp.resolve("text.txt"), "a\r\nb\nc");
        var mixed = capture(file);
        assertThrows(IOException.class, () -> mixed.apply(List.of(edit(2, "b", "new"))));
        assertEquals("a\r\nb\nc", Files.readString(file));
        Files.writeString(file, "single");
        var noEnd = capture(file);
        assertThrows(IOException.class, () -> noEnd.apply(List.of(edit(1, "single", "x", ""))));
        assertThrows(IOException.class, () -> noEnd.apply(List.of(edit(1, "single", " "))));
        assertThrows(IOException.class, () -> noEnd.apply(List.of(edit(1, "single", "wrong".repeat(60_000)))));
        assertThrows(IOException.class, () -> noEnd.apply(List.of(edit(1, "single", "token=demo"))));
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("r--r-----"));
        assertThrows(IOException.class, noEnd::verify);
        assertThrows(IOException.class, () -> capture(file));
        assertEquals("single", Files.readString(file));
        clean();
    }

    @Test void refusesExistingLockAndRestoresOrdinaryModeAfterTheLockIsReleased() throws Exception {
        var file = Files.writeString(temp.resolve("text.txt"), "a\nb\n");
        var target = capture(file);
        try (var channel = FileChannel.open(file, StandardOpenOption.WRITE); var lock = channel.lock()) {
            assertTrue(lock.isValid());
            assertThrows(ChatProjectFile.Changed.class, target::verify);
        }
        target.verify();
        assertEquals("a\nb\n", Files.readString(file));
    }

    @Test void ownLockGateChecksTheExactTargetAgainEvenIfTimeAndLengthMatch() throws Exception {
        var file = Files.writeString(temp.resolve("text.txt"), "first\n");
        var target = capture(file);
        var timestamp = Files.getLastModifiedTime(file);
        var changed = target.apply(List.of(edit(1, "first", "second")));
        var atGate = new AtomicBoolean();
        assertThrows(ChatProjectFile.Changed.class, () -> target.replace(changed, () -> {
            atGate.set(true);
            try {
                Files.writeString(file, "third\n");
                Files.setLastModifiedTime(file, timestamp);
            } catch (IOException e) { throw new AssertionError(e); }
            return false;
        }));
        assertTrue(atGate.get());
        assertEquals("third\n", Files.readString(file));
        clean();
    }

    @Test void neverPublishesAlteredStagingBytesEvenWhenSizeAndModificationTimeMatch() throws Exception {
        var file = Files.writeString(temp.resolve("text.txt"), "first\n");
        var target = capture(file);
        var replacement = target.apply(List.of(edit(1, "first", "draft")));
        var atGate = new AtomicBoolean();
        assertThrows(ChatProjectFile.Changed.class, () -> target.replace(replacement, () -> {
            try (var children = Files.list(temp)) {
                var stage = children.filter(p -> p.getFileName().toString().startsWith(".closure-edit-"))
                        .findFirst().orElseThrow().resolve("content");
                var time = Files.getLastModifiedTime(stage);
                assertEquals("draft\n", Files.readString(stage));
                Files.writeString(stage, "other\n");
                Files.setLastModifiedTime(stage, time);
                atGate.set(true);
            } catch (IOException e) { throw new AssertionError(e); }
            return false;
        }));
        assertTrue(atGate.get());
        assertEquals("first\n", Files.readString(file));
        clean();
    }

    @Test void sameNameSameTextReplacementHardLinksSymlinksAndNewNestedRepositoryAllInvalidatePlans() throws Exception {
        var folder = Files.createDirectory(temp.resolve("project"));
        var file = Files.writeString(folder.resolve("old.txt"), "one");
        var other = Files.writeString(temp.resolve("other.txt"), "two");
        var first = capture(file);
        var timestamp = Files.getLastModifiedTime(file);
        Files.move(file, folder.resolve("old-copy.txt"));
        Files.writeString(file, "one");
        Files.setLastModifiedTime(file, timestamp);
        assertThrows(IOException.class, first::verify);
        var second = capture(file);
        var alias = Files.createLink(folder.resolve("alias.txt"), file);
        assertThrows(IOException.class, second::verify);
        Files.delete(alias);
        var third = capture(file);
        Files.createDirectory(folder.resolve(".git"));
        assertThrows(IOException.class, third::verify);
        Files.delete(folder.resolve(".git"));
        var fourth = capture(file);
        Files.delete(file);
        Files.createSymbolicLink(file, other);
        assertThrows(IOException.class, fourth::verify);
        assertEquals("two", Files.readString(other));
        clean();
    }

    @Test void replacingParentWithAnAliasCannotRedirectAnApprovedFile() throws Exception {
        var folder = Files.createDirectories(temp.resolve("pkg/code"));
        var file = Files.writeString(folder.resolve("text.txt"), "one\n");
        var target = capture(file);
        var original = Files.move(folder, temp.resolve("moved"));
        var outside = Files.createDirectory(temp.resolve("elsewhere"));
        var decoy = Files.writeString(outside.resolve("text.txt"), "one\n");
        Files.createSymbolicLink(folder, outside);
        assertThrows(IOException.class, () -> target.replace(
                target.apply(List.of(edit(1, "one", "two"))), () -> false));
        assertEquals("one\n", Files.readString(original.resolve("text.txt")));
        assertEquals("one\n", Files.readString(decoy));
        clean();
    }

    @Test void existingIndexAndUncommittedLinesSurviveForwardAndReverseWrites() throws Exception {
        git("init", "-q");
        Path file = Files.writeString(temp.resolve("demo.txt"), "base\nold\n");
        git("add", "--", "demo.txt");
        Files.writeString(file, "mine\nold\n");
        var saved = capture(file);
        var next = saved.replace(saved.apply(List.of(edit(2, "old", "new"))), () -> false);
        assertEquals("mine\nnew\n", Files.readString(file));
        assertEquals("base\nold\n", git("show", ":demo.txt"));
        next.replace(saved.original(), () -> false);
        assertEquals("mine\nold\n", Files.readString(file));
        assertEquals("base\nold\n", git("show", ":demo.txt"));
        clean();
    }

    private String git(String... args) throws Exception {
        var command = new ArrayList<>(List.of("git", "-c", "core.hooksPath=/dev/null", "-c", "core.autocrlf=false"));
        command.addAll(List.of(args));
        var builder = new ProcessBuilder(command).directory(temp.toFile()).redirectErrorStream(true);
        builder.environment().keySet().removeIf(k -> k.startsWith("GIT_"));
        builder.environment().put("GIT_CONFIG_NOSYSTEM", "1");
        builder.environment().put("GIT_CONFIG_GLOBAL", "/dev/null");
        var process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), output);
        return output;
    }
}
