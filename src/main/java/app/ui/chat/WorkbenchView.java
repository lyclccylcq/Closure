package app.ui.chat;

import app.service.ChatService;
import app.character.CharacterActivityListener;
import app.service.ChatSpeechController;
import app.ui.UiFonts;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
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
    private final Supplier<ChatService> services;
    private final ChatSpeechController speech;
    private final CharacterActivityListener activity;
    private final WorkbenchProjectPane project;
    private final ListView<Session> sessions = new ListView<>();
    private final BorderPane conversation = new BorderPane();
    private final Label conversationTitle = new Label();
    private final SplitPane content = new SplitPane();
    private final ToggleButton showFiles = new ToggleButton("项目文件", WorkbenchTheme.icon(WorkbenchTheme.DIRECTORY));
    private double projectWidth = 306;
    private WorkbenchPetDock petDock;
    private Runnable openSettings = () -> {};
    private final WorkbenchFeedback feedback = new WorkbenchFeedback();

    WorkbenchView(Supplier<ChatService> services, Consumer<Consumer<Path>> chooseProject,
                  ChatSpeechController speech) {
        this(services, chooseProject, speech, CharacterActivityListener.NONE);
    }

    WorkbenchView(Supplier<ChatService> services, Consumer<Consumer<Path>> chooseProject,
                  ChatSpeechController speech, CharacterActivityListener activity) {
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
        add.setOnAction(event -> { feedback.click(); newSession(); });

        Button folder = new Button("", WorkbenchTheme.icon(WorkbenchTheme.OPEN_DIRECTORY));
        folder.setId("workbench-project-entry");
        folder.getStyleClass().add("workbench-project-entry");
        folder.setMinWidth(0);
        folder.setMaxWidth(Double.MAX_VALUE);
        folder.textProperty().bind(project.directory().map(WorkbenchProjectPane::fileName).orElse("打开项目"));
        folder.setOnAction(event -> {
            feedback.click();
            showFiles.setSelected(true);
            if (project.directory().get() == null) project.chooseDirectory();
        });

        sessions.setId("workbench-sessions");
        sessions.setAccessibleText("工作台会话");
        sessions.getStyleClass().add("workbench-session-list");
        sessions.setCellFactory(list -> new ListCell<>() {
            {
                setMinWidth(0);
                prefWidthProperty().bind(list.widthProperty().subtract(12));
                setTextOverrun(OverrunStyle.ELLIPSIS);
            }

            @Override
            protected void updateItem(Session item, boolean empty) {
                textProperty().unbind();
                super.updateItem(item, empty);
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
            if (oldValue != null && selected != oldValue) feedback.click();
            conversationTitle.textProperty().unbind();
            if (selected == null) {
                conversationTitle.setText("");
                conversation.setCenter(null);
            } else {
                conversationTitle.textProperty().bind(selected.title);
                conversation.setCenter(selected.chat);
                if (petDock != null) selected.chat.setCompanion(petDock);
                selected.chat.setSpeechActive(isVisible());
                selected.chat.scrollToLatestMessage();
            }
        });
        visibleProperty().addListener((property, oldValue, visible) -> {
            Session selected = sessions.getSelectionModel().getSelectedItem();
            if (selected != null) selected.chat.setSpeechActive(visible);
        });

        Button settings = new Button("设置／管理", WorkbenchTheme.glyph("settings"));
        settings.setId("workbench-settings"); settings.getStyleClass().add("workbench-settings");
        settings.setMaxWidth(Double.MAX_VALUE); settings.setAlignment(Pos.CENTER_LEFT);
        settings.setTooltip(new Tooltip("API 管理、余额同步与查询"));
        settings.setOnAction(event -> { feedback.click(); openSettings.run(); });
        VBox navigation = new VBox(10, identity, add, WorkbenchTheme.heading("项目"), folder,
                WorkbenchTheme.heading("会话"), sessions, settings);
        navigation.setId("workbench-navigation");
        navigation.setPrefWidth(222);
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
        showNavigation.setSelected(true);
        showNavigation.selectedProperty().addListener((property, oldValue, visible) -> {
            feedback.click(); setLeft(visible ? navigation : null);
        });

        showFiles.setId("workbench-toggle-files");
        showFiles.getStyleClass().add("workbench-panel-toggle");
        showFiles.setTooltip(new Tooltip("显示或隐藏项目文件"));
        showFiles.selectedProperty().addListener((property, oldValue, visible) -> { feedback.click(); setFilesVisible(visible); });
        ToggleButton sounds = new ToggleButton("音效", WorkbenchTheme.glyph("sound"));
        sounds.setId("workbench-toggle-sounds"); sounds.getStyleClass().add("workbench-panel-toggle");
        sounds.setTooltip(new Tooltip("界面短音效，不影响可露语音"));
        sounds.selectedProperty().bindBidirectional(feedback.enabledProperty());
        HBox toolbar = new HBox(11, showNavigation, conversationTitle, sounds, showFiles);
        toolbar.setAlignment(Pos.CENTER_LEFT);
        toolbar.getStyleClass().add("workbench-toolbar");
        conversation.setTop(toolbar);

        project.setId("workbench-project-pane");
        project.setMinWidth(245);
        SplitPane.setResizableWithParent(project, false);
        content.getStyleClass().add("workbench-panels");
        content.getItems().add(conversation);
        setCenter(content);
        newSession();
    }

    private void setFilesVisible(boolean visible) {
        if (visible) {
            content.getItems().add(project);
            double available = content.getWidth();
            content.setDividerPositions(available > 0 ? 1 - projectWidth / available : 0.65);
        } else {
            if (project.getWidth() > 0) projectWidth = project.getWidth();
            content.getItems().remove(project);
        }
    }

    private void newSession() {
        Session session = new Session(services.get(), speech, activity);
        sessions.getItems().addFirst(session);
        sessions.getSelectionModel().select(session);
    }

    void openProject(Path directory) {
        showFiles.setSelected(true);
        project.openProject(directory);
    }

    void setSettingsAction(Runnable action) { openSettings = Objects.requireNonNull(action); }

    void showPetFrame(BufferedImage image, Runnable interact) {
        if (petDock == null) {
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
    void accountFeedback() { feedback.accountFinished(); }

    void hidePetBubble() { if (petDock != null) petDock.hideBubble(); }

    void close() {
        feedback.close();
        if (petDock != null) petDock.close();
        project.close();
        for (Session session : sessions.getItems()) {
            session.chat.dispose();
            session.service.close();
        }
        sessions.getItems().clear();
    }

    private static final class Session {
        private final ChatService service;
        private final ChatView chat;
        private final StringProperty title = new SimpleStringProperty("新会话");
        private boolean named;

        private Session(ChatService service, ChatSpeechController speech, CharacterActivityListener activity) {
            this.service = service;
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
