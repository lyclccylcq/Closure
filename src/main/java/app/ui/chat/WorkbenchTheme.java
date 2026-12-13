package app.ui.chat;

import app.chat.model.MessageRole;
import app.ui.UiFonts;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.effect.ColorAdjust;
import javafx.scene.effect.DropShadow;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Polygon;
import javafx.scene.text.Font;
import javafx.scene.shape.SVGPath;
import javafx.scene.paint.Color;

import java.util.Objects;

final class WorkbenchTheme {
    private static final String ASSETS = "/ui/workbench/";
    private static final Font DISPLAY = loadFont("closure-display.ttf", 20);
    private static final WorkbenchAssets LOCAL = WorkbenchAssets.local();
    private static final WorkbenchAssets ACCENTS = WorkbenchAssets.accents();
    static final Image NEW_SESSION = localImage("new-session", "plus-pixel.png");
    static final Image OPEN_DIRECTORY = localImage("folder-open", "folder-open-glow.png");
    static final Image DIRECTORY = localImage("folder-closed", "folder-closed-glow.png");

    static final Image ADD_PROJECT = imageOr(ACCENTS, "add-project", OPEN_DIRECTORY);

    private WorkbenchTheme() {}

    static ImageView logo() {
        ImageView view = icon(localImage("brand", "plus-pixel.png"));
        view.setId("workbench-logo");
        view.setFitWidth(36);
        view.setFitHeight(28);
        view.setEffect(new DropShadow(9, Color.web("#9040ff80")));
        view.setAccessibleText("Closure 标识");
        return view;
    }

    static Node accent(String key) {
        return accent(ACCENTS, key);
    }

    static Node accent(WorkbenchAssets assets, String key) {
        Image image = imageOr(assets, key, null);
        if (image == null) return glyph(key);
        ImageView view = icon(image);
        if (!key.equals("read-only")) illuminate(view);
        return view;
    }

    static Node more() {
        Image image = imageOr(LOCAL, "more", null);
        if (image == null) return glyph("more");
        ImageView view = icon(image);
        illuminate(view);
        return view;
    }

    private static void illuminate(ImageView view) {
        DropShadow glow = new DropShadow(5, Color.web("#e5dcff88"));
        glow.setInput(new ColorAdjust(0, 0, 1, 0));
        view.setEffect(glow);
    }

    static Node refreshIcon() {
        Image image = imageOr(LOCAL, "refresh", null);
        return image == null ? glyph("refresh") : icon(image);
    }

    static Node settingsIcon() { return settingsIcon(LOCAL); }
    static Node settingsIcon(WorkbenchAssets assets) {
        Image image = imageOr(assets, "settings-bat", null);
        if (image != null) {
            ImageView view = icon(image);
            view.setFitWidth(18);
            view.setFitHeight(18);
            return view;
        }
        SVGPath bat = new SVGPath();
        bat.setContent("M1 4 L4 5 L6 3 L7 6 H9 L10 3 L12 5 L15 4 L14 10 L11 9 L8 14 L5 9 L2 10 Z");
        bat.setFill(Color.web("#ccbaff"));
        javafx.scene.layout.StackPane fallback = new javafx.scene.layout.StackPane(bat);
        fallback.setMinSize(18,18); fallback.setPrefSize(18,18); fallback.setMaxSize(18,18);
        return fallback;
    }

    static StackPane glyph(String kind) {
        SVGPath icon = new SVGPath();
        icon.setContent(switch (kind) {
            case "send" -> "M2 8 L8 2 L14 8 M8 3 V15";
            case "changes" -> "M2 3 H2.3 M6 3 H15 M2 8 H2.3 M6 8 H15 M2 13 H2.3 M6 13 H15";
            case "sidebar" -> "M2 1.5 H14 Q15 1.5 15 2.5 V13.5 Q15 14.5 14 14.5 H2 Q1 14.5 1 13.5 V2.5 Q1 1.5 2 1.5 Z M5 2 V14";
            case "chat" -> "M3 2 H13 Q15 2 15 4 V10 Q15 12 13 12 H7 L3 15 V12 Q1 12 1 10 V4 Q1 2 3 2 Z";
            case "stop" -> "M3 3 H13 V13 H3 Z";
            case "keyboard" -> "M0 3 H16 V13 H0 Z M3 6 H3.2 M6 6 H6.2 M9 6 H9.2 M12 6 H12.2 M5 10 H11";
            case "file" -> "M3 1 H9 L13 5 V15 H3 Z M9 1 V5 H13 M6 9 H10 M6 12 H9";
            case "refresh" -> "M14 7 A6 6 0 1 0 13 11 M14 3 V7 H10";
            case "more" -> "M8 1 L11 4 L8 7 L5 4 Z M4 8 L7 11 L4 14 L1 11 Z M12 8 L15 11 L12 14 L9 11 Z";
            case "memory" -> "M1 4 L5 6 Q8 5 11 6 L15 4 V10 Q15 14 8 14 Q1 14 1 10 Z M5 9 V10 M11 9 V10";
            case "reset-watch" -> "M3 7 A5 5 0 0 1 13 7 V10 L15 12 H1 L3 10 Z M7 15 H9";
            case "read-only" -> "M3 7 H13 V15 H3 Z M5 7 V4 A3 3 0 0 1 11 4 V7 M8 10 V12";
            default -> throw new IllegalArgumentException("Unknown workbench glyph: " + kind);
        });
        icon.getStyleClass().addAll("workbench-glyph", "glyph-" + kind);
        StackPane box = new StackPane(icon);
        box.setMinSize(16,16); box.setPrefSize(16,16); box.setMaxSize(16,16);
        box.setMouseTransparent(true);
        return box;
    }

    /** Keep the chamfer constant in logical pixels even on a wide composer. */
    static void chamfer(Region surface, double size) {
        Polygon outline = new Polygon();
        surface.setShape(outline);
        surface.setScaleShape(false);
        surface.setCenterShape(false);
        Runnable resize = () -> {
            double w = surface.getWidth(), h = surface.getHeight(), c = Math.min(size, Math.min(w, h) / 2);
            outline.getPoints().setAll(c, 0d, w-c, 0d, w, c, w, h-c, w-c, h, c, h, 0d, h-c, 0d, c);
        };
        surface.widthProperty().addListener(observable -> resize.run());
        surface.heightProperty().addListener(observable -> resize.run());
        resize.run();
    }

    private static Image imageOr(WorkbenchAssets assets, String key, Image fallback) {
        try {
            var file = assets.path(key);
            if (file.isPresent()) {
                Image image = new Image(file.get().toUri().toString());
                if (!image.isError()) return image;
            }
        } catch (RuntimeException unavailable) {
            // A missing or invalid personal icon affects only this one control.
        }
        return fallback;
    }

    private static Image localImage(String key, String fallback) {
        Image image = imageOr(LOCAL, key, null);
        return image == null ? loadImage(ASSETS + fallback) : image;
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
