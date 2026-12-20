package app.ui.chat;

import app.service.ChatProjectAnalysis;
import app.service.ChatProjectEdits;
import app.service.ChatProjectEdits.Plan;
import app.service.ChatProjectMaterials;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static app.service.ChatProjectEdits.State.*;
import static org.junit.jupiter.api.Assertions.*;

class ProjectReviewHistoryTest {
    @TempDir Path temp;

    private Plan prepare(ChatProjectMaterials project) throws Exception {
        Path file = Files.writeString(project.project().resolve("Notes.txt"), "old\n");
        var request = project.previewProposal(List.of(project.select(file)), "", "换一个值", null);
        var client = new ChatWindowLifecycleTest.Client();
        try (var analysis = new ChatProjectAnalysis(() -> client)) {
            var response = analysis.propose(request);
            var call = client.take();
            call.listener().onToken("""
                    {"summary":"更新第一行。","files":[{"source":1,
                    "edits":[{"first":1,"before":["old"],"after":["new"],"why":"更新文本。"}],
                    "tests":[{"step":"打开示例。","expect":"显示新值。"}]}]}
                    """);
            call.listener().onComplete();
            return ChatProjectEdits.prepare(response.get(5, TimeUnit.SECONDS), Set.of(1));
        }
    }

    private ProjectReviewHistory.Entry write(ProjectReviewHistory history, ChatProjectMaterials project) throws Exception {
        var result = history.start(project, prepare(project), 0, new AtomicBoolean(), id -> {})
                .get(5, TimeUnit.SECONDS);
        assertEquals(WRITTEN, result.receipt().outcomes().getFirst().state());
        return result;
    }

    @Test void identityIncludesDirectoryKeyAndRevokedPlansCannotBeReused() throws Exception {
        Path root = Files.createDirectory(temp.resolve("source"));
        var first = new ChatProjectMaterials(root);
        try (var history = new ProjectReviewHistory()) {
            var original = write(history, first);
            assertEquals(List.of(original), history.records(new ChatProjectMaterials(root)));
            var reverse = original.receipt().prepareUndo(Set.of(1));
            Files.move(root, temp.resolve("renamed"));
            var second = new ChatProjectMaterials(Files.createDirectory(root));
            assertFalse(first.sameProject(second));
            assertTrue(history.records(second).isEmpty());
            assertTrue(history.start(first, prepare(second), 0, new AtomicBoolean(), id -> {}).isCompletedExceptionally());
            assertEquals("old\n", Files.readString(root.resolve("Notes.txt")));
            var later = write(history, second);
            assertTrue(history.start(second, reverse, later.number(), new AtomicBoolean(), id -> {}).isCompletedExceptionally());
            var preview = later.receipt().prepareUndo(Set.of(1));
            assertTrue(history.start(second, preview, original.number(), new AtomicBoolean(), id -> {}).isCompletedExceptionally());
            assertEquals("new\n", Files.readString(root.resolve("Notes.txt")));
            var beforeClear = later.receipt().prepareUndo(Set.of(1));
            assertTrue(history.clear(second));
            assertTrue(history.records(second).isEmpty());
            assertThrows(IllegalStateException.class, () -> beforeClear.confirm(() -> false, id -> {}));
            assertEquals(List.of(original), history.records(first));
            assertEquals(List.of(1), original.receipt().undoable());
        }
    }

    @Test void boundedNewestFirstAndPurgesExpiredUndoCopiesEvenWhenAlreadyPreviewed() throws Exception {
        var a = new ChatProjectMaterials(Files.createDirectory(temp.resolve("a")));
        var b = new ChatProjectMaterials(Files.createDirectory(temp.resolve("b")));
        var history = new ProjectReviewHistory();
        try (history) {
            var earliest = write(history, a);
            var undo = earliest.receipt().prepareUndo(Set.of(1));
            for (int i = 0; i < ProjectReviewHistory.LIMIT; i++) write(history, b);
            assertTrue(history.records(a).isEmpty());
            assertTrue(earliest.receipt().undoable().isEmpty());
            assertThrows(IllegalStateException.class, () -> undo.confirm(() -> false, id -> {}));
            assertEquals(ProjectReviewHistory.LIMIT, history.records(b).size());
            assertEquals(2, history.records(b).getLast().number());
            assertEquals(1 + ProjectReviewHistory.LIMIT, history.records(b).getFirst().number());
        }
        assertTrue(history.records(b).isEmpty());
        assertTrue(history.start(a, prepare(a), 0, new AtomicBoolean(), id -> {}).isCompletedExceptionally());
    }

