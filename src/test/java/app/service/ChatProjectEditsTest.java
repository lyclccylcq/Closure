package app.service;

import app.service.ChatProjectEdits.Plan;
import app.service.ChatProjectEdits.Receipt;
import app.service.ChatProjectEdits.State;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static app.service.ChatProjectEdits.State.*;
import static app.service.ChatProjectEdits.prepare;
import static org.junit.jupiter.api.Assertions.*;

class ChatProjectEditsTest {
    @TempDir Path temp;
    private Path root, a, b, c;
    private ChatProjectMaterials materials;
    private ChatProjectMaterials.Review review;

    private static final String ORIGINAL_A = "\uFEFF// user edit\r\n  oldA\r\n  oldTail\r\nkeep\r\n";
    private static final String UPDATED_A = "\uFEFF// user edit\r\n  newA\r\n  inserted\r\n  newTail\r\nkeep\r\n";
    private static final String ORIGINAL_B = "header\noldB\nend";
    private static final String ORIGINAL_C = "first\roldC\rlast\r";
    private static final String MODEL = """
            {"summary":"调整三处。","files":[
              {"source":1,"edits":[
                {"first":2,"before":["  oldA"],"after":["  newA","  inserted"],"why":"调整第一行。"},
                {"first":3,"before":["  oldTail"],"after":["  newTail"],"why":"调整下一行。"}],
               "tests":[{"step":"打开文件","expect":"结构完整"}]},
              {"source":2,"edits":[{"first":2,"before":["oldB"],"after":[],"why":"清理冗余行。"}],
               "tests":[{"step":"核对剩余内容","expect":"正文两行"}]},
              {"source":3,"edits":[{"first":2,"before":["oldC"],"after":["newC"],"why":"更新旧文本。"}],
               "tests":[{"step":"核对行号","expect":"行数一致"}]}]}
            """;
    private static final Set<Integer> ALL = Set.of(3, 1, 2);

    @BeforeEach void select() throws Exception {
        root = Files.createDirectory(temp.resolve("演示"));
        a = Files.writeString(Files.createDirectory(root.resolve("src")).resolve("A.java"), ORIGINAL_A);
        Files.setPosixFilePermissions(a, PosixFilePermissions.fromString("rwxr-x---"));
        b = Files.writeString(root.resolve("B.txt"), ORIGINAL_B);
        c = Files.writeString(root.resolve("C.txt"), ORIGINAL_C);
        materials = new ChatProjectMaterials(root);
        review = materials.previewProposal(List.of(materials.select(a).range(2, 3),
                materials.select(b).range(2, 2), materials.select(c).range(2, 2)), "", "局部调整", null);
    }

    private ChatProjectProposal confirmed() throws Exception {
        var client = new ChatProjectAnalysisTest.Fake();
        try (var service = new ChatProjectAnalysis(() -> client)) {
            var result = service.propose(review);
            var call = client.request.get(5, TimeUnit.SECONDS);
            assertEquals(review.payload(), call.getMessages().getLast().getContent());
            assertFalse(review.payload().contains("user edit"));
            client.reply(MODEL);
            return result.get(5, TimeUnit.SECONDS);
        }
    }

    private static Receipt execute(Plan plan) { return plan.confirm(() -> false, id -> {}); }

    private static List<State> states(Receipt result) {
        return result.outcomes().stream().map(ChatProjectEdits.Outcome::state).toList();
    }

    private void originals() throws IOException {
        assertEquals(ORIGINAL_A, Files.readString(a));
        assertEquals(ORIGINAL_B, Files.readString(b));
        assertEquals(ORIGINAL_C, Files.readString(c));
    }

    private void clean() throws IOException {
        try (var tree = Files.walk(root)) {
            assertTrue(tree.noneMatch(file -> file.getFileName().toString().startsWith(".closure-edit-")));
        }
    }

    @Test void rejectUnconfirmedUnknownEmptyAndClosedPlansAndDoNotCreateAnyFiles() throws Exception {
        var unconfirmed = ChatProjectProposal.parse(review, MODEL);
        assertThrows(IllegalStateException.class, () -> prepare(unconfirmed, ALL));
        var proposal = confirmed();
        assertThrows(IllegalStateException.class, () -> prepare(unconfirmed, ALL));
        assertThrows(IllegalArgumentException.class, () -> prepare(proposal, Set.of()));
        assertThrows(IllegalArgumentException.class, () -> prepare(proposal, Set.of(1, 4)));
        var empty = ChatProjectProposal.parse(review, "{\"summary\":\"无须修改\",\"files\":[]}");
        assertThrows(IllegalArgumentException.class, () -> prepare(empty, Set.of(1)));
        var pending = prepare(proposal, ALL);
        pending.close();
        assertThrows(IllegalStateException.class, () -> execute(pending));
        var next = prepare(proposal, Set.of(1, 3));
        assertEquals(root.toRealPath(), next.project());
        assertFalse(next.undo());
        assertEquals(List.of("src/A.java", "C.txt"), next.items().stream().map(ChatProjectEdits.Item::name).toList());
        assertEquals(ORIGINAL_A.getBytes(StandardCharsets.UTF_8).length, next.items().getFirst().fromBytes());
        assertEquals(UPDATED_A.getBytes(StandardCharsets.UTF_8).length, next.items().getFirst().toBytes());
        var stopped = next.confirm(() -> true, ignored -> fail("no progress"));
        assertEquals(List.of(STOPPED, SKIPPED), states(stopped));
        assertTrue(stopped.undoable().isEmpty());
        assertThrows(IllegalStateException.class, () -> execute(next));
        assertThrows(IllegalStateException.class, () -> prepare(proposal, ALL));
        originals();
        clean();
    }

