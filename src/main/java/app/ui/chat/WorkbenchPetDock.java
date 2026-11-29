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
import java.util.function.BiConsumer;

/** The shared renderer is an account companion in the workbench, not a second desktop pet. */
final class WorkbenchPetDock extends VBox {
    private final ImageView image = new ImageView();
    private final Label bubble = new Label(), title = new Label("API 账本"), summary = new Label("点击汇报消耗和余额");
    private final ScrollPane message = new ScrollPane(bubble);
    private final PauseTransition hideBubble = new PauseTransition(Duration.seconds(12));
    private WritableImage pixels;
    private boolean busy;

    WorkbenchPetDock(Runnable query, BiConsumer<Integer, Integer> menu) {
        super(6); setId("workbench-pet-dock"); getStyleClass().add("workbench-account-companion");
        setAlignment(Pos.BOTTOM_CENTER); setMinWidth(196); setPrefWidth(196); setMaxWidth(196); setMaxHeight(Region.USE_PREF_SIZE);
        title.setGraphic(WorkbenchTheme.accountIcon(false)); title.setId("workbench-account-title"); title.getStyleClass().add("workbench-account-title");
        summary.setId("workbench-account-summary"); summary.getStyleClass().add("workbench-account-summary");
        summary.setWrapText(true); summary.setMaxWidth(188);
        image.setId("workbench-mascot"); image.getProperties().put("source", "desktop-model");
        image.setFitWidth(180); image.setFitHeight(180); image.setPreserveRatio(true);
        image.setCursor(javafx.scene.Cursor.HAND); image.setFocusTraversable(true);
        image.setAccessibleRole(AccessibleRole.BUTTON); image.setAccessibleText("查询并汇报今日消耗与估算余额");
        Tooltip.install(image, new Tooltip("点击查消耗与余额 · 右键打开账户工具"));
        image.setOnMouseClicked(event -> {
            if (!busy && event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 1) query.run();
        });
        image.setOnKeyPressed(event -> {
            if (!busy && (event.getCode() == KeyCode.ENTER || event.getCode() == KeyCode.SPACE)) { query.run(); event.consume(); }
        });
        image.setOnContextMenuRequested(event -> { menu.accept((int) Math.round(event.getScreenX()), (int) Math.round(event.getScreenY())); event.consume(); });
        bubble.setId("workbench-pet-bubble"); bubble.getStyleClass().add("workbench-pet-bubble");
        bubble.setWrapText(true); bubble.setMinWidth(0); bubble.setMaxWidth(Double.MAX_VALUE);
        bubble.setMinHeight(Region.USE_PREF_SIZE); bubble.setVisible(false);
        message.setFitToWidth(true); message.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        message.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED); message.setPrefViewportHeight(90); message.setMaxHeight(120);
        message.getStyleClass().add("workbench-account-bubble-scroll"); message.setVisible(false); message.managedProperty().bind(message.visibleProperty());
        StackPane portrait = new StackPane(image); portrait.setMinSize(180,180); portrait.setMaxSize(180,180);
        getChildren().addAll(message,title,summary,portrait);
        hideBubble.setOnFinished(event -> hideBubble());
    }
    void showFrame(BufferedImage frame) { pixels = SwingFXUtils.toFXImage(frame, pixels); image.setImage(pixels); }
    void setBusy(boolean value) { busy = value; title.setGraphic(WorkbenchTheme.accountIcon(value)); title.setText(value ? "核对账本…" : "API 账本"); image.setCursor(value ? javafx.scene.Cursor.WAIT : javafx.scene.Cursor.HAND); }
    void showReport(app.billing.BalanceReport report) { summary.setText(report.accountSummaryText()); }
    void showBubble(String text, Duration duration) {
        bubble.setText(text); bubble.setVisible(true); message.setVisible(true); message.setVvalue(0);
        hideBubble.stop(); hideBubble.setDuration(duration == null ? Duration.seconds(12) : duration); hideBubble.playFromStart();
    }
    void hideBubble() { hideBubble.stop(); bubble.setVisible(false); message.setVisible(false); }
    void close() { hideBubble(); image.setImage(null); pixels = null; }
}
