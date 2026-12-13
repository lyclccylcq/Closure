package app.ui.chat;

import app.ui.UiFonts;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.util.function.Consumer;

final class ChatInputBar extends HBox {
    private final TextArea inputField = new TextArea();
    private final Consumer<String> onSendMessage;

    ChatInputBar(Consumer<String> onSendMessage,Runnable onStop){
        super(8);
        this.onSendMessage=onSendMessage;
        inputField.setWrapText(true);
        inputField.setPrefRowCount(2);
        inputField.setId("workbench-editor");
        inputField.setPromptText("发消息给可露希尔");
        inputField.setTooltip(new Tooltip("Enter 发送，Shift+Enter 换行"));
        inputField.addEventFilter(KeyEvent.KEY_PRESSED,event -> {
            if(event.getCode()!=KeyCode.ENTER) return;
            event.consume();
            if(event.isShiftDown()) inputField.replaceSelection("\n");
            else sendCurrentMessage();
        });
        getStyleClass().add("workbench-composer");

        setPadding(new Insets(10,12,12,12));
        setAlignment(Pos.CENTER);
        UiFonts.applyJavaFxFont(inputField,14);

        Button sendButton=new Button("发送");
        UiFonts.applyJavaFxFont(sendButton,14);
        sendButton.setOnAction(event -> sendCurrentMessage());

        Button stopButton=new Button("停止");
        stopButton.setTooltip(new Tooltip("停止当前回复和排队消息"));
        UiFonts.applyJavaFxFont(stopButton,14);
        stopButton.setOnAction(event -> onStop.run());

        inputField.getStyleClass().add("workbench-composer-input");
        inputField.setMinWidth(0);
        sendButton.setGraphic(WorkbenchTheme.glyph("send"));
        stopButton.setGraphic(WorkbenchTheme.glyph("stop"));
        sendButton.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
        sendButton.setAccessibleText("发送");
        sendButton.setTooltip(new Tooltip("发送消息 (Enter)"));
        sendButton.disableProperty().bind(inputField.textProperty().map(String::isBlank));
        ChatStyles.chamfer(sendButton, 5);
        sendButton.setId("workbench-send");
        sendButton.getStyleClass().add("workbench-send");
        sendButton.setMinWidth(Region.USE_PREF_SIZE);
        stopButton.setId("workbench-stop");
        stopButton.getStyleClass().add("workbench-stop");
        stopButton.setMinWidth(Region.USE_PREF_SIZE);
        String keys = "Enter 发送 · Shift+Enter 换行";
        Label shortcut = new Label();
        shortcut.setTooltip(new Tooltip(keys));
        shortcut.setAccessibleText(keys);
        shortcut.textProperty().bind(shortcut.widthProperty().map(width ->
                width.doubleValue() >= 205 ? keys : width.doubleValue() >= 95 ? "Enter 发送" : ""));
        shortcut.setGraphic(WorkbenchTheme.glyph("keyboard"));
        shortcut.getStyleClass().add("workbench-shortcut");
        shortcut.setMinWidth(0);
        shortcut.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(shortcut,Priority.ALWAYS);
        HBox actions=new HBox(8,shortcut,stopButton,sendButton);
        actions.setAlignment(Pos.CENTER_LEFT);
        actions.getStyleClass().add("workbench-composer-actions");
        VBox surface=new VBox(inputField,actions);
        ChatStyles.chamfer(surface, 10);
        surface.getStyleClass().add("workbench-composer-surface");
        HBox.setHgrow(surface,Priority.ALWAYS);
        getChildren().add(surface);
    }

    String text(){return inputField.getText();}
    void text(String value){inputField.setText(value);}
    void draftListener(Consumer<String> changed){inputField.textProperty().addListener((p,a,b)->changed.accept(b));}

    void focusInput(){
        inputField.requestFocus();
    }

    private void sendCurrentMessage(){
        String text=inputField.getText().trim();
        if(text.isEmpty()){
            return;
        }

        inputField.clear();
        onSendMessage.accept(text);
    }
}
