package app.ui.chat;

import app.ui.UiFonts;
import javafx.scene.layout.Region;
import javafx.scene.shape.Polygon;

final class ChatStyles {
    static final String BACKGROUND_STYLE=UiFonts.fxStyle("-fx-background-color: #080c12;");
    static final String BUBBLE_STYLE=UiFonts.fxStyle("""
            -fx-background-color: #121b27;
            -fx-border-color: #3aaed2;
            -fx-border-width: 1;
            -fx-background-radius: 6;
            -fx-border-radius: 6;
            -fx-padding: 8 10 8 10;
            -fx-text-fill: #eef6ff;
            -fx-font-size: 14px;
            """);
    static final String NAME_STYLE=UiFonts.fxStyle("""
            -fx-text-fill: #eef6ff;
            -fx-font-size: 12px;
            -fx-font-weight: bold;
            """);
    static final String INPUT_STYLE=UiFonts.fxStyle("""
            -fx-background-color: #0e1620;
            -fx-border-color: #30586c;
            -fx-border-width: 1;
            -fx-text-fill: #eef6ff;
            -fx-prompt-text-fill: #6f8a9b;
            -fx-font-size: 14px;
            """);
    static final String BUTTON_STYLE=UiFonts.fxStyle("""
            -fx-background-color: #122a38;
            -fx-border-color: #3ad6ff;
            -fx-border-width: 1;
            -fx-text-fill: #eef6ff;
            -fx-font-size: 14px;
            -fx-padding: 7 18 7 18;
            """);
    static final int AVATAR_SIZE=40;
    // JavaFX Label 会在超过这个宽度时自然换行，短消息则保持按内容自适应。
    static final double BUBBLE_MAX_WIDTH=280;

    /** JavaFX can hit-test a new message before layout. Never expose an empty polygon. */
    static void chamfer(Region surface, double size) {
        surface.setScaleShape(false);
        surface.setCenterShape(false);
        Runnable resize = () -> {
            double w = surface.getWidth(), h = surface.getHeight(), c = Math.min(size, Math.min(w, h) / 2);
            surface.setShape(new Polygon(c, 0, w-c, 0, w, c, w, h-c, w-c, h, c, h, 0, h-c, 0, c));
        };
        resize.run();
        surface.widthProperty().addListener(observable -> resize.run());
        surface.heightProperty().addListener(observable -> resize.run());
    }

    private ChatStyles(){}
}
