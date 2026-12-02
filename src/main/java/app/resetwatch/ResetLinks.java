package app.resetwatch;

import app.ui.UiFonts;
import javafx.scene.control.Hyperlink;
import java.net.URI;
import java.util.concurrent.CompletableFuture;

/** Linked credit travels with every visible relay notice. External feed links are allowlisted. */
public final class ResetLinks {
    private ResetLinks() { }
    public static Hyperlink credit() {
        Hyperlink link = new Hyperlink("来源：codex-reset.com");
        link.setId("reset-watch-source");
        link.setStyle(UiFonts.fxStyle("-fx-text-fill: #bca9e5; -fx-font-size: 11px; -fx-padding: 2 0 0 0;"));
        link.setOnAction(event -> open(ResetFeed.SOURCE));
        return link;
    }
    public static void open(URI uri) {
        if (!ResetFeed.SOURCE.equals(uri) && !ResetFeed.validPost(uri)) return;
        CompletableFuture.runAsync(() -> {
            try { if (java.awt.Desktop.isDesktopSupported()) java.awt.Desktop.getDesktop().browse(uri); }
            catch (Exception ignored) { /* The visible URL remains available to copy in settings. */ }
        });
    }
}
