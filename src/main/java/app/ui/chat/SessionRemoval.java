package app.ui.chat;

import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

/** Inline confirmation in the existing Swing-hosted workbench, with no second window. */
final class SessionRemoval extends StackPane {
    static final String CONSEQUENCES = "聊天记录、草稿、源自本会话的记忆和相关交接记录都会删除，无法撤销。"
            + "为防止旧记忆写回，已保存会话中正在生成的回复也会停止。";
    private final Button cancel = new Button("取消");
    private final Button confirm = new Button();
    private final Label error = new Label();
    private final String action;

    SessionRemoval(String title, String action, boolean temporary, boolean daily,
                   Runnable dismiss, Runnable submit) {
        this.action = action;
        setId("session-removal");
        setManaged(false);
        var question = new Label(action + "？");
        question.getStyleClass().add("removal-heading");
        var name = new Label(title);
        name.setId("removal-title");
        name.setWrapText(true);
        var message = new Label(temporary ? "这段临时聊天和草稿会消失，不影响已保存的记忆。"
                : (daily ? "保留「日常通讯」入口。" : "") + CONSEQUENCES);
        message.setWrapText(true);
        message.getStyleClass().add("removal-message");
        error.getStyleClass().add("removal-error");
        error.setWrapText(true);
        error.visibleProperty().bind(error.textProperty().isNotEmpty());
        error.managedProperty().bind(error.visibleProperty());
        cancel.setId("removal-cancel");
        cancel.getStyleClass().add("workbench-action");
        cancel.setOnAction(event -> dismiss.run());
        confirm.setId("removal-confirm");
        confirm.setText(action);
        confirm.getStyleClass().add("workbench-action");
        confirm.setOnAction(event -> {
            cancel.setDisable(true);
            confirm.setDisable(true);
            confirm.setText("处理中…");
            error.setText("");
            submit.run();
        });
        var actions = new HBox(10, cancel, confirm);
        actions.setAlignment(Pos.CENTER_RIGHT);
        var card = new VBox(13, question, name, message, error, actions);
        card.setMaxSize(388, Region.USE_PREF_SIZE);
        card.getStyleClass().add("removal-card");
        getChildren().add(card);
        setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ESCAPE) { cancel.fire(); event.consume(); }
        });
    }

    void focusCancel() { cancel.requestFocus(); }
    void dismissIfIdle() { cancel.fire(); }

    void failed(Throwable failure) {
        error.setText(MemoryWindow.explain(failure));
        cancel.setDisable(false);
        confirm.setDisable(false);
        confirm.setText(action);
        focusCancel();
    }
}
