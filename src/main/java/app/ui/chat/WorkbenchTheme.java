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

    static ImageView logo() {
        ImageView view = icon(localImage("brand", "plus-pixel.png"));
        view.setId("workbench-logo"); view.setFitWidth(28); view.setFitHeight(24);
        view.setEffect(new javafx.scene.effect.ColorAdjust(0, -0.35, 0.75, 0.15));
        view.setAccessibleText("Closure 标识");
        return view;
    }
    static ImageView accountIcon(boolean busy) { return icon(localImage(busy ? "refresh" : "more", "plus-pixel.png")); }

    static javafx.scene.Node settingsIcon() { return settingsIcon(LOCAL); }
    static javafx.scene.Node settingsIcon(WorkbenchAssets assets) {
        try {
            var file = assets.path("settings-bat");
            if (file.isPresent()) {
                Image image = new Image(file.get().toUri().toString());
                if (!image.isError()) { ImageView view = icon(image); view.setFitWidth(18); view.setFitHeight(18); return view; }
            }
        } catch (RuntimeException unavailable) { }
        SVGPath bat = new SVGPath();
        bat.setContent("M1 4 L4 5 L6 3 L7 6 H9 L10 3 L12 5 L15 4 L14 10 L11 9 L8 14 L5 9 L2 10 Z");
        bat.setFill(Color.web("#ccbaff"));
        javafx.scene.layout.StackPane fallback = new javafx.scene.layout.StackPane(bat);
        fallback.setMinSize(18,18); fallback.setPrefSize(18,18); fallback.setMaxSize(18,18);
        return fallback;
    }

    static javafx.scene.Node glyph(String kind) {
        SVGPath icon = new SVGPath();
        icon.setContent(switch (kind) {
            case "send" -> "M2 8 L8 2 L14 8 L12 10 L9 7 L9 15 L7 15 L7 7 L4 10 Z";
            case "changes" -> "M2 3 H14 V5 H2 Z M2 7 H10 V9 H2 Z M2 11 H14 V13 H2 Z";
            case "stop" -> "M3 3 H13 V13 H3 Z";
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
