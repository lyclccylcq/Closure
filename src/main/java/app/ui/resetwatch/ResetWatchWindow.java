package app.ui.resetwatch;

import app.resetwatch.*;
import app.ui.UiFonts;
import javafx.application.Platform;
import javafx.embed.swing.JFXPanel;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Stage;
import java.awt.Rectangle;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.CompletableFuture;

/** A small asynchronous settings page, owned by the existing desktop/workbench entry. */
public final class ResetWatchWindow {
    private final ResetWatch watch;
    private final ResetAnnouncements announcements;
    private ResetWatch.ManualReport displayedReport;
    private volatile String voiceStatus = "";
    private Stage stage;
    private CheckBox enabled;
    private Label status, checked, latest;
    private Hyperlink post;
    private TextArea excerpt;
    private Button check;
    private boolean updating;
    private volatile boolean disposed, initialized;
    private long revision;
    private Runnable unsubscribe = () -> {};

    public ResetWatchWindow(ResetWatch watch) { this(watch, CompletableFuture.completedFuture(null), Duration.ZERO, report -> CompletableFuture.completedFuture(null)); }
    public ResetWatchWindow(ResetWatch watch, CompletableFuture<?> greeting, Duration pause,
            java.util.function.Function<ResetWatch.ManualReport, CompletableFuture<Void>> deliver) {
        this.watch = java.util.Objects.requireNonNull(watch);
        announcements = new ResetAnnouncements(greeting, pause, deliver, error -> {
            voiceStatus = "语音未播出，请检查语音设置。";
            if (initialized) Platform.runLater(() -> { if (!disposed && stage != null) status.setText(voiceStatus); });
        });
    }
    public void announce(ResetFeed.Notice notice) {
        voiceStatus = "";
        announcements.submit(new ResetWatch.ManualReport(watch.status(), ResetMessages.automatic(notice, Clock.systemDefaultZone()), notice),
                () -> watch.enabled() && (notice.resetAt() == null || notice.pendingAt(Instant.now())));
    }
    public void show(Rectangle owner) {
        new JFXPanel(); // Called on Swing EDT: initializes the existing JavaFX runtime only.
        initialized = true; Platform.setImplicitExit(false);
        Platform.runLater(() -> {
            if (disposed) return;
            if (stage == null) create();
            revision++; unsubscribe.run();
            long ticket = revision;
            unsubscribe = watch.subscribe(value -> Platform.runLater(() -> {
                if (!disposed && ticket == revision) present(value);
            }));
            if (!stage.isShowing()) {
                stage.setX(Math.max(0, owner.getCenterX() - 250)); stage.setY(Math.max(0, owner.getCenterY() - 190));
                stage.show();
            }
            stage.toFront();
        });
    }
    private void create() {
        stage = new Stage(); stage.setTitle("额度重置提醒"); stage.setAlwaysOnTop(true); stage.setWidth(510); stage.setHeight(500); stage.setMinWidth(440); stage.setMinHeight(470);
        Label title = new Label("关注 Tibo · @thsottiaux"); title.setStyle("-fx-font-size: 17px; -fx-font-weight: bold;");
        enabled = new CheckBox("启用额度重置提醒"); enabled.setId("reset-watch-enabled");
        enabled.setOnAction(event -> { if (!updating) operation(watch.setEnabled(enabled.isSelected())); });
        Label explanation = new Label("自动检查：上线时一次，之后每 12 小时。无新消息时保持安静；手动检查会播报最近消息。未到期的预告可在下次上线时再提醒。"); explanation.setWrapText(true); explanation.setId("reset-watch-explanation");
        status = new Label(); status.setId("reset-watch-status"); status.setWrapText(true);
        checked = new Label(); checked.setId("reset-watch-checked");
        latest = new Label("尚未取得消息"); latest.setId("reset-watch-latest"); latest.setWrapText(true);
        excerpt = new TextArea(); excerpt.setId("reset-watch-excerpt"); excerpt.setEditable(false); excerpt.setWrapText(true); excerpt.setPrefRowCount(3); excerpt.setMinHeight(40);
        excerpt.setStyle("-fx-control-inner-background: #242230; -fx-text-fill: #ede8f6; -fx-background-insets: 0;");
        post = new Hyperlink(); post.setId("reset-watch-post"); post.setStyle("-fx-text-fill: #c7b5ee; -fx-font-size: 11px;"); post.setWrapText(true);
        post.setOnAction(event -> { var notice = watch.status().latest(); if (notice != null) ResetLinks.open(notice.url()); });
        check = new Button("手动检查并播报"); check.setId("reset-watch-check"); check.setOnAction(event -> manualCheck());
        check.setStyle("-fx-background-color: #393342; -fx-text-fill: #eeeaf4; -fx-background-radius: 8; -fx-padding: 8 14;");
        var credit = ResetLinks.credit();
        var bottom = new HBox(12, check, credit); bottom.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        var page = new VBox(10, title, enabled, explanation, status, checked, latest, excerpt, post, bottom);
        page.setId("reset-watch-settings"); page.setPadding(new Insets(18)); VBox.setVgrow(excerpt, Priority.ALWAYS);
        page.setStyle(UiFonts.fxStyle("-fx-background-color: #201e2b; -fx-font-size: 13px;"));
        var scene = new Scene(page);
        // Inline text colors avoid loading any remote content or changing other scenes.
        for (var label : new Label[]{title, explanation, status, checked, latest}) label.setStyle(label.getStyle() + "-fx-text-fill: #eeeaf4;");
        enabled.setStyle("-fx-text-fill: #eeeaf4;"); stage.setScene(scene);
        for (var label : new Label[]{explanation, status, latest}) {
            label.setMinHeight(Region.USE_PREF_SIZE); label.setMaxWidth(Double.MAX_VALUE);
        }
        stage.setOnHidden(event -> { revision++; unsubscribe.run(); unsubscribe = () -> {}; });
    }
    private void manualCheck() {
        long ticket = revision; voiceStatus = "";
        operation(watch.checkAndReport().thenApply(report -> {
            Platform.runLater(() -> { if (!disposed && ticket == revision) { displayedReport = report; excerpt.setText(report.text()); announcements.submit(report, () -> true); } });
            return report.status();
        }));
    }
    private void operation(CompletableFuture<ResetWatch.Status> future) {
        check.setDisable(true); enabled.setDisable(true); long ticket = revision;
        future.whenComplete((value, error) -> Platform.runLater(() -> {
            if (disposed || ticket != revision) return;
            present(watch.status());
            if (error != null) status.setText("操作未完成，已保留原记录；请稍后重试。");
        }));
    }
    private void present(ResetWatch.Status value) {
        updating = true; enabled.setSelected(value.enabled()); updating = false;
        enabled.setDisable(!value.loaded()); check.setDisable(value.busy());
        check.setText(value.busy() ? "检查中…" : "手动检查并播报"); status.setText(voiceStatus.isEmpty() ? value.message() : voiceStatus);
        checked.setText(value.checkedAt() == null ? "尚未成功检查" : "上次成功检查：" + time(value.checkedAt()));
        var notice = value.latest();
        latest.setText(notice == null ? "尚未取得消息" : notice.kind().label
                + (notice.resetAt() == null ? "" : " · " + ResetMessages.day(notice.resetAt(), Clock.systemDefaultZone())));
        excerpt.setText(displayedReport != null ? displayedReport.text() : notice == null ? "" : ResetMessages.automatic(notice, Clock.systemDefaultZone()));
        post.setText(notice == null ? "" : notice.url().toString()); post.setDisable(notice == null);
    }
    private static String time(Instant value) { return value.atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MM-dd HH:mm")); }
    public void hide() { if (!initialized) return; Platform.runLater(() -> { if (stage != null) stage.hide(); }); }
    public void dispose() { disposed = true; announcements.close(); if (!initialized) return; Platform.runLater(() -> { revision++; unsubscribe.run(); if (stage != null) stage.close(); }); }
}
