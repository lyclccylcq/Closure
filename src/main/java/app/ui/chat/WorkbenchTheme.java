package app.ui.chat;

import app.chat.model.MessageRole;
import app.ui.UiFonts;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.VBox;
import javafx.scene.text.Font;
import javafx.scene.shape.SVGPath;
import javafx.scene.paint.Color;

import java.util.Objects;

final class WorkbenchTheme {
    private static final String ASSETS = "/ui/workbench/";
    private static final Font DISPLAY = loadFont("closure-display.ttf", 20);
    private static final WorkbenchAssets LOCAL = WorkbenchAssets.local();
    static final Image NEW_SESSION = localImage("new-session", "plus-pixel.png");
    static final Image OPEN_DIRECTORY = localImage("folder-open", "folder-open-glow.png");
    static final Image DIRECTORY = localImage("folder-closed", "folder-closed-glow.png");

    private WorkbenchTheme() {}

    static ImageView logo() { return icon(localImage("brand", "plus-pixel.png")); }
    static ImageView accountIcon(boolean busy) { return icon(localImage(busy ? "refresh" : "more", "plus-pixel.png")); }

    static javafx.scene.Node glyph(String kind) {
        SVGPath icon = new SVGPath();
        icon.setContent(switch (kind) {
            case "send" -> "M2 8 L8 2 L14 8 L12 10 L9 7 L9 15 L7 15 L7 7 L4 10 Z";
            case "stop" -> "M3 3 H13 V13 H3 Z";
            case "settings" -> "M6 1 H10 L11 4 L14 5 V9 L11 11 L10 14 H6 L5 11 L2 10 V6 L5 4 Z M6 6 V10 H10 V6 Z";
            case "sound" -> "M1 6 H4 L8 2 V14 L4 10 H1 Z M10 4 L12 3 Q17 8 12 13 L10 12 Q14 8 10 4 Z";
            default -> "M2 2 H14 V14 H2 Z M4 4 V12 H6 V4 Z M8 4 V12 H12 V4 Z";
        });
        icon.setFill(Color.web("#e6fdff")); icon.getStyleClass().add("workbench-glyph");
        javafx.scene.layout.StackPane box = new javafx.scene.layout.StackPane(icon);
        box.setMinSize(16,16); box.setPrefSize(16,16); box.setMaxSize(16,16);
        return box;
    }

    private static Image localImage(String key, String fallback) {
        try {
            var file = LOCAL.path(key);
            if (file.isPresent()) { Image image = new Image(file.get().toUri().toString()); if (!image.isError()) return image; }
        } catch (RuntimeException ignored) { }
        return loadImage(ASSETS + fallback);
    }


    static Label wordmark() {
        Label label = new Label("CLOSURE");
        label.setFont(DISPLAY);
        label.getStyleClass().add("workbench-brand");
        return label;
    }

    static Label heading(String text) {
        Label label = new Label(text);
        UiFonts.applyJavaFxFont(label, 13);
        label.getStyleClass().add("workbench-heading");
        return label;
    }

    static ImageView icon(Image image) {
        ImageView icon = new ImageView(image);
        icon.setFitWidth(16);
        icon.setFitHeight(16);
        icon.setPreserveRatio(true);
        icon.setSmooth(false);
        return icon;
    }

    static VBox welcome() {
        return welcome(true);
    }

    static VBox welcome(boolean showMascot) {
        Label name = new Label(MessageRole.CLOSURE.getDisplayName());
        name.getStyleClass().add("workbench-welcome-name");
        UiFonts.applyJavaFxFont(name, 23);

        VBox welcome = showMascot ? new VBox(9, new WorkbenchMascot(), name) : new VBox(9, name);
        welcome.setAlignment(Pos.CENTER);
        return welcome;
    }

    private static Image loadImage(String path) {
        return new Image(Objects.requireNonNull(WorkbenchTheme.class.getResource(path)).toExternalForm());
    }

    private static Font loadFont(String file, double size) {
        var resource = WorkbenchTheme.class.getResource(ASSETS + file);
        Font font = resource == null ? null : Font.loadFont(resource.toExternalForm(), size);
        return font != null ? font : Font.font(size);
    }
}
