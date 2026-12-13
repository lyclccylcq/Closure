package app.ui.chat;

import app.memory.ConversationStore;
import app.memory.Conversations;
import app.memory.Handoff;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.function.Consumer;
import java.util.function.Function;

/** The page borrows the workbench's chat services. Only explicit saves write local notes. */
final class HandoffPane extends BorderPane {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd  HH:mm");
    private final Conversations conversations;
    private final String owner;
    private final Consumer<ConversationStore.Session> exit;
    private final ListView<Handoff> history = new ListView<>();
    private final Label scope = label("handoff-scope", "");
    private final Label status = label("handoff-status", "");
    private final Label title = label("handoff-title", "");
    private final Label stamp = label("handoff-stamp", "");
    private final Label question = label("handoff-question", "");
    private final Label answer = label("handoff-answer", "");
    private final Label facts = label("handoff-facts", "");
    private final TextArea progress = field("progress", "本次进展", "确认做完了哪些事");
    private final TextArea pending = field("pending", "尚未处理", "还有哪些问题需要跟进");
    private final TextArea next = field("next", "下一步", "回来时，想先从哪里继续？");
    private final Button save = action("save", "保存交接", this::save);
    private final Button remove = action("delete", "删除记录", this::delete);
    private final Button resume = action("resume", "回到会话", this::resume);
    private final Button generate = action("generate", "生成交接", this::generate);
    private final ScrollPane scroll = new ScrollPane();
    private final Label empty = label("handoff-empty", "");
    private Handoff entry;
    private boolean rendering, busy, closed;

    HandoffPane(Conversations conversations, String owner, Consumer<ConversationStore.Session> exit) {
        this.conversations = conversations;
        this.owner = owner;
        this.exit = exit;
        setId("handoff-page");
        getStyleClass().add("workbench-conversation");
        var back = action("back", "返回 " + WorkbenchWindow.DISPLAY_NAME, () -> { if (mayLeave()) exit.accept(null); });
        var heading = label("handoff-heading", "工程部  /  交接记录");
        var header = new HBox(12, WorkbenchTheme.logo(), heading, scope, spacer(), back);
        header.getStyleClass().add("workbench-toolbar");
        header.setAlignment(Pos.CENTER_LEFT);
        setTop(header);

        generate.setGraphic(WorkbenchTheme.icon(WorkbenchTheme.NEW_SESSION));
        generate.setMaxWidth(Double.MAX_VALUE);
        ChatStyles.chamfer(generate, 9);
        history.setId("handoff-history");
        history.setAccessibleText("当前范围的交接记录，最近更新在前");
        history.getStyleClass().add("workbench-session-list");
        history.setPlaceholder(WorkbenchTheme.heading("还没有保存的交接"));
        history.setCellFactory(list -> new ListCell<>() {
            final Label name = new Label(), hint = new Label(), date = new Label();
            final VBox item = new VBox(4, name, hint, date);
            {
                name.getStyleClass().add("handoff-name");
                date.getStyleClass().add("handoff-date");
                hint.getStyleClass().add("handoff-hint");
                hint.setMinWidth(0);
                name.setMinWidth(0);
                setMinWidth(0);
                prefWidthProperty().bind(list.widthProperty().subtract(15));
                item.prefWidthProperty().bind(list.widthProperty().subtract(48));
            }
            @Override protected void updateItem(Handoff row, boolean blank) {
                super.updateItem(row, blank);
                setGraphic(blank || row == null ? null : item);
                if (blank || row == null) { setAccessibleText(null); return; }
                name.setText(row.title());
                String preview = row.notes().next().isEmpty() ? row.question() : row.notes().next();
                hint.setText(preview.lines().findFirst().orElse(""));
                date.setText(time(row.updated()));
                setAccessibleText(row.title() + " " + hint.getText() + " " + date.getText());
            }
        });
        history.getSelectionModel().selectedItemProperty().addListener((p, old, selected) -> {
            if (rendering || selected == null) return;
            if (mayLeave()) showEntry(selected);
            else select(old);
        });
        var sidebar = new VBox(12, generate, WorkbenchTheme.heading("历史交接"), history);
        sidebar.getStyleClass().add("workbench-navigation");
        sidebar.setPrefWidth(230);
        sidebar.setPadding(new Insets(18, 12, 12, 12));
        VBox.setVgrow(history, Priority.ALWAYS);
        setLeft(sidebar);

        title.setMinWidth(0);
        HBox.setHgrow(title, Priority.ALWAYS);
        var caption = new HBox(12, title, spacer(), stamp);
        caption.setAlignment(Pos.CENTER_LEFT);
        var source = new VBox(6, excerpt("博士", question), excerpt("可露", answer));
        source.getStyleClass().add("handoff-source");
        facts.setWrapText(true);
        var form = new VBox(12, caption, source,
                section("本次进展", progress), section("尚未处理", pending), section("下一步", next), facts);
        form.setPadding(new Insets(18, 24, 18, 24));
        scroll.setContent(form);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.getStyleClass().add("workbench-messages");
        setCenter(empty);

        status.setWrapText(true);
        status.setMinWidth(0);
        status.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(status, Priority.ALWAYS);
        var footer = new HBox(10, status, remove, resume, save);
        footer.setAlignment(Pos.CENTER_LEFT);
        footer.getStyleClass().add("handoff-footer");
        setBottom(footer);
        load(false);
    }