    @Test void preservesExactBytesModeAndUnselectedFileThenUndoesOnlyConfirmedFiles() throws Exception {
        var originalMode = Files.getPosixFilePermissions(a);
        var proposal = confirmed();
        var pending = prepare(proposal, Set.of(1, 2));
        var older = prepare(proposal, Set.of(3));
        originals();
        var done = execute(pending);
        assertEquals(List.of(WRITTEN, WRITTEN), states(done));
        assertEquals(List.of(1, 2), done.undoable());
        assertThrows(IllegalStateException.class, () -> execute(older));
        assertThrows(IllegalStateException.class, () -> execute(pending));
        assertEquals(UPDATED_A, Files.readString(a));
        assertEquals("header\nend", Files.readString(b));
        assertEquals(ORIGINAL_C, Files.readString(c));
        assertEquals(originalMode, Files.getPosixFilePermissions(a));
        assertThrows(IllegalArgumentException.class, () -> done.prepareUndo(Set.of(3)));
        var rejected = done.prepareUndo(Set.of(1));
        rejected.close();
        assertThrows(IllegalStateException.class, () -> execute(rejected));
        var undoFirst = done.prepareUndo(Set.of(1));
        var obsolete = done.prepareUndo(Set.of(1));
        assertTrue(undoFirst.undo());
        assertEquals(4, undoFirst.items().getFirst().edits().getLast().first());
        assertTrue(undoFirst.items().getFirst().edits().stream().allMatch(edit ->
                edit.why().equals("恢复写入前的内容")));
        assertEquals(UPDATED_A, Files.readString(a));
        var restored = execute(undoFirst);
        assertEquals(List.of(UNDONE), states(restored));
        assertTrue(restored.undoable().isEmpty());
        assertThrows(IllegalStateException.class, () -> execute(obsolete));
        assertEquals(ORIGINAL_A, Files.readString(a));
        assertEquals("header\nend", Files.readString(b));
        assertEquals(List.of(2), done.undoable());
        var undoB = done.prepareUndo(Set.of(2));
        assertTrue(undoB.items().getFirst().edits().getFirst().before().isEmpty());
        assertEquals(List.of(UNDONE), states(execute(undoB)));
        assertTrue(done.undoable().isEmpty());
        originals();
        clean();
    }

    @Test void revokedReceiptInvalidatesEvenAnOpenUndoPreview() throws Exception {
        var receipt = execute(prepare(confirmed(), Set.of(3)));
        assertEquals("first\rnewC\rlast\r", Files.readString(c));
        var undo = receipt.prepareUndo(Set.of(3));
        receipt.close();
        assertTrue(receipt.undoable().isEmpty());
        assertThrows(IllegalStateException.class, () -> execute(undo));
        assertEquals("first\rnewC\rlast\r", Files.readString(c));
    }

    @Test void rechecksAllBeforeAnyWriteAndPreservesLaterEditorChanges() throws Exception {
        var proposal = confirmed();
        var plan = prepare(proposal, ALL);
        assertTrue(plan.changedSources().isEmpty());
        var time = Files.getLastModifiedTime(b);
        Files.writeString(b, "header\nmine\nend");
        Files.setLastModifiedTime(b, time);
        assertEquals(List.of(2), plan.changedSources());
        var result = execute(plan);
        assertEquals(List.of(SKIPPED, CONFLICT, SKIPPED), states(result));
        assertTrue(result.undoable().isEmpty());
        assertEquals(ORIGINAL_A, Files.readString(a));
        assertEquals("header\nmine\nend", Files.readString(b));
        assertEquals(ORIGINAL_C, Files.readString(c));
        clean();
    }

