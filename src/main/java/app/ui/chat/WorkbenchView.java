package app.ui.chat;

import app.service.ChatService;
import app.character.CharacterActivityListener;
import app.service.ChatSpeechController;
import app.ui.UiFonts;
import javafx.beans.binding.Bindings;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.geometry.Pos;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.ContentDisplay;
import javafx.scene.layout.StackPane;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SplitPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.nio.file.Path;
import java.awt.image.BufferedImage;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

final class WorkbenchView extends BorderPane {
    private final app.memory.Conversations conversations;
    private MemoryWindow memoryWindow;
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
    private long sessionRevision;
    private boolean closed;
    private final Supplier<ChatService> services;
    private final ChatSpeechController speech;
    private final CharacterActivityListener activity;
    private final WorkbenchProjectPane project;
    private final ListView<Session> sessions = new ListView<>();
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
        this(services,chooseProject,speech,activity,null);
    }

    WorkbenchView(Supplier<ChatService> services, Consumer<Consumer<Path>> chooseProject,
                  ChatSpeechController speech, CharacterActivityListener activity,app.memory.Conversations conversations) {
        this.conversations=conversations;
        settingsMenu = new WorkbenchSettingsMenu(() -> openSettings.run(), this::openMemory, () -> openResetWatch.run());
        this.services = services;
        this.speech = speech;
        this.activity = Objects.requireNonNull(activity);
        project = new WorkbenchProjectPane(chooseProject, this::analyzeProject);
        getStyleClass().add("workbench");
        setStyle(UiFonts.fxStyle(""));
        getStylesheets().add(Objects.requireNonNull(getClass().getResource("/ui/workbench.css")).toExternalForm());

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

        sessions.setId("workbench-sessions");
        sessions.setMinHeight(42);
        sessions.setOnMouseClicked(event -> {
            if (event.isStillSincePress() && event.getButton() == javafx.scene.input.MouseButton.PRIMARY)
                returnToChat();
        });
        sessions.setOnKeyPressed(event -> {
            if (event.getCode() == javafx.scene.input.KeyCode.ENTER) returnToChat();
            if (event.getCode() == javafx.scene.input.KeyCode.DELETE
                    || event.getCode() == javafx.scene.input.KeyCode.BACK_SPACE) {
                askToRemove(sessions.getSelectionModel().getSelectedItem());
                event.consume();
            }
        });
        sessions.setAccessibleText(WorkbenchWindow.DISPLAY_NAME + " 会话");
        sessions.getStyleClass().add("workbench-session-list");
        sessions.setCellFactory(list -> new ListCell<>() {
            private final Label name = new Label();
            private final Button remove = new Button("", WorkbenchTheme.glyph("trash"));
            private final HBox row = new HBox(8, WorkbenchTheme.glyph("chat"), name, remove);
            {
                setMinWidth(0);
                prefWidthProperty().bind(list.widthProperty().subtract(12));
                setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
                name.textProperty().bind(textProperty());
                name.textFillProperty().bind(textFillProperty());
                name.setTextOverrun(OverrunStyle.ELLIPSIS);
                name.setMinWidth(0);
                name.setMaxWidth(Double.MAX_VALUE);
                HBox.setHgrow(name, Priority.ALWAYS);
                row.setAlignment(Pos.CENTER_LEFT);
                row.prefWidthProperty().bind(widthProperty().subtract(22));
                remove.getStyleClass().add("session-remove");
                remove.setFocusTraversable(false);
                remove.setTooltip(new Tooltip());
                remove.setOnAction(event -> askToRemove(getItem()));
                remove.visibleProperty().bind(selectedProperty().or(hoverProperty()));
            }

            @Override
            protected void updateItem(Session item, boolean empty) {
                textProperty().unbind();
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    setGraphic(null);
                } else {
                    textProperty().bind(item.title);
                    remove.setAccessibleText(item.action());
                    remove.getTooltip().setText(item.action());
                    setGraphic(row);
                }
            }
        });
        sessions.getSelectionModel().selectedItemProperty().addListener((property, oldValue, selected) -> {
            if (projectReview != null && oldValue != selected) leaveProjectReview();
            if (oldValue != null) oldValue.chat.setSpeechActive(false);
            conversationTitle.textProperty().unbind();
            if (selected == null) {
                conversationTitle.setText("");
                conversation.setCenter(null);
            } else {
                if(conversations!=null&&selected.service.persistent())conversations.active(selected.service.conversationId());
                conversationTitle.textProperty().bind(selected.title);
                conversation.setCenter(selected.chat);
                if (petDock != null) selected.chat.useDockedCompanion();
                selected.chat.setSpeechActive(isVisible() && handoff == null && destination == null && projectReview == null);
                selected.chat.scrollToLatestMessage();
            }
        });
        visibleProperty().addListener((property, oldValue, visible) -> {
            Session selected = sessions.getSelectionModel().getSelectedItem();
            if (!visible) leaveProjectReview();
            if (selected != null) selected.chat.setSpeechActive(visible && handoff == null && destination == null && projectReview == null);
            if (destination != null && !closed) {
                if (visible) destination.enter();
                else destination.leave();
            }
            if (!visible) settingsMenu.hide();
            if (!visible && removal != null) removal.dismissIfIdle();
            if(!visible&&memoryWindow!=null)memoryWindow.close();
            if (visible && conversations != null && handoff == null) refreshSessions();
        });

        Button settings = new Button("设置／管理", WorkbenchTheme.settingsIcon());
        settings.setId("workbench-settings"); settings.getStyleClass().add("workbench-settings");
        settings.setMaxWidth(Double.MAX_VALUE); settings.setAlignment(Pos.CENTER_LEFT);
        settings.setTooltip(new Tooltip(conversations == null ? "API 管理与余额同步" : "账户、会话、GitHub 与重置"));
        settings.setOnAction(event -> {
            if(conversations==null){openSettings.run();return;}
            settingsMenu.toggle(settings);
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
        components = new WorkbenchComponents(this::openComponent, this::returnToChat);
        navigation.getChildren().addAll(components, WorkbenchTheme.heading("项目"), folder,
                WorkbenchTheme.heading("会话"), sessions, settingsRow);
        navigation.setId("workbench-navigation");
        // Keep the editor usable beside the right column at the minimum window width.
        navigation.prefWidthProperty().bind(Bindings.min(246, Bindings.max(200, widthProperty().subtract(700))));
        navigation.setMinWidth(0);
        navigation.getStyleClass().add("workbench-navigation");
        VBox.setVgrow(sessions, Priority.ALWAYS);
        setLeft(navigation);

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
        showSummary.selectedProperty().addListener((property, oldValue, visible) -> { setSummaryVisible(visible); });
        Button quickAdd = new Button("新会话", WorkbenchTheme.icon(WorkbenchTheme.NEW_SESSION));
        quickAdd.setId("workbench-quick-add");
        quickAdd.setAccessibleText("新会话");
        quickAdd.setTooltip(new Tooltip("新会话"));
        quickAdd.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
        quickAdd.setOnAction(event -> newSession());
        quickAdd.visibleProperty().bind(showNavigation.selectedProperty().not());
        quickAdd.managedProperty().bind(quickAdd.visibleProperty());
        HBox toolbar = new HBox(11, showNavigation, conversationTitle, quickAdd, showSummary);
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
        if(conversations==null)newSession();else refreshSessions();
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
        settingsMenu.hide();
        if (memoryWindow != null) memoryWindow.close();
        if (destination != null) destination.leave();
        else sessions.getStyleClass().add("component-open");
        Session selected = sessions.getSelectionModel().getSelectedItem();
        if (selected != null) selected.chat.setSpeechActive(false);
        destination = next;
        setCenter(destination);
        destination.enter();
        return true;
    }

    private void returnToChat() {
        leaveProjectReview();
        if (destination == null) return;
        destination.leave();
        destination = null;
        components.clearSelection();
        sessions.getStyleClass().remove("component-open");
        setCenter(content);
        Session selected = sessions.getSelectionModel().getSelectedItem();
        if (selected != null) selected.chat.setSpeechActive(isVisible());
    }

    private void newSession() {
        returnToChat();
        if(closed)return;
        if(conversations==null){addSession(new Session(services.get(),speech,activity));return;}
        String scope=project.directory().get()==null?"":project.directory().get().toString();
        conversations.create(scope).whenComplete((service,error)->javafx.application.Platform.runLater(()->{
            if(closed)return;
            if(error!=null){conversationTitle.textProperty().unbind();conversationTitle.setText("创建失败："+MemoryWindow.explain(error));return;}
            addSession(new Session(service,speech,activity));
        }));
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
        String id = target.service.conversationId();
        if (!target.service.persistent()) {
            target.service.close();
            finishRemoval(target);
            return;
        }
        var operation = target.daily() ? conversations.clearTranscript(id) : conversations.delete(id);
        operation.whenComplete((unused, failure) -> javafx.application.Platform.runLater(() -> {
            if (closed) return;
            if (failure != null) { removal.failed(failure); return; }
            finishRemoval(target);
            if (memoryWindow != null && memoryWindow.isShowing()) memoryWindow.historyChanged();
        }));
    }

    private void finishRemoval(Session target) {
        ++sessionRevision;
        if (!target.daily()) {
            target.chat.dispose();
            if (sessions.getSelectionModel().getSelectedItem() == target) {
                sessions.getItems().stream().filter(Session::daily).findFirst()
                        .ifPresent(sessions.getSelectionModel()::select);
            }
            sessions.getItems().remove(target);
        }
        dismissRemoval();
        if (conversations != null) refreshSessions();
        else if (sessions.getItems().isEmpty()) newSession();
    }

    private void addSession(Session session){sessions.getItems().addFirst(session);sessions.getSelectionModel().select(session);}
    void openMemory(){
        returnToChat();
        if(conversations==null||closed||removal!=null)return;
        if(memoryWindow!=null)memoryWindow.close();
        Session selected=sessions.getSelectionModel().getSelectedItem();String scope=selected==null?"":selected.service.project();
        memoryWindow = new MemoryWindow(conversations,scope,this::refreshSessions,
                () -> addSession(new Session(conversations.temporary(),speech,activity,"临时聊天")),
                selected != null && selected.service.persistent() ? () -> openHandoffs(selected) : null);
        memoryWindow.show();
    }
    private void openHandoffs(Session origin) {
        if (origin != sessions.getSelectionModel().getSelectedItem()) { openMemory(); return; }
        var navigation = getLeft();
        if (closed || removal != null || handoff != null || origin == null || !origin.service.persistent()) return;
        ++sessionRevision;
        settingsMenu.hide();
        if (memoryWindow != null) memoryWindow.close();
        origin.chat.setSpeechActive(false);
        handoff = new HandoffPane(conversations, origin.service.conversationId(), row -> {
            if (closed) return;
            handoff.dispose();
            handoff = null;
            setLeft(navigation);
            setCenter(content);
            if (row != null) {
                // The desktop can archive a conversation while the workbench is open.
                var target = sessions.getItems().stream()
                        .filter(item -> item.service.conversationId().equals(row.id())).findFirst();
                if (target.isPresent()) sessions.getSelectionModel().select(target.get());
                else addSession(new Session(conversations.service(row), speech, activity, row.title()));
                sessions.scrollTo(sessions.getSelectionModel().getSelectedIndex());
            }
            Session selected = sessions.getSelectionModel().getSelectedItem();
            if (selected != null) selected.chat.setSpeechActive(isVisible() && destination == null);
        });
        setLeft(null);
        setCenter(handoff);
    }

    private void refreshSessions(){
        if(closed)return;
        long ticket=++sessionRevision;
        conversations.sessions().thenCombine(conversations.active(),(rows,active)->new Object[]{rows,active}).whenComplete((data,error)->javafx.application.Platform.runLater(()->{
            if(closed||ticket!=sessionRevision)return;
            if(error!=null){conversationTitle.textProperty().unbind();conversationTitle.setText(MemoryWindow.explain(error));return;}
            var old=new java.util.HashMap<String,Session>();for(Session item:sessions.getItems())if(item.service.persistent())old.put(item.service.conversationId(),item);
            Session before=sessions.getSelectionModel().getSelectedItem();String retained=before==null?(String)data[1]:before.service.conversationId();
            var items=new java.util.ArrayList<Session>();
            for(var row:(java.util.List<app.memory.ConversationStore.Session>)data[0]){
                Session item=old.remove(row.id());
                if(item==null)item=new Session(conversations.service(row),speech,activity,row.title());
                else { item.title.set(row.title()); item.named=!row.title().equals("新会话"); }
                items.add(item);
            }
            for(Session item:sessions.getItems())if(!item.service.persistent())items.add(item);
            old.values().forEach(item->item.chat.dispose());
            if (!sessions.getItems().equals(items)) sessions.getItems().setAll(items);
            items.stream().filter(item->item.service.conversationId().equals(retained)).findFirst()
                    .or(() -> items.stream().filter(Session::daily).findFirst())
                    .or(()->items.stream().findFirst()).ifPresent(item->sessions.getSelectionModel().select(item));
        }));
    }

    void setSourceChooser(java.util.function.BiConsumer<Path, Consumer<java.util.List<Path>>> chooser) {
        sourceChooser = Objects.requireNonNull(chooser);
    }

    private void analyzeProject(Path directory) {
        if (closed || !isVisible() || handoff != null || destination != null || projectReview != null || directory == null) return;
        settingsMenu.hide();
        if (memoryWindow != null) memoryWindow.close();
        Session selected = sessions.getSelectionModel().getSelectedItem();
        if (selected != null) selected.chat.setSpeechActive(false);
        var analysis = conversations == null ? new app.service.ChatProjectAnalysis(() -> null) : conversations.projectAnalysis();
        projectReview = new ProjectReviewPane(directory, project.summary(), sourceChooser, analysis,
                projectHistory, () -> project.refreshIfSelected(directory), this::leaveProjectReview);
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
        Session selected = sessions.getSelectionModel().getSelectedItem();
        if (!closed && selected != null) selected.chat.setSpeechActive(isVisible());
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
        Session selected = sessions.getSelectionModel().getSelectedItem();
        if (selected != null) selected.chat.useDockedCompanion();
    }

    void showPetBubble(String text, javafx.util.Duration duration) {
        if (petDock != null) petDock.showBubble(text, duration);
    }

    void setAccountBusy(boolean busy) { if (petDock != null) petDock.setBusy(busy); }

    void hidePetBubble() { if (petDock != null) petDock.hideBubble(); }

    void close() {
        closed=true;
        leaveProjectReview();
        projectHistory.close();
        if (handoff != null) handoff.dispose();
        components.dispose();
        settingsMenu.hide();
        if (petDock != null) petDock.close();
        project.close();++sessionRevision;
        if(memoryWindow!=null)memoryWindow.close();
        for (Session session : sessions.getItems()) {
            session.chat.dispose();
            if(!session.service.persistent())session.service.close();
        }
        sessions.getItems().clear();
    }

    private static final class Session {
        private final ChatService service;
        private final ChatView chat;
        private final StringProperty title = new SimpleStringProperty("新会话");
        private boolean named;

        private boolean daily() { return "daily".equals(service.conversationId()); }
        private String action() {
            return !service.persistent() ? "关闭临时聊天" : daily() ? "清空记录" : "删除会话";
        }

        private Session(ChatService service, ChatSpeechController speech, CharacterActivityListener activity) {
            this(service,speech,activity,"新会话");
        }
        private Session(ChatService service,ChatSpeechController speech,CharacterActivityListener activity,String name){
            this.service=service;title.set(name);named=!name.equals("新会话");
            chat = new ChatView(service, this::nameFromMessage, speech, activity);
        }

        private void nameFromMessage(String message) {
            if (named) return;
            String firstLine = message.strip().lines().findFirst().orElse("").strip();
            if (firstLine.codePointCount(0, firstLine.length()) > 30) {
                firstLine = firstLine.substring(0, firstLine.offsetByCodePoints(0, 30)) + "…";
            }
            title.set(firstLine);
            named = true;
        }
    }
}
