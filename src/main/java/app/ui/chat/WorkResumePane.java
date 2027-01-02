package app.ui.chat;

import app.memory.ConversationStore;
import app.memory.ConversationStore.WorkItem;
import app.memory.ConversationStore.WorkSource;
import app.memory.Conversations;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.function.Consumer;

/** A local, read-only view of the current session's work. No chat or project analysis is started. */
final class WorkResumePane extends VBox {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("MM-dd  HH:mm")
            .withZone(ZoneId.systemDefault());
    private final Conversations conversations;
    private final String ownerId;
    private final ListView<WorkItem> items = new ListView<>();
    private final Label summary = label("", "daily-subtitle");
    private final Label status = label("", "daily-subtitle");
    private final Label category = label("", "daily-accent");
    private final Label session = label("", "daily-subtitle");
    private final Label validity = label("", "daily-subtitle");
    private final TextArea detail = new TextArea();
    private final HBox actions;
    private final Button original;
    private boolean closed;
    private boolean showingSource;
    private long revision;

    WorkResumePane(Conversations conversations, String ownerId, String project, Runnable back,
                   Consumer<ConversationStore.Session> resume, Consumer<ConversationStore.Memory> edit) {
        this.conversations = conversations;
        this.ownerId = ownerId;
        setId("work-overview");
        getStylesheets().add(getClass().getResource("/ui/daily-tools.css").toExternalForm());
        getStyleClass().add("daily-page");

        Label title = label("继续上次工作", "daily-title");
        var refresh = button("work-refresh", "刷新", this::refresh);
        var exit = button("work-back", "返回对话", back);
        var header = row(title, spacer(), refresh, exit);
        var scope = label(project.isEmpty() ? "普通会话  /  未绑定项目" : project, "daily-subtitle");
        scope.setId("work-scope");
        scope.setMaxWidth(Double.MAX_VALUE);
        scope.setTextOverrun(OverrunStyle.LEADING_ELLIPSIS);
        scope.setTooltip(new Tooltip(scope.getText()));

        items.setId("work-items");
        items.setPlaceholder(label("暂无记录", "daily-subtitle"));
        items.setCellFactory(list -> new WorkCell());
        items.getSelectionModel().selectedItemProperty().addListener((p, previous, selected) -> select(selected));
        items.setMinWidth(190);
        items.prefWidthProperty().bind(widthProperty().multiply(.41));
        original = button("work-original", "查看原话", this::toggleSource);
        var correct = button("work-edit", "更正记忆", () -> resolve(source -> edit.accept(selected().memory())));
        var go = button("work-resume", "回到原会话", () -> resolve(source -> resume.accept(source.session())));
        go.getStyleClass().add("daily-primary");
        actions = row(original, correct, spacer(), go);

        detail.setId("work-detail");
        detail.setEditable(false);
        detail.setWrapText(true);
        detail.setPrefColumnCount(1);
        detail.setMinHeight(60);
        detail.getStyleClass().add("daily-detail");
        VBox.setVgrow(detail, Priority.ALWAYS);
        session.setMaxWidth(Double.MAX_VALUE);
        var right = new VBox(12, category, session, detail, validity, actions);
        right.setMinWidth(315);
        right.getStyleClass().add("daily-panel");
        HBox.setHgrow(right, Priority.ALWAYS);
        var body = new HBox(12, items, right);
        body.setMinHeight(0);
        VBox.setVgrow(body, Priority.ALWAYS);
        status.setId("work-status");
        status.setWrapText(true);
        getChildren().addAll(header, scope, summary, body, status);
        refresh();
    }

