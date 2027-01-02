package app.ui.chat;

import app.character.CharacterActivityListener;
import app.memory.ConversationStore;
import app.memory.Conversations;
import app.service.ChatService;
import app.service.ChatSpeechController;
import app.ui.UiFonts;
import app.ui.chat.WorkbenchSessions.Session;
import javafx.beans.binding.Bindings;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SplitPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

final class WorkbenchView extends BorderPane {
    private final Conversations conversations;
    private MemoryWindow memoryWindow;
    private WorkResumePane overview;
    private DiagnosticsWindow diagnostics;
    private SessionRemoval removal;
    private HandoffPane handoff;
    private final ProjectReviewHistory projectHistory = new ProjectReviewHistory();
    private ProjectReviewPane projectReview;
    private javafx.scene.Node reviewNavigation;
    private java.util.function.BiConsumer<Path, Consumer<java.util.List<Path>>> sourceChooser =
            (directory, accept) -> accept.accept(java.util.List.of());
    private final WorkbenchComponents components;
    private ComponentPane destination;
    private final WorkbenchSettingsMenu settingsMenu;
    private boolean closed;
    private final WorkbenchProjectPane project;
    private final WorkbenchSessions sessions;
    private final BorderPane conversation = new BorderPane();
    private final Label conversationTitle = new Label();
    private final BorderPane content = new BorderPane();
    private final SplitPane panels = new SplitPane();
    private final StackPane abovePet = new StackPane();
    private final ScrollPane dockedSummary = new ScrollPane();
    private final ToggleButton showSummary = new ToggleButton("摘要", WorkbenchTheme.glyph("changes"));
    private double summaryWidth = 306;
    private WorkbenchPetDock petDock;
    private Runnable openSettings = () -> {};
    private Runnable openResetWatch = () -> {};

    WorkbenchView(Supplier<ChatService> services, Consumer<Consumer<Path>> chooseProject,
                  ChatSpeechController speech) {
        this(services, chooseProject, speech, CharacterActivityListener.NONE);
    }

    WorkbenchView(Supplier<ChatService> services, Consumer<Consumer<Path>> chooseProject,
                  ChatSpeechController speech, CharacterActivityListener activity) {
        this(services, chooseProject, speech, activity, null);
    }

    WorkbenchView(Supplier<ChatService> services, Consumer<Consumer<Path>> chooseProject,
                  ChatSpeechController speech, CharacterActivityListener activity, Conversations conversations) {
        this.conversations = conversations;
        settingsMenu = new WorkbenchSettingsMenu(() -> openSettings.run(), this::openMemory,
                () -> openResetWatch.run(), this::openDiagnostics);
        sessions = new WorkbenchSessions(conversations, services, speech, activity, this::sessionFailure);
        components = new WorkbenchComponents(this::openComponent, this::returnToChat);
        project = new WorkbenchProjectPane(chooseProject, this::analyzeProject);
        getStyleClass().add("workbench");
        setStyle(UiFonts.fxStyle(""));
        getStylesheets().add(Objects.requireNonNull(getClass().getResource("/ui/workbench.css")).toExternalForm());
        configureSessions();
        VBox navigation = navigation();
        setLeft(navigation);
        configureContent(navigation);
        if (conversations == null) newSession();
        else sessions.reload();
    }

