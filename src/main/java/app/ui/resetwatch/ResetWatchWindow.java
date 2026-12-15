package app.ui.resetwatch;

import app.resetwatch.*;
import app.resetwatch.ResetFeed.Notice;
import app.resetwatch.ResetFeed.Topic;
import app.ui.UiFonts;
import javafx.application.Platform;
import javafx.embed.swing.JFXPanel;
import javafx.geometry.*;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Screen;
import javafx.stage.Stage;
import java.awt.Rectangle;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Shared desktop and Lambda digest. No network calls or file access on the UI thread. */
public final class ResetWatchWindow {
    private final ResetWatch watch;
    private final ResetAnnouncements announcements;
    private volatile String voiceStatus = "";
    private Stage stage;
    private CheckBox enabled;
    private Label status, checked, report;
    private Button check;
    private HBox filters;
    private VBox cards;
    private ScrollPane scroll;
    private Topic selected;
    private List<Notice> items;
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

    public void announce(List<Notice> news) {
        voiceStatus = "";
        var text = ResetMessages.digest(news, watch.displayClock(), ResetMessages.State.NEW);
        announcements.submit(new ResetWatch.ManualReport(watch.status(), text, news.getFirst()),
                () -> watch.enabled() && news.stream().allMatch(n -> n.resetAt() == null || n.pendingAt(watch.displayClock().instant())));
    }