    private static HBox excerpt(String speaker, Label text) {
        var name = new Label(speaker);
        name.getStyleClass().add("handoff-speaker");
        name.setMinWidth(Region.USE_PREF_SIZE);
        text.setWrapText(true);
        text.setMinWidth(0);
        HBox.setHgrow(text, Priority.ALWAYS);
        return new HBox(12, name, text);
    }

    private static Region spacer() {
        var space = new Region();
        HBox.setHgrow(space, Priority.ALWAYS);
        return space;
    }

    private static String time(long updated) {
        return TIME.format(Instant.ofEpochMilli(updated).atZone(ZoneId.systemDefault()));
    }

    private static Label label(String id, String text) {
        var label = new Label(text);
        label.setId(id);
        return label;
    }

    private static TextArea field(String key, String title, String hint) {
        var field = new TextArea();
        field.setId("handoff-" + key);
        field.setAccessibleText(title);
        field.setPromptText(hint);
        field.setPrefRowCount(2);
        field.setWrapText(true);
        field.getStyleClass().add("handoff-field");
        return field;
    }

    private static VBox section(String text, TextArea field) {
        var label = new Label(text);
        label.setLabelFor(field);
        label.getStyleClass().add("handoff-section");
        return new VBox(5, label, field);
    }

    private static Button action(String key, String title, Runnable run) {
        var button = new Button(title);
        button.setId("handoff-" + key);
        button.setMinWidth(Region.USE_PREF_SIZE);
        button.getStyleClass().add("workbench-action");
        button.setOnAction(event -> run.run());
        return button;
    }

    private <T> void request(Function<ConversationStore, T> work, Consumer<T> done) {
        if (busy || closed) return;
        setBusy(true);
        status.setText("正在读取本机记录…");
        conversations.read(work).whenComplete((result, error) -> Platform.runLater(() -> {
            if (closed) return;
            setBusy(false);
            if (error != null) {
                status.setText(MemoryWindow.explain(error));
                return;
            }
            done.accept(result);
        }));
    }

    private void setBusy(boolean value) {
        busy = value;
        history.setDisable(value);
        generate.setDisable(value);
        scroll.setDisable(value);
        remove.setDisable(value || entry == null || !entry.saved());
        save.setDisable(value || entry == null);
        resume.setDisable(value || entry == null || !entry.saved());
    }

    private void generate() {
        if (mayLeave()) load(true);
    }

    private void load(boolean generateDraft) {
        request(s -> s.handoffs(owner), board -> {
            Handoff item = generateDraft || board.history().isEmpty() ? board.latest() : board.history().getFirst();
            present(board, item);
            if (generateDraft && item != null && item.saved()) status.setText("这轮对话已有交接，可以直接修改。");
        });
    }