    private void refresh() {
        if (closed) return;
        var last = selected();
        items.getItems().clear();
        select(null);
        summary.setText("正在读取本机记忆…");
        long ticket = ++revision;
        conversations.read(store -> store.workItems(ownerId)).whenComplete((records, error) -> Platform.runLater(() -> {
            if (closed || ticket != revision) return;
            if (error != null) {
                summary.setText("暂时无法读取工作记录");
                status.setText(MemoryWindow.explain(error));
                return;
            }
            if (records.isEmpty()) {
                summary.setText("这个范围还没有工作记录");
                detail.setText("在对话中说说决定或下一步，例如“启动速度还需要优化”。开启自动记忆后，可以在这里查看。");
                return;
            }
            summary.setText(String.join("     ", List.of("待办", "进展", "项目约定", "完成").stream()
                    .map(name -> name + "  " + records.stream().filter(item -> item.category().equals(name)).count())
                    .toList()));
            items.getItems().setAll(records);
            int index = last == null ? 0 : Math.max(0, records.indexOf(last));
            items.getSelectionModel().select(index);
            items.scrollTo(index);
        }));
    }

    private WorkItem selected() { return items.getSelectionModel().getSelectedItem(); }

    private void select(WorkItem item) {
        ++revision;
        actions.setDisable(item == null);
        showingSource = false;
        original.setText("查看原话");
        category.setText(item == null ? "工作记录" : item.category() + "   /   " + DATE.format(Instant.ofEpochMilli(item.memory().updated())));
        session.setText(item == null ? "" : (item.corrected() ? "已更正  ·  " : "") + "来自「" + item.sessionTitle() + "」");
        validity.setText(item == null ? "" : item.memory().expires() == 0 ? "长期约定"
                : "有效至  " + DATE.format(Instant.ofEpochMilli(item.memory().expires())));
        detail.setText(item == null ? "" : item.memory().value());
        status.setText("工作进度保留 14 天。只读取本机记录，返回原会话会保留两边的草稿。");
    }

    private void toggleSource() {
        if (showingSource) {
            select(selected());
            return;
        }
        resolve(source -> {
            showingSource = true;
            category.setText("你的原话");
            detail.setText(source.words());
            original.setText("查看记录");
            status.setText("原话保留发送时的内容，可能包含后来更新的事项。");
        });
    }

    private void resolve(Consumer<WorkSource> action) {
        WorkItem item = selected();
        if (item == null || closed) return;
        long ticket = ++revision;
        actions.setDisable(true);
        conversations.read(store -> store.workSource(ownerId, item)).whenComplete((source, error) -> Platform.runLater(() -> {
            if (closed || ticket != revision) return;
            if (error != null || source == null) {
                items.getItems().clear();
                summary.setText("请刷新工作记录");
                status.setText(error == null ? "记录已变更、过期或移除。" : MemoryWindow.explain(error));
                return;
            }
            actions.setDisable(false);
            action.accept(source);
        }));
    }

    void close() {
        closed = true;
        ++revision;
        items.getItems().clear();
        detail.clear();
    }

    private static Region spacer() {
        var fill = new Region();
        HBox.setHgrow(fill, Priority.ALWAYS);
        return fill;
    }

    private static HBox row(javafx.scene.Node... children) {
        var row = new HBox(8, children);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private static Label label(String text, String style) {
        Label label = new Label(text);
        label.getStyleClass().add(style);
        return label;
    }

    private static Button button(String id, String title, Runnable action) {
        var button = new Button(title);
        button.setId(id);
        button.getStyleClass().add("workbench-action");
        button.setOnAction(event -> action.run());
        return button;
    }

    private static final class WorkCell extends ListCell<WorkItem> {
        private final Label kind = label("", "daily-accent");
        private final Label when = label("", "daily-subtitle");
        private final Label words = label("", "daily-line");
        private final VBox card = new VBox(6, row(kind, spacer(), when), words);

        WorkCell() {
            card.prefWidthProperty().bind(widthProperty().subtract(28));
            words.setMaxWidth(Double.MAX_VALUE);
        }

        @Override protected void updateItem(WorkItem item, boolean empty) {
            super.updateItem(item, empty);
            setGraphic(null);
            setAccessibleText(null);
            if (empty || item == null) return;
            kind.setText(item.category() + (item.corrected() ? "  ·  已更正" : ""));
            when.setText(DATE.format(Instant.ofEpochMilli(item.memory().updated())));
            words.setText(item.memory().value().replaceAll("\\s+", " "));
            setAccessibleText(kind.getText() + " " + words.getText());
            setGraphic(card);
        }
    }
}
