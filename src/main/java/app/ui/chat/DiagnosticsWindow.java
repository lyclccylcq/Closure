package app.ui.chat;

import app.service.DesktopBuild;
import app.service.SpeechDiagnostics;
import app.service.SpeechDiagnostics.Sample;
import app.ui.UiFonts;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.*;
import javafx.stage.Stage;
import javafx.util.Duration;

import java.util.List;

/** Reads only process-local observations. Opening this window never makes a speech request. */
final class DiagnosticsWindow extends Stage {
    private static final int[] WIDTHS = {48, 108, 78, 85, 81, 79, 79, 79};
    private final SpeechDiagnostics history = SpeechDiagnostics.local();
    private final ListView<Sample> samples = new ListView<>();
    private final Label summary = label("", "daily-accent");
    private final Label detail = label("", "daily-line");
    private final Label phase = label("", "daily-subtitle");
    private final Label empty = label("", "daily-subtitle");
    private final Button clear = button("diagnostics-clear", "清空记录");
    private final CheckBox enabled = new CheckBox("记录本次运行的聊天计时");
    private final Timeline refresh = new Timeline(new KeyFrame(Duration.millis(500), event -> update()));

    DiagnosticsWindow() {
        setTitle("Closure · 版本与语音诊断");
        setMinWidth(780);
        setMinHeight(545);
        var build = DesktopBuild.current();
        var channel = label(build.channel(), "daily-accent");
        var title = label("版本与语音诊断", "daily-title");
        var fill = new Region();
        HBox.setHgrow(fill, Priority.ALWAYS);
        var header = new HBox(14, title, fill, channel);
        header.setAlignment(Pos.CENTER_LEFT);
        var version = label(build.version(), "daily-subtitle");
        version.setId("diagnostics-build");
        version.setTooltip(new Tooltip("安装版与 macOS 应用分别更新。核对提交号可以确认两个入口是否一致。"));

        enabled.setId("diagnostics-enabled");
        enabled.setSelected(history.enabled());
        enabled.setOnAction(event -> {
            history.enable(enabled.isSelected());
            update();
        });
        clear.setOnAction(event -> { history.clear(); update(); });
        var stretch = new Region();
        HBox.setHgrow(stretch, Priority.ALWAYS);
        var controls = new HBox(10, enabled, stretch, clear);
        controls.setAlignment(Pos.CENTER_LEFT);
        var privacy = label("只在内存保留最近 " + SpeechDiagnostics.LIMIT
                + " 轮计时。临时聊天不计入，不保存正文或声音。关闭记录或退出应用会清空。", "daily-subtitle");
        privacy.setWrapText(true);
        var heading = columns("轮次", "状态", "首字", "答复就绪", "朗读接手", "发出请求", "收到音频", "开始播放");
        heading.setPadding(new Insets(0, 0, 0, 14));
        samples.setId("diagnostics-samples");
        samples.setCellFactory(list -> new SampleCell());
        samples.setPlaceholder(empty);
        samples.setMinHeight(88);
        samples.setFixedCellSize(44);
        samples.getSelectionModel().selectedItemProperty().addListener((p, old, row) -> describe(row));
        VBox.setVgrow(samples, Priority.ALWAYS);
        summary.setId("diagnostics-summary");
        detail.setId("diagnostics-detail");
        detail.setWrapText(true);
        var note = label("上表从提交消息起计时，单位为毫秒。横线表示未观测到该事件。播放回调与实际出声可能有差异。", "daily-subtitle");
        note.setWrapText(true);

        phase.setId("diagnostics-phase");
        phase.setWrapText(true);
        var page = new VBox(header, version, controls, privacy, heading, samples, summary, detail, phase, note);
        page.getStyleClass().addAll("workbench", "daily-page");
        page.setStyle(UiFonts.fxStyle(""));
        page.getStylesheets().addAll(getClass().getResource("/ui/workbench.css").toExternalForm(),
                getClass().getResource("/ui/daily-tools.css").toExternalForm());
        var scene = new Scene(page, 804, 576);
        scene.setOnKeyPressed(event -> { if (event.getCode() == KeyCode.ESCAPE) close(); });
        setScene(scene);
        refresh.setCycleCount(Timeline.INDEFINITE);
        setOnShown(event -> { update(); refresh.play(); });
        setOnHidden(event -> { refresh.stop(); samples.getItems().clear(); });
    }

