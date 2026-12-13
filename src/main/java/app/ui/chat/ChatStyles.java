package app.ui.chat;

import app.ui.UiFonts;
import javafx.scene.layout.Region;
import javafx.scene.shape.Polygon;

final class ChatStyles {
    static final String NAME_STYLE=UiFonts.fxStyle("""
            -fx-text-fill: #eef6ff;
            -fx-font-size: 12px;
            -fx-font-weight: bold;
            """);
    static final int AVATAR_SIZE=40;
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