    @Test void changeDuringBatchStopsTheNextWriteAndLeavesAnUndoForOnlyTheCompletedFile() throws Exception {
        var plan = prepare(confirmed(), ALL);
        var started = new ArrayList<Integer>();
        var result = plan.confirm(() -> false, id -> {
            started.add(id);
            if (id == 2) {
                try { Files.writeString(b, "other editor"); }
                catch (IOException e) { throw new AssertionError(e); }
            }
        });
        assertEquals(List.of(1, 2), started);
        assertEquals(List.of(WRITTEN, CONFLICT, SKIPPED), states(result));
        assertEquals(List.of(1), result.undoable());
        assertEquals(UPDATED_A, Files.readString(a));
        assertEquals(ORIGINAL_C, Files.readString(c));
        assertEquals(List.of(UNDONE), states(execute(result.prepareUndo(Set.of(1)))));
        assertEquals("other editor", Files.readString(b));
        assertEquals(ORIGINAL_A, Files.readString(a));
        clean();
    }

    @Test void laterUserEditsAreNeverOverwrittenAndOtherUndoChoicesSurviveAConflict() throws Exception {
        var receipt = execute(prepare(confirmed(), ALL));
        var batch = receipt.prepareUndo(ALL);
        assertTrue(batch.changedSources().isEmpty());
        Files.writeString(b, "new editor content");
        assertEquals(List.of(2), batch.changedSources());
        assertEquals(List.of(SKIPPED, CONFLICT, SKIPPED), states(execute(batch)));
        assertEquals("new editor content", Files.readString(b));
        assertEquals(List.of(1, 3), receipt.undoable());
        assertEquals(List.of(UNDONE, UNDONE), states(execute(receipt.prepareUndo(Set.of(1, 3)))));
        assertEquals(ORIGINAL_A, Files.readString(a));
        assertEquals(ORIGINAL_C, Files.readString(c));
        assertEquals("new editor content", Files.readString(b));
        clean();
    }

    @Test void stopAtTheReplacementGatePreservesTheTargetAndRemovesPrivateStaging() throws Exception {
        var stop = new AtomicBoolean();
        var plan = prepare(confirmed(), ALL);
        var result = plan.confirm(stop::get, id -> { if (id == 2) stop.set(true); });
        assertEquals(List.of(WRITTEN, STOPPED, SKIPPED), states(result));
        assertEquals(UPDATED_A, Files.readString(a));
        assertEquals(ORIGINAL_B, Files.readString(b));
        assertEquals(ORIGINAL_C, Files.readString(c));
        clean();
    }

    @Test void abortsOnPermissionErrorAndDoesNotLeakDetailsOrUndoAnUnattemptedWrite() throws Exception {
        var plan = prepare(confirmed(), ALL);
        var receipt = plan.confirm(() -> false, id -> {
            if (id == 2) throw new SecurityException("synthetic private information");
        });
        assertEquals(List.of(WRITTEN, FAILED, SKIPPED), states(receipt));
        assertFalse(receipt.outcomes().toString().contains("synthetic private"));
        assertEquals(List.of(1), receipt.undoable());
        assertEquals(ORIGINAL_B, Files.readString(b));
        assertEquals(ORIGINAL_C, Files.readString(c));
        clean();
    }

    @Test void failureToVerifyAllPostconditionsNeverClaimsSuccessOrDeletesUnexpectedEntries() throws Exception {
        var plan = prepare(confirmed(), ALL);
        var atGate = new AtomicBoolean();
        var receipt = plan.confirm(() -> {
            if (atGate.compareAndSet(true, false)) {
                try (var children = Files.list(a.getParent())) {
                    Path stage = children.filter(p -> p.getFileName().toString().startsWith(".closure-edit-"))
                            .findFirst().orElseThrow();
                    Files.writeString(stage.resolve("unrelated"), "not ours");
                } catch (IOException e) { throw new AssertionError(e); }
            }
            return false;
        }, ignored -> atGate.set(true));
        assertEquals(List.of(UNVERIFIED, SKIPPED, SKIPPED), states(receipt));
        assertTrue(receipt.undoable().isEmpty());
        assertEquals(UPDATED_A, Files.readString(a));
        assertEquals(ORIGINAL_B, Files.readString(b));
        try (var tree = Files.walk(root)) {
            var other = tree.filter(path -> path.endsWith("unrelated")).findFirst().orElseThrow();
            assertEquals("not ours", Files.readString(other));
        }
    }

    @Test void competingConfirmationsCanOnlyChangeTheWorkspaceOnce() throws Exception {
        var proposal = confirmed();
        var one = prepare(proposal, Set.of(1));
        var two = prepare(proposal, Set.of(1));
        var gate = new CountDownLatch(1);
        var count = new AtomicInteger();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var runs = List.of(one, two).stream().map(plan -> executor.submit(() -> {
                gate.await(5, TimeUnit.SECONDS);
                try {
                    assertEquals(List.of(WRITTEN), states(plan.confirm(() -> false, id -> count.incrementAndGet())));
                    return 1;
                } catch (IllegalStateException used) { return 0; }
            })).toList();
            gate.countDown();
            assertEquals(1, runs.getFirst().get(5, TimeUnit.SECONDS) + runs.getLast().get(5, TimeUnit.SECONDS));
        }
        assertEquals(1, count.get());
        assertEquals(UPDATED_A, Files.readString(a));
        clean();
    }
}
