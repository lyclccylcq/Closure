package app.ui.chat;

import app.platform.ResumeAssistant.Action;
import app.platform.ResumeAssistant.Result;
import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.SVGPath;

import java.util.function.Function;

final class ResumeAssistantPane extends ComponentPane {
    private final Function<Action, Result> assistant;
    private final Label badge = label("", "resume-badge");
    private final Label note = label("", "platform-note");
    private final Button open = button("resume-open", "打开简历更新助手 ↗", () -> request(Action.OPEN));
    private final Button reveal = button("resume-reveal", "在访达中显示", () -> request(Action.REVEAL));
    private final Button retry = button("resume-retry", "重新检测", () -> request(Action.INSPECT));
    private long revision;

    ResumeAssistantPane(Runnable back, Function<Action, Result> assistant) {
        super(Tool.RESUME, back);
        this.assistant = assistant;
        badge.setId("resume-status");
        note.setId("resume-note");
        note.setWrapText(true);
        note.setMinHeight(Region.USE_PREF_SIZE);
        var document = new SVGPath();
        document.setContent("M3 1 H15 L21 7 V27 H3 Z M15 1 V7 H21 M8 13 H16 M8 17 H16 M8 21 H13");
        document.getStyleClass().addAll("workbench-glyph", "glyph-file");
        var icon = new StackPane(document);
        icon.getStyleClass().add("resume-icon");
        var title = line(icon, label("简历更新助手", "platform-title"), spacer(), badge);
        var detail = new VBox(5, label("用一份 PDF 更新三个招聘平台的附件简历。", "platform-copy"),
                label("BOSS 直聘   ·   智联招聘   ·   前程无忧", "platform-quiet"));
        open.getStyleClass().add("platform-primary");
        for (Button button : new Button[]{open, reveal, retry}) {
            button.managedProperty().bind(button.visibleProperty());
        }
        var card = new VBox(18, title, detail, line(open, reveal, retry), note);
        card.getStyleClass().addAll("platform-form", "resume-card");
        card.setMaxSize(464, Region.USE_PREF_SIZE);
        setCenter(new StackPane(card));
    }

    @Override void enter() { request(Action.INSPECT); }
    @Override void leave() { ++revision; }

    private void request(Action action) {
        long ticket = ++revision;
        if (action == Action.INSPECT) {
            badge.setText("检测中");
            note.setText("正在检查本机应用…");
            showActions(false, false);
        }
        open.setDisable(true);
        reveal.setDisable(true);
        retry.setDisable(true);
        Thread.startVirtualThread(() -> {
            Result result;
            try {
                result = assistant.apply(action);
            } catch (RuntimeException unavailable) {
                result = Result.FAILED;
            }
            Result outcome = result;
            Platform.runLater(() -> {
                if (ticket == revision) render(action, outcome);
            });
        });
    }

    private void render(Action action, Result result) {
        boolean ready = result == Result.READY || result == Result.OPENED || result == Result.REVEALED;
        badge.setText(switch (result) {
            case MISSING -> "未找到";
            case UNSUPPORTED -> "仅限 macOS";
            case FAILED -> "需要检查";
            default -> "已安装";
        });
        note.setText(switch (result) {
            case READY -> "选择文件、登录和提交都在独立应用中完成。";
            case OPENED -> "已请求打开应用，请在简历更新助手中继续。";
            case REVEALED -> "已请求在访达中显示应用。";
            case MISSING -> "请把「简历更新助手.app」放到「应用程序」或桌面的「简历」文件夹后重新检测。";
            case UNSUPPORTED -> "请在安装了简历更新助手的 Mac 上使用此组件。";
            case FAILED -> action == Action.INSPECT
                    ? "无法验证简历更新助手，请检查应用是否完整，以及 Closure 的访问权限。"
                    : "操作未完成，请检查应用及系统权限后重新检测。";
        });
        showActions(ready, !ready && result != Result.UNSUPPORTED);
        open.setDisable(false);
        reveal.setDisable(false);
        retry.setDisable(false);
    }

    private void showActions(boolean ready, boolean retryable) {
        open.setVisible(ready);
        reveal.setVisible(ready);
        retry.setVisible(retryable);
    }
}
