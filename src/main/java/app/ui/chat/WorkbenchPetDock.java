package app.ui.chat;

import javafx.animation.PauseTransition;
import javafx.embed.swing.SwingFXUtils;
import javafx.geometry.Pos;
import javafx.scene.AccessibleRole;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
import javafx.scene.image.ImageView;
import javafx.scene.image.WritableImage;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import java.awt.image.BufferedImage;

/** The shared renderer is an account companion in the workbench, not a second desktop pet. */
final class WorkbenchPetDock extends VBox {
    private final ImageView image = new ImageView();
    private final Label bubble = new Label();
    private final ScrollPane message = new ScrollPane();
    private final javafx.scene.control.Hyperlink source = app.resetwatch.ResetLinks.credit();
    private final PauseTransition hideBubble = new PauseTransition(Duration.seconds(12));
    private WritableImage pixels;
    private boolean busy;

    WorkbenchPetDock(Runnable query) {
        super(6); setId("workbench-pet-dock"); getStyleClass().add("workbench-account-companion");
        setAlignment(Pos.BOTTOM_CENTER); setMinWidth(196); setPrefWidth(196); setMaxWidth(196); setMaxHeight(Region.USE_PREF_SIZE);
        image.setId("workbench-mascot"); image.getProperties().put("source", "desktop-model");
        image.setFitWidth(180); image.setFitHeight(180); image.setPreserveRatio(true);
        image.setCursor(javafx.scene.Cursor.HAND); image.setFocusTraversable(true);
        image.setAccessibleRole(AccessibleRole.BUTTON); image.setAccessibleText("查询并汇报今日消耗与估算余额");
        Tooltip.install(image, new Tooltip("点击查询并汇报消耗与余额"));
        image.setOnMouseClicked(event -> {
            if (!busy && event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 1) query.run();
        });
        image.setOnKeyPressed(event -> {
            if (!busy && (event.getCode() == KeyCode.ENTER || event.getCode() == KeyCode.SPACE)) { query.run(); event.consume(); }
        });
        bubble.setId("workbench-pet-bubble"); bubble.getStyleClass().add("workbench-pet-bubble");
        bubble.setWrapText(true); bubble.setMinWidth(0); bubble.setMaxWidth(Double.MAX_VALUE);
        bubble.setMinHeight(Region.USE_PREF_SIZE); bubble.setVisible(false);
        source.setVisible(false); source.managedProperty().bind(source.visibleProperty());
        message.setContent(new VBox(3, bubble, source));
        message.setFitToWidth(true); message.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        message.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED); message.setPrefViewportHeight(90); message.setMaxHeight(120);
        message.getStyleClass().add("workbench-account-bubble-scroll"); message.setVisible(false); message.managedProperty().bind(message.visibleProperty());
        StackPane portrait = new StackPane(image); portrait.setMinSize(180,180); portrait.setMaxSize(180,180);
        getChildren().addAll(message,portrait);
        hideBubble.setOnFinished(event -> hideBubble());
    }
    void showFrame(BufferedImage frame) { pixels = SwingFXUtils.toFXImage(frame, pixels); image.setImage(pixels); }
    void setBusy(boolean value) {
        busy = value;
        image.setCursor(javafx.scene.Cursor.HAND);
        image.setAccessibleText(value ? "正在查询消耗与余额" : "查询并汇报今日消耗与估算余额");
    }
    void showBubble(String text, Duration duration) {
        source.setVisible(false);
        bubble.setText(text); bubble.setVisible(true); message.setVisible(true); message.setVvalue(0);
        hideBubble.stop(); hideBubble.setDuration(duration == null ? Duration.seconds(12) : duration); hideBubble.playFromStart();
    }
    void showResetNotice(String text, Duration duration) { showBubble(text, duration); source.setVisible(true); }
    void hideBubble() { source.setVisible(false); hideBubble.stop(); bubble.setVisible(false); message.setVisible(false); }
    void close() { hideBubble(); image.setImage(null); pixels = null; }
}
