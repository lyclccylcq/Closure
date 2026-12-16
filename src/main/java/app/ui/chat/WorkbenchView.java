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
    private HandoffPane handoff;
    private PlatformPane evolve;
    private PlatformPane logos;
    private PlatformPane destination;
    private Button currentEntry;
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
    private final SplitPane content = new SplitPane();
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
        project = new WorkbenchProjectPane(chooseProject);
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
        });
        sessions.setAccessibleText(WorkbenchWindow.DISPLAY_NAME + " 会话");
        sessions.getStyleClass().add("workbench-session-list");
        sessions.setCellFactory(list -> new ListCell<>() {
            {
                setMinWidth(0);
                prefWidthProperty().bind(list.widthProperty().subtract(12));
                setTextOverrun(OverrunStyle.ELLIPSIS);
                setGraphic(WorkbenchTheme.glyph("chat"));
            }

            @Override
            protected void updateItem(Session item, boolean empty) {
                textProperty().unbind();
                super.updateItem(item, empty);
                getGraphic().setVisible(!empty && item != null);
                if (empty || item == null) {
                    setText(null);
                } else {
                    textProperty().bind(item.title);
                }
            }
        });
        sessions.getSelectionModel().selectedItemProperty().addListener((property, oldValue, selected) -> {
            if (oldValue != null) {
                oldValue.chat.setSpeechActive(false);
                if (petDock != null) oldValue.chat.setCompanion(null);
            }
            conversationTitle.textProperty().unbind();
            if (selected == null) {
                conversationTitle.setText("");
                conversation.setCenter(null);
            } else {
                if(conversations!=null&&selected.service.persistent())conversations.active(selected.service.conversationId());
                conversationTitle.textProperty().bind(selected.title);
                conversation.setCenter(selected.chat);
                if (petDock != null) selected.chat.setCompanion(petDock);
                selected.chat.setSpeechActive(isVisible() && destination == null);
                selected.chat.scrollToLatestMessage();
            }
        });
        visibleProperty().addListener((property, oldValue, visible) -> {
            Session selected = sessions.getSelectionModel().getSelectedItem();
            if (selected != null) selected.chat.setSpeechActive(visible && handoff == null && destination == null);
            if (!visible && destination != null) destination.leave();
            if (!visible) settingsMenu.hide();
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
        VBox navigation = new VBox(6, identity, add);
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
        HBox platforms = new HBox(6, entry("Evolve", "evolve", true), entry("Logos", "logos", false));
        platforms.getStyleClass().add("platform-links");
        navigation.getChildren().addAll(platforms, WorkbenchTheme.heading("项目"), folder,
                WorkbenchTheme.heading("会话"), sessions, settingsRow);
        navigation.setId("workbench-navigation");
        // At 900 px leave room for the changes pane, the companion and a usable draft.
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
        conversation.setTop(toolbar);

        project.setId("workbench-summary-pane");
        project.setMinWidth(245);
        SplitPane.setResizableWithParent(project, false);
        content.getStyleClass().add("workbench-panels");
        content.getItems().add(conversation);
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
        if (visible) {
            content.getItems().add(project);
            project.refresh();
            double available = content.getWidth();
            content.setDividerPositions(available > 0 ? 1 - summaryWidth / available : 0.65);
        } else {
            if (project.getWidth() > 0) summaryWidth = project.getWidth();
            content.getItems().remove(project);
        }
    }

    private Button entry(String title, String icon, boolean training) {
        Button button = new Button(title, WorkbenchTheme.glyph(icon));
        button.setId("workbench-" + icon);
        button.setTooltip(new Tooltip(training ? "训练计划与管理" : "独立登录与学习进度"));
        button.setMinWidth(0);
        button.setPrefWidth(0);
        button.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(button, Priority.ALWAYS);
        button.setOnAction(event -> {
            if (closed || handoff != null || currentEntry == button) return;
            settingsMenu.hide();
            if (memoryWindow != null) memoryWindow.close();
            if (destination != null) destination.leave();
            if (currentEntry != null) currentEntry.getStyleClass().remove("platform-current");
            currentEntry = button;
            currentEntry.getStyleClass().add("platform-current");
            Session selected = sessions.getSelectionModel().getSelectedItem();
            if (selected != null) selected.chat.setSpeechActive(false);
            if (training && evolve == null) evolve = new PlatformPane(true, this::returnToChat);
            if (!training && logos == null) logos = new PlatformPane(false, this::returnToChat);
            destination = training ? evolve : logos;
            setCenter(destination);
            destination.enter();
        });
        return button;
    }

    private void returnToChat() {
        if (destination == null) return;
        destination.leave();
        destination = null;
        currentEntry.getStyleClass().remove("platform-current");
        currentEntry = null;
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

    private void addSession(Session session){sessions.getItems().addFirst(session);sessions.getSelectionModel().select(session);}
    void openMemory(){
        returnToChat();
        if(conversations==null||closed)return;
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
        if (closed || handoff != null || origin == null || !origin.service.persistent()) return;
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
                Session item=old.remove(row.id());if(item==null)item=new Session(conversations.service(row),speech,activity,row.title());else item.title.set(row.title());items.add(item);
            }
            for(Session item:sessions.getItems())if(!item.service.persistent())items.add(item);
            old.values().forEach(item->item.chat.dispose());
            sessions.getItems().setAll(items);
            items.stream().filter(item->item.service.conversationId().equals(retained)).findFirst().or(()->items.stream().findFirst()).ifPresent(item->sessions.getSelectionModel().select(item));
        }));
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
        if (petDock == null) {
            // Leave room for the editor beside the fixed-width companion at minimum window size.
            conversation.setMinWidth(440);
            petDock = new WorkbenchPetDock(interact);
            Session selected = sessions.getSelectionModel().getSelectedItem();
            if (selected != null) selected.chat.setCompanion(petDock);
        }
        petDock.showFrame(image);
    }

    void showPetBubble(String text, javafx.util.Duration duration) {
        if (petDock != null) petDock.showBubble(text, duration);
    }

    void setAccountBusy(boolean busy) { if (petDock != null) petDock.setBusy(busy); }

    void hidePetBubble() { if (petDock != null) petDock.hideBubble(); }

    void close() {
        closed=true;
        if (handoff != null) handoff.dispose();
        if (evolve != null) evolve.dispose();
        if (logos != null) logos.dispose();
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
