package app.ui.chat;

import app.service.ChatProjectEdits.State;
import app.ui.chat.ProjectReviewHistory.Entry;
import javafx.scene.control.*;
import javafx.scene.layout.*;

import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

import static app.ui.chat.ProjectReviewPane.*;

/** Only local, per-file outcomes appear in history. No model text is used for success or failure labels. */
final class ProjectReviewResults extends HBox {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("MM-dd  HH:mm:ss");
    private final Map<Entry, Button> buttons = new LinkedHashMap<>();
    private final VBox details = new VBox(10);
    private final Set<Integer> picked = new LinkedHashSet<>();
    private final Button undo;
    private Entry selected;

    ProjectReviewResults(List<Entry> entries, int focus, BiConsumer<Entry, Set<Integer>> preview) {
        super(16);
        getStyleClass().add("review-body");
        setId("review-results-page");
        undo = action("undo-preview", "核对撤销", () -> preview.accept(selected, Set.copyOf(picked)));
        undo.setDisable(true);
        primary(undo);
        var left = new VBox(8, title("本项目的操作"));
        for (var entry : entries) {
            String label = "第 " + entry.number() + " 次　" + (entry.receipt().undo() ? "撤销" : "写入")
                    + "  ·  " + entry.receipt().outcomes().size() + " 份\n" + DATE.format(entry.finished());
            var choice = action("record-" + entry.number(), label, () -> select(entry));
            choice.getStyleClass().add("proposal-file");
            choice.setMinWidth(0);
            choice.setMaxWidth(Double.MAX_VALUE);
            buttons.put(entry, choice);
            left.getChildren().add(choice);
        }
        var index = scroll(left);
        index.setPrefWidth(225);
        index.setMinWidth(216);
        var rows = scroll(details);
        VBox.setVgrow(rows, Priority.ALWAYS);
        var right = new VBox(10, rows, row(spacer(), undo));
        getChildren().addAll(index, grow(right));
        if (entries.isEmpty()) {
            details.getChildren().addAll(title("这里还没有记录"), paragraph("写入或撤销后，可以在这里逐项核对结果。"));
            undo.setVisible(false);
        } else select(entries.stream().filter(entry -> entry.number() == focus).findFirst().orElse(entries.getFirst()));
    }

    private static ScrollPane scroll(VBox pane) {
        var scroll = new ScrollPane(pane);
        scroll.getStyleClass().add("review-scroll");
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setMinWidth(0);
        return scroll;
    }

    private void select(Entry entry) {
        selected = entry;
        picked.clear();
        buttons.forEach((key, button) -> {
            button.getStyleClass().remove("review-attached");
            if (key == entry) button.getStyleClass().add("review-attached");
        });
        var result = entry.receipt();
        var ids = result.undoable();
        String verb = result.undo() ? "撤销结果　·　对应第 " + entry.undoOf() + " 次写入" : "写入结果";
        var heading = title("第 " + entry.number() + " 次　" + verb);
        heading.setId("review-operation");
        details.getChildren().setAll(heading, paragraph(result.project().toString()));
        for (var outcome : result.outcomes()) {
            int source = outcome.source();
            var path = paragraph(source + "   " + outcome.name());
            var state = title(stateText(outcome.state()));
            state.setId("review-state-" + source);
            state.setMinWidth(Region.USE_PREF_SIZE);
            var row = row(grow(path), state);
            row.getStyleClass().add("edit-result");
            switch (outcome.state()) {
                case WRITTEN, UNDONE -> state.getStyleClass().add("edit-ok");
                case SKIPPED, STOPPED -> state.getStyleClass().add("review-muted");
                default -> state.getStyleClass().add("edit-alert");
            }
            if (ids.contains(source)) {
                var pick = new CheckBox();
                pick.setMinWidth(Region.USE_PREF_SIZE);
                pick.setAccessibleText("准备撤销 " + outcome.name());
                pick.setId("review-revert-" + source);
                pick.setOnAction(event -> {
                    if (pick.isSelected()) picked.add(source);
                    else picked.remove(source);
                    update();
                });
                row.getChildren().addFirst(pick);
            }
            details.getChildren().add(row);
        }
        var note = muted(ids.isEmpty() ? "这条记录没有可选的撤销项。" :
                "勾选要撤销的文件，再核对反向差异。文件有后续编辑时将保留当前内容。");
        note.setWrapText(true);
        details.getChildren().add(note);
        var detail = result.outcomes().stream().map(outcome -> switch (outcome.state()) {
            case CONFLICT -> "文件、目录或权限已变化，或有程序正在占用。请先核对当前版本，再重新选择。";
            case UNVERIFIED -> "替换可能已经生效。请先检查实际文件，避免重复操作。";
            case FAILED -> "操作未完成。请检查目录权限和可用空间，再重新选择。";
            default -> "";
        }).filter(text -> !text.isEmpty()).findFirst();
        if (detail.isPresent()) {
            var warning = paragraph(detail.get());
            warning.getStyleClass().add("edit-alert");
            details.getChildren().add(warning);
        }
        undo.setVisible(!ids.isEmpty());
        undo.setManaged(!ids.isEmpty());
        update();
    }

    private void update() {
        undo.setDisable(picked.isEmpty());
        undo.setText(picked.isEmpty() ? "核对撤销" : "核对撤销 " + picked.size() + " 份");
    }

    private static String stateText(State state) {
        return switch (state) {
            case WRITTEN -> "已写入";
            case UNDONE -> "已撤销";
            case CONFLICT -> "冲突";
            case FAILED -> "失败";
            case UNVERIFIED -> "需核对";
            case STOPPED -> "已停止";
            case SKIPPED -> "未执行";
        };
    }
}
