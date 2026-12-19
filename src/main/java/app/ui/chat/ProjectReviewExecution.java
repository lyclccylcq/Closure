package app.ui.chat;

import app.service.ChatProjectEdits.Item;
import app.service.ChatProjectEdits.Plan;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.TextArea;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.util.List;

import static app.ui.chat.ProjectReviewPane.*;

/** Confirmation uses the actual local plan, not any of the model's descriptions of it. */
final class ProjectReviewExecution extends VBox {
    private final TextArea contents = codeArea("exact-changes");
    private final CheckBox spaces = new CheckBox("显示空白");
    private final List<Item> items;
    private final String root;

    ProjectReviewExecution(Plan plan, List<Integer> changed, Runnable dismiss, Runnable confirm) {
        super(9);
        getStyleClass().add("review-body");
        setId("review-confirmation");
        items = plan.items();
        root = plan.project().toString();
        String operation = plan.undo() ? "撤销" : "写入";
        var heading = title("核对" + operation + "范围");
        var back = action("revise-plan", "返回调整", dismiss);
        Button commit = action("commit", "确认" + operation + " " + items.size() + " 份", confirm);
        primary(commit);
        commit.setDisable(!changed.isEmpty());
        getChildren().add(row(heading, spacer(), back, commit));

        var directory = paragraph("项目目录　" + plan.project());
        directory.setId("review-plan-root");
        directory.setMinWidth(0);
        directory.setMaxHeight(46);
        directory.setTooltip(new javafx.scene.control.Tooltip(plan.project().toString()));
        var impact = muted(plan.undo()
                ? "恢复所选文件在本次写入前的内容。不会更改 Git 暂存区，撤销后不能重做。"
                : "逐个替换所选工作区文件，不暂存、不提交、不运行测试。请先在编辑器里保存更改。");
        impact.setWrapText(true);
        impact.setMinHeight(Region.USE_PREF_SIZE);
        impact.setId("review-impact");
        spaces.setId("review-plan-spaces");
        spaces.setMinWidth(Region.USE_PREF_SIZE);
        spaces.setOnAction(event -> render());
        contents.setAccessibleText(operation + "目标与实际改动");
        VBox.setVgrow(contents, Priority.ALWAYS);
        getChildren().addAll(directory, row(grow(impact), spaces));
        if (!changed.isEmpty()) {
            var alert = paragraph("下列材料已变化或无法复核，已禁止本次" + operation + "。材料编号 " + changed);
            alert.getStyleClass().add("edit-alert");
            alert.setId("review-changed");
            getChildren().add(alert);
        }
        getChildren().add(contents);
        render();
    }

    private void render() {
        var result = new StringBuilder("项目目录  ").append(root).append("\n\n");
        for (var file : items) {
            if (!result.isEmpty()) result.append("\n");
            result.append("文件 ").append(file.source()).append("   ").append(file.name()).append('\n');
            result.append("共 ").append(file.edits().size()).append(" 处    ").append(file.fromBytes())
                    .append(" B  →  ").append(file.toBytes()).append(" B\n");
            int offset = 0;
            for (var edit : file.edits()) {
                int from = edit.first(), to = from + offset;
                result.append('\n');
                for (String line : edit.before()) append(result, "−", from++, line);
                for (String line : edit.after()) append(result, "+", to++, line);
                offset += edit.after().size() - edit.before().size();
            }
        }
        contents.setText(result.toString());
        contents.positionCaret(0);
    }

    private void append(StringBuilder out, String sign, int line, String text) {
        out.append(sign).append(' ').append(line).append(" │ ")
                .append(spaces.isSelected() ? text.replace(" ", "·").replace("\t", "→   ") : text)
                .append('\n');
    }
}