    private void present(Handoff.Board board, Handoff item) {
        boolean personal = board.project().isEmpty();
        scope.setText(personal ? "未绑定项目" : WorkbenchProjectPane.fileName(Path.of(board.project())));
        scope.setTooltip(new Tooltip(personal ? "未绑定项目的普通会话" : board.project()));
        StringBuilder text = new StringBuilder(personal ? "个人记忆" : "项目记忆");
        if (board.memories().isEmpty()) text.append("  ·  暂无可用记录");
        for (var memory : board.memories())
            text.append("\n").append(ConversationStore.shortText(memory.toString(), 100));
        facts.setText(text.toString());
        empty.setText(board.latest() == null
                ? "这个会话还没有可以交接的对话。\n完成一轮对话后，再来生成交接。"
                : "还没有保存的交接记录。\n点「生成交接」整理最近一轮对话。");
        rendering = true;
        history.getItems().setAll(board.history());
        select(item != null && item.saved() ? item : null);
        showEntry(item);
    }

    private void select(Handoff item) {
        rendering = true;
        if (item == null) history.getSelectionModel().clearSelection();
        else {
            history.getSelectionModel().select(item);
            history.scrollTo(item);
        }
        rendering = false;
    }

    private void showEntry(Handoff item) {
        entry = item;
        setBusy(false);
        if (item == null) {
            setCenter(empty);
            status.setText("交接只保存在本机。");
            return;
        }
        setCenter(scroll);
        title.setText(item.title());
        title.setTooltip(new Tooltip(item.title()));
        stamp.setText(item.saved() ? time(item.updated()) : "待确认 · 交接草稿");
        question.setText(item.question());
        answer.setText(item.answer());
        progress.setText(item.notes().progress());
        pending.setText(item.notes().pending());
        next.setText(item.notes().next());
        save.setText(item.saved() ? "保存修改" : "保存交接");
        status.setText(item.saved() ? "仅保存在本机。清除来源会一并移除此记录。" : "已摘录最近一轮可用对话。核对后再保存。");
        scroll.setVvalue(0);
    }

    private boolean mayLeave() {
        if (busy || closed) return false;
        if (entry == null) return true;
        var notes = entry.notes();
        return (progress.getText().equals(notes.progress()) && pending.getText().equals(notes.pending())
                && next.getText().equals(notes.next())) || confirm("放弃这次尚未保存的修改？");
    }

    private boolean confirm(String text) {
        var alert = new Alert(Alert.AlertType.CONFIRMATION, text, ButtonType.OK, ButtonType.CANCEL);
        return alert.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK;
    }

    private void save() {
        Handoff.Notes notes;
        try { notes = new Handoff.Notes(progress.getText(), pending.getText(), next.getText()); }
        catch (IllegalArgumentException invalid) { status.setText(invalid.getMessage()); return; }
        Handoff current = entry;
        request(s -> {
            s.saveHandoff(owner, current, notes);
            return s.handoffs(owner);
        }, board -> {
            var saved = board.history().stream().filter(h -> h.source().equals(current.source())).findFirst();
            present(board, saved.orElse(null));
            status.setText(saved.isPresent() ? "交接已保存。博士，下次就从这里继续。" : "来源已变化，请重新生成。");
        });
    }

    private void delete() {
        Handoff current = entry;
        if (!confirm("删除这份交接记录？原会话和记忆会保留。")) return;
        request(s -> {
            s.deleteHandoff(owner, current);
            return s.handoffs(owner);
        }, board -> {
            present(board, board.history().isEmpty() ? null : board.history().getFirst());
            status.setText("已删除交接记录，原对话仍在。");
        });
    }

    private void resume() {
        if (!mayLeave()) return;
        Handoff current = entry;
        request(s -> s.handoffSource(owner, current), exit);
    }

    void dispose() { closed = true; }
}