    private void configureSessions() {
        sessions.setCellFactory(list -> new WorkbenchSessionCell(list, this::askToRemove));
        sessions.setOnMouseClicked(event -> {
            if (event.isStillSincePress() && event.getButton() == javafx.scene.input.MouseButton.PRIMARY)
                returnToChat();
        });
        sessions.setOnKeyPressed(event -> {
            if (event.getCode() == javafx.scene.input.KeyCode.ENTER) returnToChat();
            if (event.getCode() == javafx.scene.input.KeyCode.DELETE
                    || event.getCode() == javafx.scene.input.KeyCode.BACK_SPACE) {
                askToRemove(sessions.current());
                event.consume();
            }
        });
        sessions.currentProperty().addListener((property, previous, selected) -> {
            leaveProjectReview();
            leaveOverview();
            if (previous != null) previous.chat.setSpeechActive(false);
            conversationTitle.textProperty().unbind();
            if (selected == null) {
                conversationTitle.setText("");
                conversation.setCenter(null);
                return;
            }
            conversationTitle.textProperty().bind(selected.title);
            conversation.setCenter(selected.chat);
            if (petDock != null) selected.chat.useDockedCompanion();
            updateSpeech();
            selected.chat.scrollToLatestMessage();
        });
        visibleProperty().addListener((property, oldValue, visible) -> {
            if (!visible) leaveProjectReview();
            if (!visible) leaveOverview();
            updateSpeech();
            if (destination != null && !closed) {
                if (visible) destination.enter();
                else destination.leave();
            }
            if (!visible) settingsMenu.hide();
            if (!visible && removal != null) removal.dismissIfIdle();
            if (!visible && memoryWindow != null) memoryWindow.close();
            if (!visible && diagnostics != null) diagnostics.close();
            if (visible && handoff == null) sessions.reload();
        });
    }

    private void updateSpeech() {
        Session selected = sessions.current();
        if (selected != null) selected.chat.setSpeechActive(!closed && isVisible()
                && handoff == null && destination == null && projectReview == null && overview == null);
    }

    private void sessionFailure(String message) {
        conversationTitle.textProperty().unbind();
        conversationTitle.setText(message);
    }

    private VBox navigation() {
        HBox identity = new HBox(8, WorkbenchTheme.logo(), WorkbenchTheme.wordmark());
        identity.setAlignment(Pos.CENTER_LEFT);
        identity.getStyleClass().add("workbench-identity");

        Button add = new Button("新会话", WorkbenchTheme.icon(WorkbenchTheme.NEW_SESSION));
        add.setId("workbench-new-session");
        add.getStyleClass().add("workbench-action");
        add.setMaxWidth(Double.MAX_VALUE);
        add.setOnAction(event -> newSession());
        ChatStyles.chamfer(add, 11);

        var directoryIcon = WorkbenchTheme.icon(WorkbenchTheme.DIRECTORY);
        directoryIcon.imageProperty().bind(Bindings.when(project.directory().isNull())
                .then(WorkbenchTheme.DIRECTORY).otherwise(WorkbenchTheme.OPEN_DIRECTORY));
        Button folder = new Button("", directoryIcon);
        folder.setId("workbench-project-entry");
        folder.getStyleClass().add("workbench-project-entry");
        folder.setMinWidth(0);
        folder.setMaxWidth(Double.MAX_VALUE);
        folder.textProperty().bind(project.directory().map(WorkbenchProjectPane::fileName).orElse("打开项目"));
        folder.setOnAction(event -> {
            returnToChat();
            showSummary.setSelected(true);
            if (project.directory().get() == null) project.chooseDirectory();
        });

        Button settings = new Button("设置／管理", WorkbenchTheme.settingsIcon());
        settings.setId("workbench-settings");
        settings.getStyleClass().add("workbench-settings");
        settings.setMaxWidth(Double.MAX_VALUE);
        settings.setAlignment(Pos.CENTER_LEFT);
        settings.setTooltip(new Tooltip(conversations == null ? "API 管理与余额同步" : "账户、会话、GitHub 与重置、版本与语音诊断"));
        settings.setOnAction(event -> {
            if (conversations == null) openSettings.run();
            else settingsMenu.toggle(settings);
        });
        VBox navigation = new VBox(identity, add);
        navigation.spacingProperty().bind(Bindings.when(heightProperty().lessThan(625)).then(3).otherwise(6));
        StackPane settingsRow = new StackPane(settings);
        if (conversations != null) {
            navigation.getChildren().addAll(
                    shortcut("workbench-memory", "会话与记忆", "memory", this::openMemory),
                    shortcut("workbench-reset-watch", "GitHub 与重置", "reset-watch", () -> openResetWatch.run()));
            var more = WorkbenchTheme.more();
            more.setId("workbench-more");
            more.setMouseTransparent(true);
            StackPane.setAlignment(more, Pos.CENTER_RIGHT);
            StackPane.setMargin(more, new Insets(0, 12, 0, 0));
            settingsRow.getChildren().add(more);
        }
        navigation.getChildren().addAll(components, WorkbenchTheme.heading("项目"), folder,
                WorkbenchTheme.heading("会话"), sessions, settingsRow);
        navigation.setId("workbench-navigation");
        // Keep the editor usable beside the right column at the minimum window width.
        navigation.prefWidthProperty().bind(Bindings.min(246, Bindings.max(200, widthProperty().subtract(700))));
        navigation.setMinWidth(0);
        navigation.getStyleClass().add("workbench-navigation");
        VBox.setVgrow(sessions, Priority.ALWAYS);
        return navigation;
    }

