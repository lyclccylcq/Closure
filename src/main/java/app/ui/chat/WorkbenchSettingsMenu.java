package app.ui.chat;

import app.ui.UiFonts;
import javafx.geometry.Side;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.skin.ContextMenuSkin;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.SVGPath;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.shape.StrokeLineJoin;

import java.util.Objects;

/** The workbench settings popup owns its styling and follows the workbench lifetime. */
final class WorkbenchSettingsMenu {
    private final ContextMenu menu = new ContextMenu();
    private final String stylesheet = Objects.requireNonNull(
            getClass().getResource("/ui/settings-menu.css")).toExternalForm();

    WorkbenchSettingsMenu(Runnable openAccounts, Runnable openMemory, Runnable openResetWatch) {
        UiFonts.javaFxFamily();
        menu.setId("workbench-settings-menu");
        menu.getStyleClass().add("workbench-settings-menu");
        menu.setStyle(UiFonts.fxStyle("-fx-font-size: 13px;"));
        menu.setAutoHide(true);
        menu.setHideOnEscape(true);
        menu.setConsumeAutoHidingEvents(true);
        menu.getItems().addAll(
                item("workbench-accounts-menu", "API 账户管理",
                        "M10.3 6.5 A3.8 3.8 0 1 1 2.7 6.5 A3.8 3.8 0 1 1 10.3 6.5 "
                                + "M9.2 9.2 L17 17 M13 13 L15 11 M15.5 15.5 L17.5 13.5", openAccounts),
                item("workbench-memory-menu", "会话与记忆",
                        "M10 4.5 C7 2.5 4 2.5 2 3.5 V16.5 C5 15.5 7.5 16 10 18 "
                                + "M10 4.5 C13 2.5 16 2.5 18 3.5 V16.5 C15 15.5 12.5 16 10 18 V4.5", openMemory),
                item("workbench-reset-watch-menu", "Tibo 动态",
                        "M5 8 C5 1 15 1 15 8 V13 L17 15 H3 L5 13 Z M8 18 H12", openResetWatch));
        // Style the skin before the first size calculation, independently of owner CSS.
        var skin = new ContextMenuSkin(menu);
        menu.setSkin(skin);
        ((Parent) skin.getNode()).getStylesheets().add(stylesheet);
        menu.getScene().getRoot().applyCss();
    }

    void toggle(Node anchor) {
        if (menu.isShowing()) {
            hide();
        } else if (anchor.getScene() != null && anchor.getScene().getWindow().isShowing()) {
            menu.show(anchor, Side.TOP, 0, -8);
            // The first CSS pass can change the three-row popup height after JavaFX positions it.
            var root = menu.getScene().getRoot();
            root.applyCss();
            root.layout();
            var panel = menu.getSkin().getNode();
            var bounds = panel.localToScreen(panel.getLayoutBounds());
            var button = anchor.localToScreen(anchor.getBoundsInLocal());
            if (bounds != null && button != null && bounds.getMaxY() > button.getMinY() - 8) {
                var screens = javafx.stage.Screen.getScreensForRectangle(button.getMinX(), button.getMinY(),
                        button.getWidth(), button.getHeight());
                double top = button.getMinY() - 8 - bounds.getHeight();
                if (!screens.isEmpty() && top >= screens.getFirst().getVisualBounds().getMinY())
                    menu.setY(menu.getY() + top - bounds.getMinY());
            }
        }
    }

    void hide() {
        menu.hide();
    }

    private MenuItem item(String id, String text, String path, Runnable action) {
        SVGPath shape = new SVGPath();
        shape.setContent(path);
        shape.setStrokeLineCap(StrokeLineCap.ROUND);
        shape.setStrokeLineJoin(StrokeLineJoin.ROUND);
        shape.getStyleClass().add("settings-menu-icon");
        StackPane graphic = new StackPane(shape);
        graphic.setMinSize(20, 20);
        graphic.setPrefSize(20, 20);
        graphic.setMaxSize(20, 20);
        graphic.setMouseTransparent(true);
        MenuItem item = new MenuItem(text, graphic);
        item.setId(id);
        item.setOnAction(event -> {
            hide();
            action.run();
        });
        return item;
    }
}
