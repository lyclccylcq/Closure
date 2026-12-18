package app.ui.chat;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;

/** A component owns its content. The workbench owns navigation and the retained conversation. */
abstract class ComponentPane extends BorderPane {
    enum Tool {
        LOGOS("logos", "Logos", "logos", "学习计划与阅读进度"),
        EVOLVE("evolve", "Evolve 管理", "evolve", "本周训练与单日调整"),
        RESUME("resume", "简历助手", "file", "打开本机的简历更新助手");

        final String key, title, glyph, hint;

        Tool(String key, String title, String glyph, String hint) {
            this.key = key;
            this.title = title;
            this.glyph = glyph;
            this.hint = hint;
        }
    }

    final HBox header;

    ComponentPane(Tool tool, Runnable back) {
        setId(tool.key + "-pane");
        getStyleClass().add("platform-pane");
        var title = label(tool.title, "platform-name");
        title.setGraphic(WorkbenchTheme.glyph(tool.glyph));
        header = line(button("back", "返回会话", back), title, spacer());
        header.getStyleClass().add("workbench-toolbar");
        setTop(header);
    }

    abstract void enter();
    abstract void leave();
    void dispose() { leave(); }

    static Label label(String text, String style) {
        var label = new Label(text);
        label.getStyleClass().add(style);
        return label;
    }

    static Region spacer() {
        var region = new Region();
        HBox.setHgrow(region, Priority.ALWAYS);
        return region;
    }

    static HBox line(Node... nodes) {
        var box = new HBox(12, nodes);
        box.setAlignment(Pos.CENTER_LEFT);
        return box;
    }

    static Button button(String id, String title, Runnable action) {
        var button = new Button(title);
        button.setId("platform-" + id);
        button.setMinWidth(Region.USE_PREF_SIZE);
        button.setOnAction(event -> action.run());
        return button;
    }
}