    private void configureContent(VBox navigation) {
        conversation.getStyleClass().add("workbench-conversation");
        conversation.setMinWidth(305);
        conversationTitle.getStyleClass().addAll("workbench-conversation-title", "workbench-title");
        conversationTitle.setMinWidth(0);
        conversationTitle.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(conversationTitle, Priority.ALWAYS);

        ToggleButton showNavigation = new ToggleButton("侧栏");
        showNavigation.setId("workbench-toggle-navigation");
        showNavigation.getStyleClass().add("workbench-panel-toggle");
        showNavigation.setTooltip(new Tooltip("显示或隐藏会话侧栏"));
        showNavigation.setGraphic(WorkbenchTheme.glyph("sidebar"));
        showNavigation.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
        showNavigation.setAccessibleText("显示或隐藏会话侧栏");
        showNavigation.setSelected(true);
        showNavigation.selectedProperty().addListener((property, oldValue, visible) -> {
            settingsMenu.hide();
            setLeft(visible ? navigation : null);
        });

        showSummary.setId("workbench-toggle-summary");
        showSummary.getStyleClass().add("workbench-panel-toggle");
        showSummary.setTooltip(new Tooltip("显示或隐藏项目改动摘要"));
        showSummary.selectedProperty().addListener((property, oldValue, visible) -> setSummaryVisible(visible));
        Button quickAdd = new Button("新会话", WorkbenchTheme.icon(WorkbenchTheme.NEW_SESSION));
        quickAdd.setId("workbench-quick-add");
        quickAdd.setAccessibleText("新会话");
        quickAdd.setTooltip(new Tooltip("新会话"));
        quickAdd.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
        quickAdd.setOnAction(event -> newSession());
        quickAdd.visibleProperty().bind(showNavigation.selectedProperty().not());
        quickAdd.managedProperty().bind(quickAdd.visibleProperty());
        Button resume = new Button("继续上次工作", WorkbenchTheme.glyph("handoff"));
        resume.setId("workbench-resume");
        resume.getStyleClass().add("workbench-panel-toggle");
        resume.setTooltip(new Tooltip("查看本会话所属范围的工作记录和原话"));
        resume.setAccessibleText("继续上次工作");
        resume.visibleProperty().bind(Bindings.createBooleanBinding(() -> conversations != null
                && sessions.current() != null && sessions.current().service.persistent(), sessions.currentProperty()));
        resume.managedProperty().bind(resume.visibleProperty());
        resume.setOnAction(event -> openOverview());
        HBox toolbar = new HBox(11, showNavigation, conversationTitle, resume, quickAdd, showSummary);
        toolbar.setAlignment(Pos.CENTER_LEFT);
        toolbar.getStyleClass().add("workbench-toolbar");
        content.setTop(toolbar);

        project.setId("workbench-summary-pane");
        project.setMinWidth(245);
        SplitPane.setResizableWithParent(project, false);
        panels.getStyleClass().add("workbench-panels");
        panels.getItems().add(conversation);
        content.setCenter(panels);
        setCenter(content);
    }

    private static Button shortcut(String id, String title, String icon, Runnable action) {
        Button button = new Button(title, WorkbenchTheme.accent(icon));
        button.setId(id);
        button.getStyleClass().add("workbench-shortcut-entry");
        button.setMaxWidth(Double.MAX_VALUE);
        button.setAlignment(Pos.CENTER_LEFT);
        button.setOnAction(event -> action.run());
        return button;
    }

