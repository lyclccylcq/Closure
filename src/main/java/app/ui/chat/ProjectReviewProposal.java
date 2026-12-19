package app.ui.chat;

import app.service.ChatProjectProposal;
import app.service.ChatProjectProposal.FileChange;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.IntConsumer;
import java.util.Map;

import static app.ui.chat.ProjectReviewPane.*;

/** File names, line numbers and the original side of the diff come from the local snapshot. */
final class ProjectReviewProposal extends HBox {
    private final Map<FileChange, Button> buttons = new LinkedHashMap<>();
    private final VBox tests = new VBox(7);
    private final VBox comparison = new VBox(10);
    private final Label location = title("");
    private final CheckBox spaces = new CheckBox("显示空白");
    private final ScrollPane changes = scroll(comparison);
    private FileChange selected;
    private final Set<Integer> picked = new LinkedHashSet<>();

    Set<Integer> selectedFiles() { return Set.copyOf(picked); }

    ProjectReviewProposal(ChatProjectProposal proposal, IntConsumer count) {
        super(16);
        setId("review-proposal");
        getStyleClass().add("review-body");
        var summary = paragraph(proposal.summary());
        summary.setId("review-proposal-summary");
        if (proposal.files().isEmpty()) {
            var empty = scroll(new VBox(12, title("没有建议改动"), summary));
            getChildren().add(grow(empty));
            return;
        }
        var index = new VBox(8, row(title("选择要写入的文件"), spacer(), muted(proposal.files().size() + " 份")));
        index.getStyleClass().add("review-results");
        for (var file : proposal.files()) {
            var label = file.source() + "   " + file.name();
            var button = action("change-" + file.source(), label, () -> select(file));
            button.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
            button.setTooltip(new Tooltip(label));
            button.setMinWidth(0);
            button.setMaxWidth(Double.MAX_VALUE);
            button.getStyleClass().add("proposal-file");
            var pick = new CheckBox();
            pick.setId("review-pick-" + file.source());
            pick.setAccessibleText("选入第 " + file.source() + " 份文件 " + file.name());
            pick.setTooltip(new Tooltip("只选中这一份文件的修改建议"));
            pick.setMinWidth(Region.USE_PREF_SIZE);
            pick.setOnAction(event -> {
                if (pick.isSelected()) picked.add(file.source());
                else picked.remove(file.source());
                count.accept(picked.size());
            });
            index.getChildren().add(row(pick, grow(button)));
            buttons.put(file, button);
        }
        tests.setId("review-tests");
        index.getChildren().addAll(title("建议与影响"), summary, tests);
        var left = scroll(index);
        left.prefWidthProperty().bind(javafx.beans.binding.Bindings.max(254,
                javafx.beans.binding.Bindings.min(widthProperty().multiply(.32), 360)));
        left.setMinWidth(244);
        location.setId("review-change-location");
        location.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
        spaces.setId("review-whitespace");
        spaces.setMinWidth(Region.USE_PREF_SIZE);
        spaces.setOnAction(event -> draw());
        changes.setId("review-blocks");
        VBox.setVgrow(changes, Priority.ALWAYS);
        var right = new VBox(10, row(grow(location), spaces), changes);
        getChildren().addAll(left, grow(right));
        select(proposal.files().getFirst());
    }

    private static ScrollPane scroll(Node content) {
        var scroll = new ScrollPane(content);
        scroll.getStyleClass().add("review-scroll");
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setMinWidth(0);
        return scroll;
    }

    private void select(FileChange file) {
        selected = file;
        buttons.forEach((key, button) -> {
            button.getStyleClass().remove("review-attached");
            if (key == file) button.getStyleClass().add("review-attached");
        });
        location.setText(file.source() + "   " + file.name());
        location.setTooltip(new Tooltip(file.name()));
        tests.getChildren().setAll(row(title("关联测试"), muted("未运行")));
        int n = 0;
        for (var check : file.tests()) {
            var step = paragraph(++n + "．" + check.step());
            step.setId("review-test-" + n);
            var expected = paragraph("预期　" + check.expect());
            expected.getStyleClass().add("proposal-expected");
            tests.getChildren().addAll(new VBox(0, step, expected));
        }
        changes.setVvalue(0);
        draw();
    }

    private void draw() {
        comparison.getChildren().clear();
        int n = 0, offset = 0;
        for (var edit : selected.edits()) {
            var block = new VBox(0);
            block.getStyleClass().add("proposal-block");
            var range = edit.first() == edit.last() ? "" + edit.first() : edit.first() + "–" + edit.last();
            var info = row(title("原第 " + range + " 行"), spacer(),
                    muted("− " + edit.before().size() + "    + " + edit.after().size()));
            info.getStyleClass().add("proposal-info");
            block.getChildren().add(info);
            String id = "review-block-" + (++n);
            int line = edit.first();
            for (String before : edit.before())
                block.getChildren().add(code(id, false, line++, before));
            line = edit.first() + offset;
            for (String after : edit.after())
                block.getChildren().add(code(id, true, line++, after));
            offset += edit.after().size() - edit.before().size();
            var reason = paragraph(edit.why());
            reason.getStyleClass().add("proposal-why");
            block.getChildren().add(reason);
            comparison.getChildren().add(block);
        }
    }

    private HBox code(String id, boolean added, int line, String value) {
        var number = new Label((added ? "+ " : "− ") + line);
        number.setMinWidth(64);
        number.getStyleClass().add("proposal-number");
        var code = new Label(spaces.isSelected() ? value.replace(" ", "·").replace("\t", "→   ") : value);
        code.setId(id + (added ? "-new-" : "-old-") + line);
        code.setWrapText(true);
        code.setAccessibleText((added ? "建议第 " : "原第 ") + line + " 行 " + value);
        var row = new HBox(6, number, grow(code));
        row.getStyleClass().addAll("proposal-line", added ? "proposal-new" : "proposal-old");
        return row;
    }
}
