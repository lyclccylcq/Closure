package app.ui.chat;

import javafx.collections.FXCollections;
import javafx.collections.transformation.FilteredList;
import javafx.scene.control.*;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

import static app.ui.chat.ProjectReviewPane.*;

/** Lists metadata only. A specific version is read after the user chooses it. */
final class ProjectReviewChanges extends VBox {
    final Button add;
    private final ListView<ProjectChanges.Candidate> list = new ListView<>();

    ProjectReviewChanges(List<ProjectChanges.Candidate> entries, Runnable refresh,
                         Consumer<ProjectChanges.Candidate> choose) {
        super(12);
        getStyleClass().add("review-body");
        var filter = new TextField();
        filter.setId("review-filter");
        filter.setPromptText("按文件名或相对路径筛选");
        filter.setAccessibleText("筛选可加入的改动");
        var items = new FilteredList<>(FXCollections.observableArrayList(entries));
        var count = muted("");
        count.textProperty().bind(javafx.beans.binding.Bindings.size(items).asString("%d 项可选"));
        filter.textProperty().addListener((p, old, next) -> {
            list.getSelectionModel().clearSelection();
            String query = next.strip().toLowerCase(Locale.ROOT);
            items.setPredicate(item -> item.relative().toString().toLowerCase(Locale.ROOT).contains(query));
        });
        list.setItems(items);
        list.setId("review-changes");
        list.getStyleClass().add("review-files");
        list.setAccessibleText("选择一个文件的已暂存差异或工作区差异");
        list.setPlaceholder(muted(entries.isEmpty() ? "没有可选的文本改动，试试刷新或返回选择文件。" : "没有匹配的文件。"));
        list.setCellFactory(view -> new ListCell<>() {
            { setMinWidth(0); prefWidthProperty().bind(view.widthProperty().subtract(20)); }

            @Override protected void updateItem(ProjectChanges.Candidate item, boolean empty) {
                super.updateItem(item, empty);
                setText(null);
                setTooltip(null);
                setAccessibleText(null);
                if (empty || item == null) { setGraphic(null); return; }
                String path = item.relative().toString();
                var name = title(path);
                name.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
                name.setPrefWidth(0);
                var side = muted(item.change().version().label);
                side.getStyleClass().add("review-phase");
                side.setMinWidth(Region.USE_PREF_SIZE);
                var kind = muted(item.label());
                kind.setMinWidth(Region.USE_PREF_SIZE);
                String description = side.getText() + " · " + item.label() + " · " + path;
                setAccessibleText(description);
                setTooltip(new Tooltip(description));
                setGraphic(row(side, WorkbenchTheme.glyph("file"), grow(name), kind));
            }
        });
        list.setMinHeight(60);
        setVgrow(list, Priority.ALWAYS);
        add = action("take", "加入本轮", () -> {
            var current = list.getSelectionModel().getSelectedItem();
            if (current != null) choose.accept(current);
        });
        add.disableProperty().bind(list.getSelectionModel().selectedItemProperty().isNull());
        var help = muted("已暂存对比上次提交和暂存区，工作区对比暂存区和本机文件。同一文件可以分开选择。");
        help.setWrapText(true);
        getChildren().addAll(row(title("选择一份 Git 差异"), count, spacer(), action("refresh", "刷新清单", refresh)),
                help, filter, list);
    }
}