    private void update() {
        var rows = history.samples();
        boolean active = history.enabled();
        enabled.setSelected(active);
        clear.setDisable(rows.isEmpty());
        empty.setText(active ? "在 Lambda 发送一条普通消息，计时会显示在这里。" : "记录已关闭。开启后从下一条消息开始计时。");
        if (!rows.equals(samples.getItems())) {
            var selected = samples.getSelectionModel().getSelectedItem();
            boolean follow = samples.getSelectionModel().getSelectedIndex() <= 0;
            samples.getItems().setAll(rows);
            if (!rows.isEmpty()) {
                var keep = follow || selected == null ? rows.getFirst() : rows.stream()
                        .filter(s -> s.number() == selected.number()).findFirst().orElse(rows.getFirst());
                samples.getSelectionModel().select(keep);
                if (follow) samples.scrollTo(0);
            }
        }
        summary.setText(summarize(rows));
        describe(samples.getSelectionModel().getSelectedItem());
    }

    static String summarize(List<Sample> rows) {
        var waits = rows.stream().mapToLong(Sample::textWait).filter(ms -> ms >= 0).sorted().toArray();
        if (waits.length == 0) return "暂无同时观测到首字和起播的记录";
        long median = (waits[(waits.length - 1) / 2] + waits[waits.length / 2]) / 2;
        return "首字到起播    " + waits.length + " 轮      中位 " + median + " ms      最长 "
                + waits[waits.length - 1] + " ms";
    }

    private void describe(Sample row) {
        if (row == null) {
            detail.setText("选中一轮，可以查看请求等待和本地起播耗时。");
            phase.setText("只有首字和起播都有记录的轮次才参与统计。");
            return;
        }
        String wait = row.textWait() >= 0 && row.play() < row.firstText() ? "起播早于首字" : "首字后 " + ms(row.textWait());
        String kind = row.play() < 0 ? "" : row.pcm() ? "PCM   " : "文件   ";
        detail.setText(kind + wait + "     请求到音频 " + ms(row.requestWait())
                + "     音频到起播 " + ms(row.playbackWait()) + "     停止清理 " + ms(row.stopDuration()));
        long waiting = history.waitingMillis(row);
        phase.setText(waiting < 0 ? explain(row) : row.state().display() + "已持续 " + ms(waiting));
    }

    static String explain(Sample row) {
        if (row.play() < 0) return switch (row.state()) {
            case TEXT -> "未进入朗读流程。静音或追问后，上一轮可以只保留文字。";
            case CHAT_FAILED -> "本轮没有完整答复，未发起朗读。";
            case STOPPED, STOP_FAILED -> "起播前已请求停止。";
            default -> "本轮尚未收到起播回调。";
        };
        if (row.firstText() < 0 || row.play() <= row.firstText()) return "没有观测到首字之后的播放等待。";
        long start = row.firstText();
        long[] milestones = {row.ready(), row.request() < 0 ? row.speech() : row.request(), row.audio(), row.play()};
        String[] labels = {"等待完整答复", "准备朗读", row.request() < 0 ? "朗读接手到收到音频" : "语音请求到收到音频", "收到音频到起播"};
        long longest = 0;
        String label = "";
        for (int i = 0; i < milestones.length; i++) {
            long end = milestones[i];
            if (end <= start) continue;
            if (end - start > longest) {
                longest = end - start;
                label = labels[i];
            }
            start = end;
        }
        return "首字后耗时最长的一段为「" + label + "」，共 " + ms(longest) + "。";
    }

    private static String number(long ms) { return ms < 0 ? "—" : Long.toString(ms); }
    private static String ms(long ms) { return ms < 0 ? "—" : ms + " ms"; }

    private static HBox columns(String... values) {
        var box = new HBox(4);
        for (int i = 0; i < values.length; i++) {
            Label field = label(values[i], "daily-subtitle");
            field.setPrefWidth(WIDTHS[i]);
            field.setMinWidth(WIDTHS[i]);
            box.getChildren().add(field);
        }
        return box;
    }

    private static final class SampleCell extends ListCell<Sample> {
        @Override protected void updateItem(Sample row, boolean empty) {
            super.updateItem(row, empty);
            setGraphic(null);
            setAccessibleText(null);
            if (empty || row == null) return;
            var values = new String[]{"#" + row.number(), row.state().display(), number(row.firstText()),
                    number(row.ready()), number(row.speech()), number(row.request()), number(row.audio()), number(row.play())};
            var box = columns(values);
            box.getChildren().get(1).getStyleClass().add("daily-accent");
            setAccessibleText(String.join(" ", values));
            setGraphic(box);
        }
    }

    private static Button button(String id, String text) {
        var button = new Button(text);
        button.setId(id);
        button.getStyleClass().add("workbench-action");
        return button;
    }

    private static Label label(String text, String style) {
        var label = new Label(text);
        label.getStyleClass().add(style);
        return label;
    }
}