    @Test void duplicateDeliveryCannotRevokeQueuedWorkAndClosingBeforeStartRequestsStop() throws Exception {
        var project = new ChatProjectMaterials(Files.createDirectory(temp.resolve("queue")));
        var pending = new java.util.ArrayDeque<Runnable>();
        var history = new ProjectReviewHistory(pending::add);
        var first = prepare(project);
        var result = history.start(project, first, 0, new AtomicBoolean(), id -> {});
        assertTrue(history.start(project, first, 0, new AtomicBoolean(), id -> {}).isCompletedExceptionally());
        assertEquals(1, pending.size());
        pending.remove().run();
        var entry = result.get(2, TimeUnit.SECONDS);
        assertEquals(WRITTEN, entry.receipt().outcomes().getFirst().state());
        assertEquals(1, history.records(project).size());
        var second = prepare(project);
        var stop = new AtomicBoolean();
        var later = history.start(project, second, 0, stop, id -> {});
        history.close();
        assertTrue(stop.get());
        pending.remove().run();
        assertEquals(STOPPED, later.get(2, TimeUnit.SECONDS).receipt().outcomes().getFirst().state());
        assertTrue(history.records(project).isEmpty());
        assertTrue(entry.receipt().undoable().isEmpty());
        assertEquals("old\n", Files.readString(project.project().resolve("Notes.txt")));
    }

    @Test void rejectedThreadReleasesTheBatchAndDoesNotLeaveAReusablePlan() throws Exception {
        var project = new ChatProjectMaterials(Files.createDirectory(temp.resolve("queue")));
        var plan = prepare(project);
        try (var history = new ProjectReviewHistory(command -> {
            throw new java.util.concurrent.RejectedExecutionException();
        })) {
            assertTrue(history.start(project, plan, 0, new AtomicBoolean(), id -> {}).isCompletedExceptionally());
            assertFalse(history.busy());
            assertThrows(IllegalStateException.class, () -> plan.confirm(() -> false, id -> {}));
            assertTrue(history.records(project).isEmpty());
        }
    }

    @Test void onlyOneBatchRunsAndStopLeavesAnAccurateReceipt() throws Exception {
        var a = new ChatProjectMaterials(Files.createDirectory(temp.resolve("a")));
        var b = new ChatProjectMaterials(Files.createDirectory(temp.resolve("b")));
        var second = prepare(b);
        var gate = new CountDownLatch(1);
        var entered = new CountDownLatch(1);
        var stop = new AtomicBoolean();
        try (var history = new ProjectReviewHistory()) {
            var result = history.start(a, prepare(a), 0, stop, id -> {
                entered.countDown();
                try {
                    if (!gate.await(10, TimeUnit.SECONDS)) throw new IllegalStateException();
                } catch (InterruptedException error) { throw new IllegalStateException(error); }
            });
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                assertTrue(history.busy());
                assertFalse(history.clear(a));
                assertTrue(history.start(b, second, 0, new AtomicBoolean(), id -> {}).isCompletedExceptionally());
            } finally {
                stop.set(true);
                gate.countDown();
            }
            var entry = result.get(5, TimeUnit.SECONDS);
            assertEquals(List.of(entry), history.records(a));
            assertEquals(STOPPED, entry.receipt().outcomes().getFirst().state());
            assertTrue(entry.receipt().undoable().isEmpty());
            assertFalse(history.busy());
            assertEquals("old\n", Files.readString(a.project().resolve("Notes.txt")));
            assertEquals("old\n", Files.readString(b.project().resolve("Notes.txt")));
        }
    }
}
