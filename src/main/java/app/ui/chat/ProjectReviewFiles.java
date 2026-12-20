package app.ui.chat;

import app.service.ChatProjectMaterials.Source;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static app.ui.chat.ProjectReviewPane.*;

/** Local file selections and live line ranges. Invalid edits cannot silently expand a selection. */
final class ProjectReviewFiles {
    private static final class Row {
        final Source original;
        String first, last;
        Source range;
        Row(Source original) {
            this.original = original;
            first = "1";
            last = Integer.toString(original.totalLines());
            range = original;
        }
    }

    final VBox listing = new VBox(9);
    final VBox inspector = new VBox(9);
    private final Label count = title("本轮材料");
    private final Label name = title("源码预览");
    private final Label total = muted("");
    private final TextField from = number("from", "起始行");
    private final TextField to = number("to", "结束行");
    private final HBox range = row(muted("第"), from, muted("到"), to, muted("行"), total);
    private final ListView<Row> files = new ListView<>();
    private final TextArea code = codeArea("source");
    private final Consumer<String> status;
    private final Runnable changed;
    private boolean selecting;

    ProjectReviewFiles(Runnable add, Runnable diff, Runnable changed, Consumer<String> status) {
        this.changed = changed;
        this.status = status;
        var choose = action("add", "选择文件", add);
        var patch = action("diff", "添加差异", diff);
        choose.getStyleClass().add("review-addition");
        patch.getStyleClass().add("review-addition");
        files.setId("review-files");
        files.setAccessibleText("本轮材料与行范围");
        files.getStyleClass().add("review-files");
        files.setPlaceholder(muted("选择文件或一份 Git 差异"));
        files.setMinHeight(74);
        files.setCellFactory(view -> new ListCell<>() {
            { setMinWidth(0); prefWidthProperty().bind(view.widthProperty().subtract(18)); }
            @Override protected void updateItem(Row item, boolean empty) {
                super.updateItem(item, empty);
                setText(null);
                setTooltip(null);
                if (empty || item == null) { setGraphic(null); return; }
                String path = item.original.label();
                var file = title(path);
                file.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
                file.setMinWidth(0);
                var details = muted(item.range == null ? "需要修正行范围" : describe(item.range));
                var body = new VBox(3, file, details);
                body.setMinWidth(0);
                HBox.setHgrow(body, Priority.ALWAYS);
                var remove = action("remove-" + getIndex(), "移除", () -> remove(item));
                remove.getStyleClass().add("review-minor");
                remove.setAccessibleText("移除 " + path);
                setGraphic(row(body, remove));
                setTooltip(new Tooltip(path));
            }
        });
        files.getSelectionModel().selectedItemProperty().addListener((property, old, current) -> select(current));
        from.textProperty().addListener((p, old, value) -> updateRange());
        to.textProperty().addListener((p, old, value) -> updateRange());
        code.setAccessibleText("所选材料的原始行号和文本");
        code.setPromptText("加入材料后可在这里调整发送范围。");
        VBox.setVgrow(files, Priority.ALWAYS);
        VBox.setVgrow(code, Priority.ALWAYS);
        listing.getChildren().addAll(row(count, spacer(), choose, patch), files);
        name.setPrefWidth(0);
        range.setMinWidth(Region.USE_PREF_SIZE);
        inspector.getChildren().addAll(row(grow(name), range), code);
        listing.setMinHeight(0);
        inspector.setMinHeight(0);
        select(null);
    }

    private static TextField number(String id, String label) {
        var value = new TextField();
        value.setId("review-" + id);
        value.setAccessibleText(label);
        value.setAlignment(Pos.CENTER);
        value.setPrefColumnCount(5);
        value.setMinWidth(56);
        value.setMaxWidth(68);
        value.setTextFormatter(new TextFormatter<>(change ->
                change.getControlNewText().matches("[0-9]{0,5}") ? change : null));
        return value;
    }

    void add(List<Source> additions) {
        int added = 0;
        for (Source source : additions) {
            if (files.getItems().stream().noneMatch(item -> item.original.sameMaterial(source))) {
                files.getItems().add(new Row(source));
                added++;
            }
        }
        if (added != 0) {
            changed.run();
            files.getSelectionModel().selectLast();
            files.scrollTo(size() - 1);
        }
        refreshCount();
        if (added == 0) status.accept("已在本轮清单中，无需重复选择。");
    }

    private void remove(Row item) {
        files.getItems().remove(item);
        changed.run();
        if (size() > 0 && files.getSelectionModel().isEmpty()) files.getSelectionModel().selectFirst();
        refreshCount();
        status.accept(LOCAL_NOTE);
    }

    private void refreshCount() {
        count.setText("材料 " + size() + "/" + app.service.ChatProjectMaterials.MAX_FILES);
    }

    private void select(Row item) {
        selecting = true;
        name.setText(item == null ? "材料预览" : item.original.label());
        name.setTooltip(item == null ? null : new Tooltip(item.original.label()));
        name.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
        from.setText(item == null ? "" : item.first);
        to.setText(item == null ? "" : item.last);
        total.setText(item == null ? "" : "共 " + item.original.totalLines() + " 行");
        range.setVisible(item != null);
        range.setManaged(item != null);
        selecting = false;
        refreshCount();
        if (item != null) updateRange();
        else code.clear();
    }

    private void updateRange() {
        Row item = files.getSelectionModel().getSelectedItem();
        if (item == null || selecting) return;
        if (!item.first.equals(from.getText()) || !item.last.equals(to.getText())) changed.run();
        item.first = from.getText();
        item.last = to.getText();
        try {
            int first = item.first.isEmpty() ? 0 : Integer.parseInt(item.first);
            int last = item.last.isEmpty() ? 0 : Integer.parseInt(item.last);
            item.range = item.original.range(first, last);
            var visible = item.range.numbered();
            boolean large = item.range.size() > app.service.ChatProjectMaterials.MAX_BYTES;
            if (large && visible.length() > 12_000) {
                int end = Character.isHighSurrogate(visible.charAt(11_999)) ? 11_999 : 12_000;
                visible = visible.substring(0, end) + "\n…本地预览已截取。请缩小行范围后查看完整内容。";
            }
            code.setText(visible);
            code.positionCaret(0);
            status.accept(large ? "这份材料超过单轮上限，请先缩小行范围。"
                    : item.range.isPatch() ? "按竖线左侧序号选择。方括号里是对应的旧行和新行，跳号表示省略了未修改的行。"
                    : LOCAL_NOTE);
        } catch (IOException invalid) {
            item.range = null;
            code.clear();
            status.accept(invalid.getMessage());
        }
        files.refresh();
    }

    int size() { return files.getItems().size(); }

    List<Source> selections() throws IOException {
        var list = new ArrayList<Source>();
        for (Row row : files.getItems()) {
            if (row.range == null) {
                files.getSelectionModel().select(row);
                throw new IOException("有一处行范围无效，请修正后再核对。");
            }
            list.add(row.range);
        }
        return List.copyOf(list);
    }

    void invalidate(java.util.Set<String> names) {
        if (!files.getItems().removeIf(row -> names.contains(row.original.name()))) return;
        changed.run();
        if (size() > 0 && files.getSelectionModel().isEmpty()) files.getSelectionModel().selectFirst();
        select(files.getSelectionModel().getSelectedItem());
    }

    void clear() {
        files.getItems().clear();
        changed.run();
        select(null);
    }
}
