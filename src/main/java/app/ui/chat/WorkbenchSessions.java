package app.ui.chat;

import app.character.CharacterActivityListener;
import app.memory.ConversationStore;
import app.memory.Conversations;
import app.service.ChatService;
import app.service.ChatSpeechController;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.scene.control.ListView;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** FX owner of the session list and its chat views. Persistent services belong to Conversations. */
final class WorkbenchSessions extends ListView<WorkbenchSessions.Session> implements AutoCloseable {
    private static final String NEW_TITLE = "新会话";

    private record Snapshot(List<ConversationStore.Session> rows, String activeId) {}

    private final Conversations conversations;
    private final Supplier<ChatService> services;
    private final ChatSpeechController speech;
    private final CharacterActivityListener activity;
    private final Consumer<String> reportFailure;
    private final ReadOnlyObjectWrapper<Session> current = new ReadOnlyObjectWrapper<>();
    private long revision;
    private boolean replacing;
    private boolean closed;

    WorkbenchSessions(Conversations conversations, Supplier<ChatService> services, ChatSpeechController speech,
                      CharacterActivityListener activity, Consumer<String> reportFailure) {
        this.conversations = conversations;
        this.services = services;
        this.speech = speech;
        this.activity = Objects.requireNonNull(activity);
        this.reportFailure = reportFailure;
        setId("workbench-sessions");
        setMinHeight(42);
        setAccessibleText(WorkbenchWindow.DISPLAY_NAME + " 会话");
        getStyleClass().add("workbench-session-list");
        getSelectionModel().selectedItemProperty().addListener((property, previous, selected) -> publishSelection());
    }

    Session current() { return current.get(); }

    ReadOnlyObjectProperty<Session> currentProperty() { return current.getReadOnlyProperty(); }

    private void publishSelection() {
        if (replacing) return;
        Session selected = getSelectionModel().getSelectedItem();
        if (selected == current()) return;
        if (!closed && conversations != null && selected != null && selected.service.persistent()) {
            conversations.active(selected.id());
        }
        current.set(selected);
    }

    void create(Path project) {
        if (closed) return;
        if (conversations == null) {
            add(services.get(), NEW_TITLE);
            return;
        }
        String scope = project == null ? "" : project.toString();
        conversations.create(scope).whenComplete((service, error) -> Platform.runLater(() -> {
            if (closed) return;
            if (error != null) reportFailure.accept("创建失败：" + MemoryWindow.explain(error));
            else add(service, NEW_TITLE);
        }));
    }

    void addTemporary() {
        if (!closed) add(conversations.temporary(), "临时聊天");
    }

    private void add(ChatService service, String title) {
        var session = new Session(service, speech, activity, title);
        getItems().addFirst(session);
        getSelectionModel().select(session);
    }

    void resume(ConversationStore.Session row) {
        if (closed) return;
        // The desktop can archive a conversation while the workbench is open.
        getItems().stream().filter(item -> item.id().equals(row.id())).findFirst().ifPresentOrElse(
                getSelectionModel()::select, () -> add(conversations.service(row), row.title()));
        scrollTo(getSelectionModel().getSelectedIndex());
    }

    void invalidateReload() { ++revision; }

    void reload() {
        if (closed || conversations == null) return;
        long ticket = ++revision;
        conversations.sessions().thenCombine(conversations.active(), Snapshot::new)
                .whenComplete((snapshot, error) -> Platform.runLater(() -> {
                    if (closed || ticket != revision) return;
                    if (error != null) reportFailure.accept(MemoryWindow.explain(error));
                    else reconcile(snapshot);
                }));
    }

    private void reconcile(Snapshot snapshot) {
        String retained = current() == null ? snapshot.activeId() : current().id();
        var previous = new HashMap<String, Session>();
        var temporary = new ArrayList<Session>();
        for (Session item : getItems()) {
            if (item.service.persistent()) previous.put(item.id(), item);
            else temporary.add(item);
        }
        var next = new ArrayList<Session>();
        for (var row : snapshot.rows()) {
            Session item = previous.remove(row.id());
            if (item == null) item = new Session(conversations.service(row), speech, activity, row.title());
            else item.setTitle(row.title());
            next.add(item);
        }
        next.addAll(temporary);
        previous.values().forEach(Session::close);

        // JavaFX may briefly select another row during setAll. Never persist that intermediate
        // selection or interrupt the current chat just because its position changed.
        replacing = true;
        try {
            if (!getItems().equals(next)) getItems().setAll(next);
            next.stream().filter(item -> item.id().equals(retained)).findFirst()
                    .or(() -> next.stream().filter(Session::daily).findFirst())
                    .or(() -> next.stream().findFirst())
                    .ifPresentOrElse(getSelectionModel()::select, getSelectionModel()::clearSelection);
        } finally {
            replacing = false;
        }
        publishSelection();
    }

    void remove(Session target, Runnable removed, Consumer<Throwable> failed) {
        if (closed) return;
        if (!target.service.persistent()) {
            finishRemoval(target);
            removed.run();
            return;
        }
        var operation = target.daily() ? conversations.clearTranscript(target.id()) : conversations.delete(target.id());
        operation.whenComplete((unused, error) -> Platform.runLater(() -> {
            if (closed) return;
            if (error != null) {
                failed.accept(error);
                return;
            }
            finishRemoval(target);
            removed.run();
        }));
    }

    private void finishRemoval(Session target) {
        invalidateReload();
        if (!target.daily()) {
            if (current() == target) getItems().stream().filter(Session::daily).findFirst()
                    .ifPresent(getSelectionModel()::select);
            getItems().remove(target);
            target.close();
        }
        if (conversations != null) reload();
        else if (getItems().isEmpty()) create(null);
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        invalidateReload();
        getItems().forEach(Session::close);
        getItems().clear();
    }

    static final class Session implements AutoCloseable {
        final ChatService service;
        final ChatView chat;
        final StringProperty title = new SimpleStringProperty();
        private boolean named;

        private Session(ChatService service, ChatSpeechController speech, CharacterActivityListener activity, String name) {
            this.service = service;
            setTitle(name);
            chat = new ChatView(service, this::nameFromMessage, speech, activity);
        }

        String id() { return service.conversationId(); }
        boolean daily() { return "daily".equals(id()); }
        String action() {
            return !service.persistent() ? "关闭临时聊天" : daily() ? "清空记录" : "删除会话";
        }

        private void setTitle(String name) {
            title.set(name);
            named = !NEW_TITLE.equals(name);
        }

        private void nameFromMessage(String message) {
            if (named) return;
            String firstLine = message.strip().lines().findFirst().orElse("").strip();
            if (firstLine.codePointCount(0, firstLine.length()) > 30) {
                firstLine = firstLine.substring(0, firstLine.offsetByCodePoints(0, 30)) + "…";
            }
            title.set(firstLine);
            named = true;
        }

        @Override public void close() {
            chat.dispose();
            if (!service.persistent()) service.close();
        }
    }
}
