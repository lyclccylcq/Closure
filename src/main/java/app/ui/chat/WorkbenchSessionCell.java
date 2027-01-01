package app.ui.chat;

import app.ui.chat.WorkbenchSessions.Session;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;

import java.util.function.Consumer;

/** Rebind the title and removal action whenever JavaFX recycles a visible row. */
final class WorkbenchSessionCell extends ListCell<Session> {
    private final Button remove = new Button("", WorkbenchTheme.glyph("trash"));
    private final HBox row;

    WorkbenchSessionCell(ListView<Session> list, Consumer<Session> askToRemove) {
        var name = new Label();
        row = new HBox(8, WorkbenchTheme.glyph("chat"), name, remove);
        setMinWidth(0);
        prefWidthProperty().bind(list.widthProperty().subtract(12));
        setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
        name.textProperty().bind(textProperty());
        name.textFillProperty().bind(textFillProperty());
        name.setTextOverrun(OverrunStyle.ELLIPSIS);
        name.setMinWidth(0);
        name.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(name, Priority.ALWAYS);
        row.setAlignment(Pos.CENTER_LEFT);
        row.prefWidthProperty().bind(widthProperty().subtract(22));
        remove.getStyleClass().add("session-remove");
        remove.setFocusTraversable(false);
        remove.setTooltip(new Tooltip());
        remove.setOnAction(event -> askToRemove.accept(getItem()));
        remove.visibleProperty().bind(selectedProperty().or(hoverProperty()));
    }

    @Override protected void updateItem(Session item, boolean empty) {
        textProperty().unbind();
        super.updateItem(item, empty);
        if (empty || item == null) {
            setText(null);
            setGraphic(null);
            return;
        }
        textProperty().bind(item.title);
        remove.setAccessibleText(item.action());
        remove.getTooltip().setText(item.action());
        setGraphic(row);
    }
}