    private void setSummaryVisible(boolean visible) {
        if (petDock != null) {
            if (visible) abovePet.getChildren().add(dockedSummary);
            else abovePet.getChildren().remove(dockedSummary);
        } else if (visible) {
            panels.getItems().add(project);
            double available = panels.getWidth();
            panels.setDividerPositions(available > 0 ? 1 - summaryWidth / available : 0.65);
        } else {
            if (project.getWidth() > 0) summaryWidth = project.getWidth();
            panels.getItems().remove(project);
        }
        if (visible) project.refresh();
    }

    private boolean openComponent(ComponentPane next) {
        if (closed || handoff != null || projectReview != null) return false;
        leaveOverview();
        settingsMenu.hide();
        if (memoryWindow != null) memoryWindow.close();
        if (destination != null) destination.leave();
        else sessions.getStyleClass().add("component-open");
        destination = next;
        updateSpeech();
        setCenter(destination);
        destination.enter();
        return true;
    }

    private void returnToChat() {
        leaveProjectReview();
        leaveOverview();
        if (destination == null) return;
        destination.leave();
        destination = null;
        components.clearSelection();
        sessions.getStyleClass().remove("component-open");
        setCenter(content);
        updateSpeech();
    }

    private void newSession() {
        returnToChat();
        if (!closed) sessions.create(project.directory().get());
    }

    @Override protected void layoutChildren() {
        super.layoutChildren();
        if (removal != null) removal.resizeRelocate(0, 0, getWidth(), getHeight());
    }

    private void askToRemove(Session target) {
        if (closed || removal != null || target == null || !sessions.getItems().contains(target)) return;
        returnToChat();
        settingsMenu.hide();
        removal = new SessionRemoval(target.title.get(), target.action(), !target.service.persistent(),
                target.daily(), this::dismissRemoval, () -> removeSession(target));
        getLeft().setDisable(true);
        content.setDisable(true);
        getChildren().add(removal);
        requestLayout();
        removal.focusCancel();
    }

    private void dismissRemoval() {
        getChildren().remove(removal);
        removal = null;
        getLeft().setDisable(false);
        content.setDisable(false);
        sessions.requestFocus();
    }

    private void removeSession(Session target) {
        sessions.remove(target, () -> {
            dismissRemoval();
            if (target.service.persistent() && memoryWindow != null && memoryWindow.isShowing()) {
                memoryWindow.historyChanged();
            }
        }, removal::failed);
    }

    void openMemory() {
        openMemory(null);
    }

    private void openDiagnostics() {
        if (closed || !isVisible()) return;
        if (diagnostics == null) diagnostics = new DiagnosticsWindow();
        diagnostics.show();
        diagnostics.toFront();
    }

    private void openMemory(ConversationStore.Memory selection) {
        returnToChat();
        if (conversations == null || closed || removal != null) return;
        if (memoryWindow != null) memoryWindow.close();
        Session selected = sessions.current();
        String scope = selected == null ? "" : selected.service.project();
        memoryWindow = new MemoryWindow(conversations, scope, sessions::reload, sessions::addTemporary,
                selected != null && selected.service.persistent() ? () -> openHandoffs(selected) : null, selection);
        memoryWindow.show();
    }

    private void openOverview() {
        Session owner = sessions.current();
        if (closed || conversations == null || owner == null || !owner.service.persistent()
                || overview != null || removal != null || handoff != null || destination != null || projectReview != null) return;
        settingsMenu.hide();
        if (memoryWindow != null) memoryWindow.close();
        overview = new WorkResumePane(conversations, owner.id(), owner.service.project(), this::leaveOverview,
                row -> {
                    leaveOverview();
                    sessions.resume(row);
                }, this::openMemory);
        setCenter(overview);
        updateSpeech();
    }

    private void leaveOverview() {
        if (overview == null) return;
        overview.close();
        overview = null;
        setCenter(content);
        updateSpeech();
    }

    private void openHandoffs(Session origin) {
        if (origin != sessions.current()) { openMemory(); return; }
        var navigation = getLeft();
        if (closed || removal != null || handoff != null || origin == null || !origin.service.persistent()) return;
        sessions.invalidateReload();
        settingsMenu.hide();
        if (memoryWindow != null) memoryWindow.close();
        handoff = new HandoffPane(conversations, origin.id(), row -> {
            if (closed) return;
            handoff.dispose();
            handoff = null;
            setLeft(navigation);
            setCenter(content);
            if (row != null) sessions.resume(row);
            updateSpeech();
        });
        updateSpeech();
        setLeft(null);
        setCenter(handoff);
    }