    public void show(Rectangle owner) {
        new JFXPanel();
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
                var screen = Screen.getScreensForRectangle(owner.x, owner.y, owner.width, owner.height)
                        .stream().findFirst().orElse(Screen.getPrimary()).getVisualBounds();
                stage.setX(Math.clamp(owner.getCenterX() - stage.getWidth() / 2, screen.getMinX(),
                        Math.max(screen.getMinX(), screen.getMaxX() - stage.getWidth())));
                stage.setY(Math.clamp(owner.getCenterY() - stage.getHeight() / 2, screen.getMinY(),
                        Math.max(screen.getMinY(), screen.getMaxY() - stage.getHeight())));
                stage.show();
            }
            stage.toFront();
        });
    }

    private static Label label(String id, String text, String color, int size) {
        var value = new Label(text);
        value.setId(id);
        value.setStyle("-fx-text-fill: " + color + "; -fx-font-size: " + size + "px;");
        value.setWrapText(true);
        value.setMinHeight(Region.USE_PREF_SIZE);
        value.setMinWidth(0);
        value.setMaxWidth(Double.MAX_VALUE);
        return value;
    }
    private static HBox row(javafx.scene.Node left, javafx.scene.Node right) {
        var gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        var line = new HBox(8, left, gap, right);
        line.setAlignment(Pos.CENTER_LEFT);
        return line;
    }

    private void create() {
        stage = new Stage(); stage.setTitle("Tibo 动态"); stage.setAlwaysOnTop(true);
        stage.setWidth(560); stage.setHeight(610); stage.setMinWidth(456); stage.setMinHeight(490);
        var title = label("reset-watch-title", "Tibo 动态", "#faf7ff", 21);
        title.setStyle(title.getStyle() + "-fx-font-weight: bold;");
        var account = label("reset-watch-handle", "@thsottiaux", "#b4a9c9", 13);
        var heading = new HBox(10, title, account);
        heading.setAlignment(Pos.BASELINE_LEFT);
        enabled = new CheckBox("自动监控"); enabled.setId("reset-watch-enabled");
        enabled.setStyle("-fx-text-fill: #eeeaf4; -fx-mark-color: #54328b;");
        enabled.setOnAction(event -> { if (!updating) operation(watch.setEnabled(enabled.isSelected())); });
        var explanation = label("reset-watch-explanation", "近 7 天精选 · 启动时检查，之后每 12 小时一次", "#beb6cf", 12);
        filters = new HBox(6);
        cards = new VBox(9); cards.setFillWidth(true); cards.setPadding(new Insets(0, 4, 0, 0));
        scroll = new ScrollPane(cards);
        scroll.setId("reset-watch-feed"); scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setStyle("-fx-background: #201e2b; -fx-background-color: transparent; -fx-padding: 0; -fx-base: #39364a;");
        scroll.setMinHeight(80);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        status = label("reset-watch-status", "", "#c9c0dc", 12);
        report = label("reset-watch-excerpt", "", "#e3ddf6", 13);
        report.managedProperty().bind(report.visibleProperty()); report.setVisible(false);
        checked = label("reset-watch-checked", "", "#b4a9c9", 11);
        check = new Button("手动检查并播报"); check.setId("reset-watch-check"); check.setOnAction(event -> manualCheck());
        check.setStyle("-fx-background-color: #c7b6fa; -fx-text-fill: #24183e; -fx-background-radius: 8; -fx-padding: 8 14; -fx-cursor: hand;");
        var footer = row(new VBox(1, checked, ResetLinks.credit()), check);
        var page = new VBox(11, row(heading, enabled), explanation, filters, scroll, report, status, footer);
        page.setId("reset-watch-settings"); page.setPadding(new Insets(18, 20, 17, 20));
        page.setStyle(UiFonts.fxStyle("-fx-background-color: #201e2b; -fx-font-size: 13px;"));
        stage.setScene(new Scene(page));
        stage.setOnHidden(event -> { revision++; unsubscribe.run(); unsubscribe = () -> {}; report.setVisible(false); });
    }

    private Button filter(Topic topic) {
        long count = items.stream().filter(item -> topic == null || item.kind().topic() == topic).count();
        var button = new Button((topic == null ? "全部" : topic.label) + "  " + count);
        button.setId("tibo-filter-" + (topic == null ? "all" : topic.name().toLowerCase(java.util.Locale.ROOT)));
        button.setStyle("-fx-cursor: hand; -fx-background-radius: 7; -fx-padding: 6 10; -fx-font-size: 12px;"
                + (selected == topic ? "-fx-background-color: #52436d; -fx-text-fill: #f2eaff;"
                                     : "-fx-background-color: #2b293a; -fx-text-fill: #beb7d0;"));
        button.setOnAction(event -> { selected = topic; render(); });
        return button;
    }

    private void render() {
        filters.getChildren().setAll(filter(null));
        for (Topic topic : Topic.values()) filters.getChildren().add(filter(topic));
        cards.getChildren().clear();
        int index = 0;
        for (var notice : items) {
            if (selected != null && selected != notice.kind().topic()) continue;
            String color = switch (notice.kind().topic()) {
                case MODEL -> "#d2bcff";
                case TECH -> "#8cded5";
                case QUOTA -> "#f5cd98";
            };
            String suffix = index++ == 0 ? "" : "-" + index;
            var kind = label("reset-watch-latest" + suffix, notice.kind().label, color, 12);
            kind.setStyle(kind.getStyle() + "-fx-font-weight: bold;");
            var date = label("tibo-time" + suffix, time(notice.at()), "#b3adc5", 11);
            var meta = new HBox(12, kind, date);
            meta.setAlignment(Pos.CENTER_LEFT);
            var post = new Hyperlink("查看原帖 ↗");
            post.setId("reset-watch-post" + suffix);
            post.setStyle("-fx-text-fill: #c7b5ee; -fx-font-size: 12px; -fx-padding: 2;");
            post.setTooltip(new Tooltip(notice.url().toString()));
            post.setAccessibleHelp(notice.url().toString());
            post.setOnAction(event -> ResetLinks.open(notice.url()));
            var summary = label("tibo-summary" + suffix, ResetMessages.excerpt(notice, watch.displayClock()), "#f4f0fb", 14);
            summary.setLineSpacing(3);
            var card = new VBox(6, row(meta, post), summary);
            card.setPadding(new Insets(11, 14, 13, 14));
            card.setStyle("-fx-background-color: #2c293b; -fx-background-radius: 10;");
            cards.getChildren().add(card);
        }
        if (index == 0) {
            var empty = label("tibo-empty", items.isEmpty() ? "近 7 天还没有收录重要动态。" : "近 7 天没有这类动态。", "#bcb5d2", 13);
            empty.setPadding(new Insets(28, 12, 28, 12)); empty.setAlignment(Pos.CENTER);
            cards.getChildren().add(empty);
        }
        scroll.setVvalue(0);
    }

    private void manualCheck() {
        long ticket = revision; voiceStatus = "";
        operation(watch.checkAndReport().thenApply(value -> {
            Platform.runLater(() -> {
                if (disposed || ticket != revision) return;
                report.setText(value.text()); report.setVisible(true);
                announcements.submit(value, () -> true);
            });
            return value.status();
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
        check.setText(value.busy() ? "检查中…" : "手动检查并播报");
        status.setText(voiceStatus.isEmpty() ? value.message() : voiceStatus);
        checked.setText(value.checkedAt() == null ? "尚未成功检查" : "上次检查  " + time(value.checkedAt()));
        if (value.busy()) report.setVisible(false);
        if (!value.recent().equals(items)) {
            items = value.recent();
            render();
        }
    }
    private static String time(Instant value) { return value.atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MM-dd HH:mm")); }
    public void hide() { if (!initialized) return; Platform.runLater(() -> { if (stage != null) stage.hide(); }); }
    public void dispose() { disposed = true; announcements.close(); if (!initialized) return; Platform.runLater(() -> { revision++; unsubscribe.run(); if (stage != null) stage.close(); }); }
}
