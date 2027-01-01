package app.ui.chat;

import app.chat.model.ChatMessage;
import app.chat.model.MessageRole;
import app.ui.UiFonts;
import javafx.beans.binding.Bindings;
import javafx.embed.swing.SwingFXUtils;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Circle;
import java.util.Objects;

final class MessageBubble extends HBox {
    private final Label bubbleLabel;

    MessageBubble(ChatMessage message){
        super(8);
        boolean isUser=message.getRole().isUser();

        setMaxWidth(Double.MAX_VALUE);
        setMinWidth(0);
        getStyleClass().add(isUser ? "user-message-row" : "assistant-message-row");
        setAlignment(isUser ? Pos.TOP_RIGHT : Pos.TOP_LEFT);

        if(isUser) getStylesheets().add(Objects.requireNonNull(getClass().getResource("/ui/message-bubbles.css")).toExternalForm());
        bubbleLabel=createBubbleLabel(message.getContent(),isUser);
        // The row grows with the viewport. The label uses its natural width up to this limit.
        bubbleLabel.maxWidthProperty().bind(Bindings.max(0, widthProperty()
                .subtract(isUser ? 0 : ChatStyles.AVATAR_SIZE+getSpacing()).multiply(isUser ? 0.85 : 1)));
        VBox contentColumn=createContentColumn(message,isUser);
        HBox.setHgrow(contentColumn,Priority.ALWAYS);

        if(isUser){
            getChildren().add(contentColumn);
        }else{
            getChildren().addAll(createAvatarView(),contentColumn);
        }
    }

    private VBox createContentColumn(ChatMessage message,boolean isUser){
        VBox contentColumn=new VBox(4);
        contentColumn.setMinWidth(0);
        contentColumn.setFillWidth(false);
        contentColumn.setAlignment(isUser ? Pos.TOP_RIGHT : Pos.TOP_LEFT);

        if(!isUser){
            Label nameLabel=new Label(message.getRole().getDisplayName());
            nameLabel.setStyle(ChatStyles.NAME_STYLE);
            UiFonts.applyJavaFxFont(nameLabel,12);
            contentColumn.getChildren().add(nameLabel);
        }
        contentColumn.getChildren().add(bubbleLabel);
        return contentColumn;
    }

    void setContent(String content){
        bubbleLabel.setText(content);
    }

    private Label createBubbleLabel(String content,boolean isUser){
        Label label=new Label(content);
        if(isUser) {
            label.getStyleClass().add("user-message-bubble");
            ChatStyles.chamfer(label, 8);
        }
        // JavaFX 自己处理文本测量和换行，避免 Swing JTextArea 手算尺寸的问题。
        label.setWrapText(true);
        label.setMinWidth(0);
        label.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
        label.getStyleClass().add(isUser ? "workbench-user-message" : "workbench-assistant-message");
        UiFonts.applyJavaFxFont(label,14);
        return label;
    }

    // Share one decoded portrait across messages. Each view needs its own clip node.
    private static final class AssistantAvatar {
        private static final int PIXELS = 2 * ChatStyles.AVATAR_SIZE;
        static final Image IMAGE = WorkbenchAssets.portraits().avatar()
                .<Image>map(source -> SwingFXUtils.toFXImage(source, null))
                .orElseGet(() -> new Image(Objects.requireNonNull(
                        MessageBubble.class.getResource(MessageRole.CLOSURE.getAvatarPath())).toExternalForm(),
                        PIXELS, PIXELS, true, true));
    }

    private static ImageView createAvatarView() {
        ImageView avatar = new ImageView(AssistantAvatar.IMAGE);
        avatar.setFitWidth(ChatStyles.AVATAR_SIZE);
        avatar.setFitHeight(ChatStyles.AVATAR_SIZE);
        double radius = ChatStyles.AVATAR_SIZE / 2.0;
        avatar.setClip(new Circle(radius, radius, radius));
        avatar.setPreserveRatio(true);
        avatar.setSmooth(true);
        return avatar;
    }
}
