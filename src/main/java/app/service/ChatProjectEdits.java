package app.service;

import app.service.ChatProjectProposal.Edit;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

/** Explicit, single-use local plans. Preparation and confirmation both run off the UI thread. */
public final class ChatProjectEdits {
    private ChatProjectEdits() { }

    public enum State { WRITTEN, UNDONE, CONFLICT, FAILED, UNVERIFIED, STOPPED, SKIPPED }
    public record Outcome(int source, String name, State state) { }
    public record Item(int source, String name, int fromBytes, int toBytes, List<Edit> edits) {
        public Item { edits = List.copyOf(edits); }
    }

    private record Step(Item item, ChatProjectFile current, byte[] replacement) {
        Step reverse(ChatProjectFile updated) {
            var edits = new ArrayList<Edit>();
            int offset = 0;
            for (Edit e : item.edits()) {
                edits.add(new Edit(e.first() + offset, e.after(), e.before(), "恢复写入前的内容"));
                offset += e.after().size() - e.before().size();
            }
            var reversed = new Item(item.source(), item.name(), item.toBytes(), item.fromBytes(), edits);
            return new Step(reversed, updated, current.original());
        }

        Outcome outcome(State state) { return new Outcome(item.source(), item.name(), state); }
    }

    /** Select by reviewed material number only. No path, patch, or command is accepted. */
    public static Plan prepare(ChatProjectProposal proposal, Set<Integer> selected) throws IOException {
        if (!proposal.ready()) throw expired();
        Set<Integer> ids = Set.copyOf(selected);
        var files = proposal.files().stream().filter(file -> ids.contains(file.source())).toList();
        requireSelection(ids, files.size());
        var steps = new ArrayList<Step>();
        for (var file : files) {
            var source = proposal.review().sources().get(file.source() - 1);
            try {
                var before = ChatProjectFile.capture(source);
                byte[] after = before.apply(file.edits());
                var item = new Item(file.source(), source.name(), before.length(), after.length, file.edits());
                steps.add(new Step(item, before, after));
            } catch (IOException | RuntimeException failure) {
                throw new IOException("第 " + file.source() + " 份材料已变化或无法安全写入，请重新选择普通文件并核对换行和权限。");
            }
        }
        return new Plan(proposal.review().sources().getFirst().owner(), steps, null, proposal::consume);
    }

    private static IllegalStateException expired() {
        return new IllegalStateException("这次确认已失效，请重新核对。");
    }

    private static void requireSelection(Set<Integer> ids, int count) {
        if (ids.isEmpty() || ids.size() != count) throw new IllegalArgumentException("请在本轮可操作的文件中选择。");
    }

    public static final class Plan implements AutoCloseable {
        private final ChatProjectMaterials owner;
        private final List<Step> steps;
        private final boolean undo;
        private final Receipt history;
        private final BooleanSupplier claim;
        private final AtomicBoolean pending = new AtomicBoolean(true);

        private Plan(ChatProjectMaterials owner, List<Step> steps, Receipt history, BooleanSupplier claim) {
            this.owner = owner;
            this.steps = List.copyOf(steps);
            this.history = history;
            this.undo = history != null;
            this.claim = claim;
        }

        public Path project() { return owner.project(); }
        public boolean belongsTo(ChatProjectMaterials other) { return owner.sameProject(other); }
        public boolean undo() { return undo; }
        public boolean undoes(Receipt receipt) { return undo && history == receipt; }
        public List<Item> items() { return steps.stream().map(Step::item).toList(); }

        /** Read-only indication for the comparison screen. Confirmation always performs its own checks. */
        public List<Integer> changedSources() {
            return steps.stream().filter(step -> !step.current().unchanged()).map(step -> step.item().source()).toList();
        }

        /** Closing a preview discards it. It cannot be confirmed later. */
        @Override public void close() { pending.set(false); }

        /** Stop before the next atomic move. Never replay a completed or failed plan. */
        public Receipt confirm(BooleanSupplier stop, IntConsumer starting) {
            if (!pending.compareAndSet(true, false) || !claim.getAsBoolean()) throw expired();
            var result = run(stop, starting);
            if (history != null) history.finish(result);
            return result;
        }

        private Receipt run(BooleanSupplier stop, IntConsumer starting) {
            var outcomes = new ArrayList<>(steps.stream().map(s -> s.outcome(State.SKIPPED)).toList());
            var reverse = new ArrayList<Step>();
            // Validate the whole selection before staging any changes, then recheck each file under lock.
            for (int pass = 0; pass < 2; pass++) {
                for (int i = 0; i < steps.size(); i++) {
                    Step step = steps.get(i);
                    try {
                        if (stop.getAsBoolean()) throw new ChatProjectFile.Stopped();
                        if (pass == 0) {
                            step.current().verify();
                            continue;
                        }
                        starting.accept(step.item().source());
                        var updated = step.current().replace(step.replacement(), stop);
                        outcomes.set(i, step.outcome(undo ? State.UNDONE : State.WRITTEN));
                        if (!undo) reverse.add(step.reverse(updated));
                        continue;
                    } catch (ChatProjectFile.Stopped stopped) {
                        outcomes.set(i, step.outcome(State.STOPPED));
                    } catch (ChatProjectFile.Changed stale) {
                        outcomes.set(i, step.outcome(State.CONFLICT));
                    } catch (ChatProjectFile.Uncertain unknown) {
                        outcomes.set(i, step.outcome(State.UNVERIFIED));
                    } catch (IOException | RuntimeException failed) {
                        outcomes.set(i, step.outcome(State.FAILED));
                    }
                    return new Receipt(owner, undo, outcomes, reverse);
                }
            }
            return new Receipt(owner, undo, outcomes, reverse);
        }
    }

    /** In-memory rollback only for writes that were checked again after replacement. */
    public static final class Receipt implements AutoCloseable {
        private final ChatProjectMaterials owner;
        private final boolean undo;
        private final List<Outcome> outcomes;
        private final List<Step> reverse;
        private long revision;
        private boolean inProgress;

        private Receipt(ChatProjectMaterials owner, boolean undo, List<Outcome> outcomes, List<Step> reverse) {
            this.owner = owner;
            this.undo = undo;
            this.outcomes = List.copyOf(outcomes);
            this.reverse = new ArrayList<>(reverse);
        }

        public Path project() { return owner.project(); }
        public boolean undo() { return undo; }
        public List<Outcome> outcomes() { return outcomes; }
        public synchronized List<Integer> undoable() {
            return reverse.stream().map(step -> step.item().source()).toList();
        }

        public synchronized Plan prepareUndo(Set<Integer> selected) {
            var ids = Set.copyOf(selected);
            var chosen = reverse.stream().filter(step -> ids.contains(step.item().source())).toList();
            requireSelection(ids, chosen.size());
            if (inProgress) throw expired();
            long preview = revision;
            return new Plan(owner, chosen, this, () -> claim(preview));
        }

        private synchronized boolean claim(long preview) {
            if (inProgress || revision != preview) return false;
            inProgress = true;
            revision++;
            return true;
        }

        private synchronized void finish(Receipt result) {
            for (var entry : result.outcomes()) {
                switch (entry.state()) {
                    case UNDONE, CONFLICT, UNVERIFIED ->
                            reverse.removeIf(step -> step.item().source() == entry.source());
                    default -> { } // A skipped file can still be selected in a new undo preview.
                }
            }
            inProgress = false;
        }

        @Override public synchronized void close() {
            revision++;
            reverse.clear();
        }
    }
}
