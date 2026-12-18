package app.ui.chat;

import app.platform.ResumeAssistant;
import app.ui.chat.ComponentPane.Tool;
import javafx.scene.control.Button;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.VBox;
import javafx.scene.shape.SVGPath;

import java.util.EnumMap;
import java.util.function.Predicate;

/** One sidebar per workbench, with an independent, lazily created page per tool. */
final class WorkbenchComponents extends VBox {
    private final EnumMap<Tool, ComponentPane> pages = new EnumMap<>(Tool.class);
    private final ToggleButton heading = new ToggleButton();
    private Button current;

    WorkbenchComponents(Predicate<ComponentPane> show, Runnable back) {
        setId("workbench-components");
        var arrow = new SVGPath();
        arrow.setContent("M1 2 L5 6 L9 2");
        arrow.getStyleClass().add("workbench-glyph");
        heading.setId("workbench-components-toggle");
        heading.setGraphic(arrow);
        heading.setMaxWidth(Double.MAX_VALUE);
        heading.setSelected(true);
        heading.selectedProperty().addListener((property, old, expanded) -> {
            arrow.setRotate(expanded ? 0 : -90);
            updateHeading();
        });
        updateHeading();

        var items = new VBox(1);
        items.setId("workbench-component-items");
        items.visibleProperty().bind(heading.selectedProperty());
        items.managedProperty().bind(items.visibleProperty());
        for (Tool tool : Tool.values()) {
            Button button = new Button(tool.title, WorkbenchTheme.glyph(tool.glyph));
            button.setId("workbench-" + tool.key);
            button.getStyleClass().add("component-entry");
            button.setTooltip(new Tooltip(tool.hint));
            button.setMaxWidth(Double.MAX_VALUE);
            button.setOnAction(event -> {
                if (current == button) return;
                var page = pages.computeIfAbsent(tool, key -> switch (key) {
                    case LOGOS, EVOLVE -> new PlatformPane(key, back);
                    case RESUME -> new ResumeAssistantPane(back, ResumeAssistant::perform);
                });
                if (!show.test(page)) return;
                clearSelection();
                current = button;
                current.getStyleClass().add("component-current");
                updateHeading();
            });
            items.getChildren().add(button);
        }
        getChildren().addAll(heading, items);
    }

    private void updateHeading() {
        heading.setText(heading.isSelected() || current == null ? "组件" : "组件  ·  " + current.getText());
        heading.setAccessibleText(heading.isSelected() ? "收起组件" : "展开组件");
    }

    void clearSelection() {
        if (current != null) current.getStyleClass().remove("component-current");
        current = null;
        updateHeading();
    }

    void dispose() {
        pages.values().forEach(ComponentPane::dispose);
        pages.clear();
    }
}
