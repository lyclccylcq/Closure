package app.ui.chat;

import app.service.ChatProjectMaterials.Source;
import app.service.ChatProjectStructure;
import javafx.scene.control.*;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import static app.ui.chat.ProjectReviewPane.*;

/** Local navigation between the optional attachment and the selected lines behind it. */
final class ProjectReviewStructure extends HBox {
    private final ChatProjectStructure report;
    private final Label location = title("结构摘要");
    private final TextArea evidence = codeArea("structure-text");
    private final Button overview = action("overview", "回到摘要", this::overview);
    private final Label note = muted("");

    ProjectReviewStructure(ChatProjectStructure report) {
        super(16);
        this.report = report;
        setId("review-structure-page");
        getStyleClass().add("review-body");
        var index = new VBox(8);
        index.getStyleClass().add("review-index");
        index.getChildren().add(row(title("已选目录和文件"), spacer(), muted(report.items().size() + " 份")));
        String folder = "";
        for (var item : report.items()) {
            if (!folder.equals(item.folder())) {
                folder = item.folder();
                var label = muted(folder.equals("./") ? "项目根目录" : folder);
                label.setTooltip(new Tooltip(folder));
                label.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
                label.setMinWidth(0);
                index.getChildren().add(label);
            }
            String text = item.number() + "  " + item.name() + "  ·  " + item.kind() + "  " + item.range();
            index.getChildren().add(jump("file-" + item.number(), text, item.number(), 0));
        }
        var heading = row(title("导入线索"), spacer(), muted(report.links().size() + " 处"));
        heading.getStyleClass().add("review-imports");
        index.getChildren().add(heading);
        if (report.links().isEmpty()) {
            var empty = muted("未匹配到明确的导入。可保留文件开头、导入和声明行后再试。");
            empty.setWrapText(true);
            index.getChildren().add(empty);
        }
        int n = 0;
        for (var link : report.links()) {
            String id = "link-" + ++n;
            var origin = jump(id + "-from", "导入  " + caption(link.from()) + "  ·  第 " + link.line() + " 行",
                    link.from(), link.line());
            var target = jump(id + "-to", "→  " + caption(link.to())
                    + (link.byPath() ? "  ·  相对路径" : "  ·  第 " + link.typeLine() + " 行"),
                    link.to(), link.typeLine());
            var linkBox = new VBox(3, origin, target);
            linkBox.getStyleClass().add("review-link");
            if (!link.byPath()) linkBox.getChildren().add(jump(id + "-package",
                    "包名  " + caption(link.to()) + "  ·  第 " + link.packageLine() + " 行", link.to(), link.packageLine()));
            index.getChildren().add(linkBox);
        }
        var scroll = new ScrollPane(index);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.getStyleClass().add("review-scroll");
        scroll.prefWidthProperty().bind(javafx.beans.binding.Bindings.max(284,
                javafx.beans.binding.Bindings.min(widthProperty().multiply(.36), 440)));
        scroll.setMinWidth(Region.USE_PREF_SIZE);
        scroll.setMaxWidth(Region.USE_PREF_SIZE);
        location.setMinWidth(0);
        location.setPrefWidth(0);
        location.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
        location.setId("review-structure-location");
        evidence.setAccessibleText("结构摘要或所选材料原文节选");
        note.setWrapText(true);
        VBox.setVgrow(evidence, Priority.ALWAYS);
        var body = new VBox(10, row(grow(location), overview), evidence, note);
        body.setMinWidth(0);
        body.setPrefWidth(0);
        setHgrow(body, Priority.ALWAYS);
        getChildren().addAll(scroll, body);
        overview();
    }

    private String caption(int number) {
        return number + " · " + java.nio.file.Path.of(report.source(number).name()).getFileName();
    }

    private Button jump(String id, String text, int number, int line) {
        var button = action("structure-" + id, text, () -> show(number, line));
        button.setMaxWidth(Double.MAX_VALUE);
        button.setMinWidth(0);
        button.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
        button.getStyleClass().add("review-ref");
        String full = report.source(number).label();
        button.setTooltip(new Tooltip(full));
        button.setAccessibleText(text + "  " + full);
        return button;
    }

    private void overview() {
        location.setText("结构摘要");
        location.setTooltip(null);
        evidence.setText(report.summary());
        evidence.positionCaret(0);
        note.setText("核对 Java 类型和 JS / TS 相对导入。差异只列版本，实际调用需另查。");
        overview.setDisable(true);
    }

    private void show(int number, int line) {
        Source file = report.source(number);
        location.setText(number + " · " + (line == 0 ? file.label() : file.reference(line)));
        location.setTooltip(new Tooltip(location.getText()));
        overview.setDisable(false);
        int first = Math.max(file.first(), line - 4);
        int last = Math.min(file.last(), line == 0 ? first + 11 : line + 4);
        StringBuilder text = new StringBuilder();
        int start = 0, end = 0;
        for (int i = first; i <= last; i++) {
            if (i > first) text.append('\n');
            if (line == i) start = text.length();
            String row = file.line(i);
            if (row.length() > 1200) row = row.substring(0, Character.isHighSurrogate(row.charAt(1199)) ? 1199 : 1200) + "…";
            text.append(i).append(" │ ").append(row);
            if (line == i) end = text.length();
        }
        evidence.setText(text.toString());
        evidence.requestFocus();
        evidence.selectRange(start, end);
        note.setText("本机节选 · 材料 " + number + " 第 " + first + "–" + last + " 行。长行会省略，发送范围请在材料页核对。");
    }
}
