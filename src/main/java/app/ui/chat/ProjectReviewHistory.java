package app.ui.chat;

import app.service.ChatProjectEdits.Plan;
import app.service.ChatProjectEdits.Receipt;
import app.service.ChatProjectMaterials;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntConsumer;

/** A bounded window-owned ledger. Neither source bytes nor records are persisted. */
final class ProjectReviewHistory implements AutoCloseable {
    static final int LIMIT = 12;

    record Entry(int number, int undoOf, LocalDateTime finished, ChatProjectMaterials project, Receipt receipt) { }

    private final List<Entry> entries = new ArrayList<>();
    private int nextNumber;
    private AtomicBoolean active;
    private boolean closed;

    synchronized List<Entry> records(ChatProjectMaterials project) {
        return entries.stream().filter(entry -> project.sameProject(entry.project())).toList();
    }

    synchronized boolean busy() { return active != null; }

    synchronized CompletableFuture<Entry> start(ChatProjectMaterials project, Plan plan, int undoOf,
                                                 AtomicBoolean stop, IntConsumer starting) {
        if (closed || busy() || !plan.belongsTo(project)
                || plan.undo() != (undoOf > 0) || (plan.undo() && records(project).stream()
                        .noneMatch(entry -> entry.number() == undoOf && plan.undoes(entry.receipt())))) {
            plan.close();
            return CompletableFuture.failedFuture(new IllegalStateException("无法执行，请重新核对。"));
        }
        active = stop;
        var result = new CompletableFuture<Entry>();
        Thread.startVirtualThread(() -> {
            try (plan) {
                var receipt = plan.confirm(stop::get, starting);
                Entry entry;
                synchronized (this) {
                    entry = new Entry(++nextNumber, undoOf, LocalDateTime.now(), project, receipt);
                    if (closed) receipt.close();
                    else {
                        entries.addFirst(entry);
                        if (entries.size() > LIMIT) entries.removeLast().receipt().close();
                    }
                    active = null;
                }
                result.complete(entry);
            } catch (RuntimeException failure) {
                synchronized (this) { active = null; }
                result.completeExceptionally(failure);
            }
        });
        return result;
    }

    synchronized boolean clear(ChatProjectMaterials project) {
        if (busy()) return false;
        entries.removeIf(entry -> {
            if (!project.sameProject(entry.project())) return false;
            entry.receipt().close();
            return true;
        });
        return true;
    }

    @Override public synchronized void close() {
        closed = true;
        if (active != null) active.set(true);
        entries.forEach(entry -> entry.receipt().close());
        entries.clear();
    }
}
