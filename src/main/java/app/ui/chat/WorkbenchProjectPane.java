package app.ui.chat;

import app.ui.UiFonts;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

/** The selected project's change overview, not a filesystem browser. */
final class WorkbenchProjectPane extends VBox {
    private final ExecutorService reader = Executors.newFixedThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "workbench-changes-reader"); thread.setDaemon(true); return thread;
    });
    private final ProjectChanges changes = new ProjectChanges();
    private final Label location = new Label("未选择项目"), totals = new Label("项目改动"), status = new Label("打开项目后查看改动摘要。");
    private final Label previewTitle = new Label("差异预览");
    private final ListView<ProjectChanges.Change> files = new ListView<>();
    private final TextArea preview = new TextArea();
    private final SplitPane browser = new SplitPane();
    private final Button refresh = new Button("刷新", WorkbenchTheme.refreshIcon());
    private final ReadOnlyObjectWrapper<Path> root = new ReadOnlyObjectWrapper<>();
    private final Consumer<Consumer<Path>> chooseProject;
    private Path explicitSelection;
    private ProjectChanges.Snapshot snapshot;
    private Future<?> summaryTask, previewTask;
    private long projectRevision, previewRevision;
    private boolean closed, updating;

    WorkbenchProjectPane(Consumer<Consumer<Path>> chooseProject, Consumer<Path> review) {
        super(10); this.chooseProject = chooseProject; getStyleClass().add("workbench-project");
        Label caption = WorkbenchTheme.heading("改动摘要"); caption.setMaxWidth(Double.MAX_VALUE); HBox.setHgrow(caption, Priority.ALWAYS);
        refresh.setId("workbench-refresh-summary"); refresh.getStyleClass().add("workbench-action"); refresh.setDisable(true);
        refresh.setOnAction(event -> refresh());
        Button analyze = new Button("项目分析");
        analyze.setId("workbench-project-review");
        analyze.getStyleClass().add("workbench-action");
        analyze.setMinWidth(Region.USE_PREF_SIZE);
        analyze.setTooltip(new Tooltip("选择本轮文件、Git 差异和行范围，核对后再发送"));
        analyze.disableProperty().bind(root.isNull());
        analyze.setOnAction(event -> review.accept(explicitSelection));
        caption.setId("workbench-summary-heading");
        caption.textProperty().bind(Bindings.when(widthProperty().lessThan(215)).then("改动").otherwise("改动摘要"));
        caption.setMinWidth(Region.USE_PREF_SIZE);
        refresh.setMinWidth(Region.USE_PREF_SIZE);
        refresh.setAccessibleText("刷新项目摘要");
        refresh.setTooltip(new Tooltip("刷新项目摘要"));
        refresh.contentDisplayProperty().bind(Bindings.when(widthProperty().lessThan(250))
                .then(javafx.scene.control.ContentDisplay.GRAPHIC_ONLY).otherwise(javafx.scene.control.ContentDisplay.LEFT));
        HBox heading = new HBox(6, caption, analyze, refresh); heading.setAlignment(Pos.CENTER_LEFT);
        location.setId("workbench-summary-project"); location.getStyleClass().add("workbench-path"); location.setMinWidth(0); location.setMaxWidth(Double.MAX_VALUE); HBox.setHgrow(location, Priority.ALWAYS);
        Button choose = new Button("选择项目", WorkbenchTheme.icon(WorkbenchTheme.ADD_PROJECT));
        choose.setId("workbench-open-project"); choose.getStyleClass().add("workbench-project-entry"); choose.setOnAction(event -> chooseDirectory());
        HBox project = new HBox(6, location, choose);
        project.setAlignment(Pos.CENTER_LEFT);
        project.getStyleClass().add("workbench-project-card");
        choose.setMinWidth(Region.USE_PREF_SIZE);
        totals.setId("workbench-summary-totals"); totals.getStyleClass().add("workbench-path"); totals.setWrapText(true);
        status.setId("workbench-summary-status"); status.getStyleClass().add("workbench-path"); status.setWrapText(true);
        files.setId("workbench-changes-list"); files.setAccessibleText("项目改动文件"); files.getStyleClass().add("workbench-change-list");
        files.setCellFactory(list -> new ListCell<>() {
            { setMinWidth(0); prefWidthProperty().bind(list.widthProperty().subtract(20)); }
            @Override protected void updateItem(ProjectChanges.Change change, boolean empty) {
                super.updateItem(change, empty); setText(null);
                if (empty || change == null) { setGraphic(null); setTooltip(null); return; }
                Label path = new Label(displayName(change.path())); path.setMinWidth(0); path.setMaxWidth(Double.MAX_VALUE); path.getStyleClass().add("workbench-change-name");
                path.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
                Label state = new Label(change.state()); state.getStyleClass().add("workbench-change-state");
                VBox name = new VBox(3, path, state); name.setMinWidth(0); HBox.setHgrow(name, Priority.ALWAYS);
                HBox row = new HBox(7, WorkbenchTheme.glyph("file"), name); row.setAlignment(Pos.CENTER_LEFT);
                if (change.knownLines()) {
                    Label plus = new Label("+" + change.count().added()), minus = new Label("−" + change.count().removed());
                    plus.setMinWidth(Region.USE_PREF_SIZE);
                    minus.setMinWidth(Region.USE_PREF_SIZE);
                    plus.getStyleClass().add("workbench-added"); minus.getStyleClass().add("workbench-removed"); row.getChildren().addAll(plus, minus);
                } else { Label unknown = new Label(change.untracked() ? "新增" : "二进制"); unknown.getStyleClass().add("workbench-change-state"); row.getChildren().add(unknown); }
                setGraphic(row); setTooltip(new Tooltip(change.previousPath() == null ? change.path() : change.previousPath() + " → " + change.path()));
            }
        });
        files.getSelectionModel().selectedItemProperty().addListener((property, old, selected) -> { if (!updating) display(selected); });
        previewTitle.setId("workbench-change-title"); previewTitle.getStyleClass().add("workbench-preview-title"); previewTitle.setMinWidth(0); previewTitle.setMaxWidth(Double.MAX_VALUE);
        preview.setId("workbench-change-preview"); preview.setAccessibleText("只读 Git 差异预览"); preview.setEditable(false); preview.setWrapText(false);
        preview.setPromptText("选择改动文件查看差异"); preview.getStyleClass().add("workbench-preview"); preview.setStyle(UiFonts.fxStyle(""));
        VBox.setVgrow(preview, Priority.ALWAYS);
        Label readOnly = new Label("只读", WorkbenchTheme.accent("read-only"));
        readOnly.setId("workbench-read-only");
        readOnly.getStyleClass().add("workbench-path");
        readOnly.setMinWidth(Region.USE_PREF_SIZE);
        HBox.setHgrow(previewTitle, Priority.ALWAYS);
        HBox previewHeading = new HBox(6, previewTitle, readOnly);
        previewHeading.setAlignment(Pos.CENTER_LEFT);
        VBox detail = new VBox(8, previewHeading, preview);
        detail.getStyleClass().add("workbench-preview-pane");
        browser.getItems().addAll(files, detail); browser.setOrientation(Orientation.VERTICAL); browser.setDividerPositions(.38); browser.getStyleClass().add("workbench-browser"); VBox.setVgrow(browser, Priority.ALWAYS);
        getChildren().addAll(heading, project, totals, status, browser);
    }
    void useCompactLayout() {
        setMinWidth(0);
        setSpacing(5);
        totals.setMinHeight(Region.USE_PREF_SIZE);
        status.setMinHeight(Region.USE_PREF_SIZE);
        previewTitle.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
        files.setMinHeight(54);
        preview.setMinHeight(52);
        // Reserve the list and preview only when there are changes to inspect.
        browser.visibleProperty().bind(Bindings.isNotEmpty(files.getItems()));
        maxHeightProperty().bind(Bindings.when(browser.visibleProperty()).then(Double.MAX_VALUE).otherwise(Region.USE_PREF_SIZE));
        browser.managedProperty().bind(browser.visibleProperty());
        totals.visibleProperty().bind(browser.visibleProperty());
        totals.managedProperty().bind(totals.visibleProperty());
        status.visibleProperty().bind(browser.visibleProperty().not().or(refresh.disabledProperty()));
        status.managedProperty().bind(status.visibleProperty());
    }

    ReadOnlyObjectProperty<Path> directory() { return root.getReadOnlyProperty(); }
    ProjectChanges.Snapshot summary() { return refresh.isDisable() ? null : snapshot; }
    void chooseDirectory() { chooseProject.accept(this::openProject); }
    void openProject(Path directory) {
        if (closed || directory == null) return;
        // A Git summary may resolve to its parent repository. Keep the user's narrower choice for analysis.
        explicitSelection = directory.toAbsolutePath().normalize();
        root.set(explicitSelection); location.setText(fileName(root.get())); location.setTooltip(new Tooltip(root.get().toString()));
        files.getItems().clear(); snapshot = null; clearPreview(); refresh();
    }
    void refreshIfSelected(Path directory) {
        if (directory.equals(explicitSelection)) refresh();
    }

    void refresh() {
        Path selected = root.get(); if (closed || selected == null) return;
        long revision = ++projectRevision; ++previewRevision;
        if (summaryTask != null) summaryTask.cancel(true); if (previewTask != null) previewTask.cancel(true);
        String retained = files.getSelectionModel().getSelectedItem() == null ? null : files.getSelectionModel().getSelectedItem().path();
        refresh.setDisable(true); status.setText("正在读取项目改动…");
        summaryTask = reader.submit(() -> {
            try {
                ProjectChanges.Snapshot result = changes.read(selected);
                Platform.runLater(() -> {
                    if (closed || revision != projectRevision) return;
                    snapshot = result; root.set(result.directory()); location.setText(fileName(result.directory())); location.setTooltip(new Tooltip(result.directory().toString()));
                    refresh.setDisable(false);
                    totals.setText(result.changes().size() + " 个文件 · +" + result.added() + " −" + result.removed()
                            + (result.unknown() == 0 ? "" : " · " + result.unknown() + " 项未统计"));
                    status.setText(result.message()); updating = true; files.getItems().setAll(result.changes());
                    ProjectChanges.Change selection = result.changes().stream().filter(c -> c.path().equals(retained)).findFirst().orElse(result.changes().isEmpty() ? null : result.changes().getFirst());
                    if (selection != null) files.getSelectionModel().select(selection);
                    updating = false; display(selection);
                });
            } catch (Exception failure) {
                Platform.runLater(() -> {
                    if (closed || revision != projectRevision) return;
                    snapshot = null; files.getItems().clear(); clearPreview(); totals.setText("暂未取得改动摘要"); status.setText(explain(failure)); refresh.setDisable(false);
                });
            }
        });
    }
    private void display(ProjectChanges.Change change) {
        long revision = ++previewRevision; if (previewTask != null) previewTask.cancel(true);
        clearPreview(); ProjectChanges.Snapshot current = snapshot;
        if (closed || change == null || current == null) return;
        previewTitle.setText(displayName(change.path())); preview.setPromptText("正在读取差异…");
        previewTask = reader.submit(() -> {
            try {
                String text = changes.preview(current, change);
                Platform.runLater(() -> { if (!closed && revision == previewRevision && snapshot == current) { preview.setText(text); preview.positionCaret(0); } });
            } catch (Exception failure) {
                Platform.runLater(() -> { if (!closed && revision == previewRevision && snapshot == current) preview.setText(explain(failure)); });
            }
        });
    }
    private void clearPreview() { preview.clear(); previewTitle.setText("差异预览"); preview.setPromptText("选择改动文件查看差异"); }
    private static String explain(Exception failure) { return failure.getMessage() == null ? "暂时无法读取项目改动，请刷新重试。" : failure.getMessage(); }
    private static String displayName(String name) { return name.replace("\n", "↵").replace("\r", "↵").replace("\t", "⇥"); }
    static String fileName(Path path) { return path.getFileName() == null ? path.toString() : path.getFileName().toString(); }
    void close() { closed = true; ++projectRevision; ++previewRevision; reader.shutdownNow(); changes.close(); }
}