    void setSourceChooser(java.util.function.BiConsumer<Path, Consumer<java.util.List<Path>>> chooser) {
        sourceChooser = Objects.requireNonNull(chooser);
    }

    private void analyzeProject(Path directory) {
        if (closed || !isVisible() || handoff != null || destination != null || projectReview != null || directory == null) return;
        settingsMenu.hide();
        if (memoryWindow != null) memoryWindow.close();
        var analysis = conversations == null ? new app.service.ChatProjectAnalysis(() -> null) : conversations.projectAnalysis();
        projectReview = new ProjectReviewPane(directory, project.summary(), sourceChooser, analysis,
                projectHistory, () -> project.refreshIfSelected(directory), this::leaveProjectReview);
        updateSpeech();
        reviewNavigation = getLeft();
        setLeft(null);
        setCenter(projectReview);
        projectReview.start();
    }

    private void leaveProjectReview() {
        if (projectReview == null) return;
        projectReview.close();
        projectReview = null;
        setCenter(content);
        setLeft(reviewNavigation);
        reviewNavigation = null;
        updateSpeech();
    }

    void openProject(Path directory) {
        returnToChat();
        showSummary.setSelected(true);
        project.openProject(directory);
    }

    void setResetWatchAction(Runnable action) { openResetWatch = Objects.requireNonNull(action); }

    void showResetNotice(String text, javafx.util.Duration duration) {
        if (petDock != null) petDock.showResetNotice(text, duration);
    }

    void setSettingsAction(Runnable action) { openSettings = Objects.requireNonNull(action); }

    void showPetFrame(BufferedImage image, Runnable interact) {
        if (petDock == null) attachPetDock(interact);
        petDock.showFrame(image);
    }

    private void attachPetDock(Runnable interact) {
        petDock = new WorkbenchPetDock(interact);
        // A project can already be open when the first desktop frame arrives.
        panels.getItems().remove(project);
        project.useCompactLayout();
        // At minimum height a notice above the model can temporarily shorten the summary.
        dockedSummary.setContent(project);
        dockedSummary.setFitToWidth(true);
        dockedSummary.setFitToHeight(true);
        dockedSummary.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        dockedSummary.getStyleClass().add("workbench-docked-summary");
        abovePet.setAlignment(Pos.TOP_RIGHT);
        abovePet.setMinSize(0, 0);
        abovePet.setPrefHeight(0);
        if (showSummary.isSelected()) abovePet.getChildren().add(dockedSummary);
        VBox.setVgrow(abovePet, Priority.ALWAYS);

        VBox column = new VBox(8, abovePet, petDock);
        column.setAlignment(Pos.BOTTOM_RIGHT);
        column.getStyleClass().add("workbench-companion-column");
        dockedSummary.maxHeightProperty().bind(column.heightProperty().multiply(.54));
        SplitPane.setResizableWithParent(column, false);
        panels.getStyleClass().add("workbench-docked");
        panels.getItems().add(column);
        // Start at the existing dock's minimum width. Only a divider drag widens it.
        panels.setDividerPositions(1);
        Session selected = sessions.current();
        if (selected != null) selected.chat.useDockedCompanion();
    }

    void showPetBubble(String text, javafx.util.Duration duration) {
        if (petDock != null) petDock.showBubble(text, duration);
    }

    void setAccountBusy(boolean busy) { if (petDock != null) petDock.setBusy(busy); }

    void hidePetBubble() { if (petDock != null) petDock.hideBubble(); }

    void close() {
        if (closed) return;
        closed = true;
        leaveOverview();
        leaveProjectReview();
        projectHistory.close();
        if (handoff != null) handoff.dispose();
        components.dispose();
        settingsMenu.hide();
        if (petDock != null) petDock.close();
        if (diagnostics != null) diagnostics.close();
        project.close();
        if (memoryWindow != null) memoryWindow.close();
        sessions.close();
    }
}
