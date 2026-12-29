package app.ui.resetwatch;

import app.githubbrief.GitHubBrief;
import app.githubbrief.GitHubFeed.*;
import javafx.application.Platform;
import javafx.geometry.*;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import java.awt.Desktop;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.CompletableFuture;
import static app.ui.resetwatch.ResetWatchWindow.*;

/** Keeps the public project descriptions on screen and sends only the local brief to speech. */
final class GitHubPane extends VBox {
    private final Label title = label("github-source", "GitHub 热点", "#faf7ff", 17);
    private final CheckBox enabled = new CheckBox("启动时询问");
    private final Label status = label("github-status", "", "#c9c0dc", 12);
    private final Label checked = label("github-checked", "", "#b4a9c9", 12);
    private final VBox cards = new VBox(9);
    private final Button refresh = new Button("刷新"), play = new Button("播报简介");
    private final Runnable replay;
    private Edition showing;

    GitHubPane(GitHubBrief brief) {
        super(11);
        setId("github-pane");
        title.setStyle(title.getStyle() + "-fx-font-weight: bold;");
        enabled.setId("github-enabled");
        enabled.setStyle("-fx-text-fill: #eeeaf4; -fx-mark-color: #54328b;");
        enabled.setOnAction(event -> brief.setEnabled(enabled.isSelected()));
        var preference = label("github-preference", "每天选一个热门项目，几句话讲清它能做什么。确认后才播报。", "#beb6cf", 12);
        var scroll = new ScrollPane(cards);
        cards.setPadding(new Insets(0, 4, 0, 0));
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setStyle("-fx-background: #201e2b; -fx-background-color: transparent; -fx-padding: 0; -fx-base: #39364a;");
        scroll.setMinHeight(80);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        refresh.setId("github-refresh"); play.setId("github-play");
        refresh.setOnAction(event -> brief.refresh());
        String style = "-fx-background-radius: 8; -fx-padding: 8 17; -fx-cursor: hand;";
        refresh.setStyle(style + "-fx-background-color: #383449; -fx-text-fill: #f4efff;");
        play.setStyle(style + "-fx-background-color: #c7b6fa; -fx-text-fill: #24183e; -fx-font-weight: bold;");
        getChildren().addAll(row(title, enabled), preference, scroll, status, row(checked, new HBox(8, refresh, play)));
        replay = brief::replay;
    }

    void present(GitHubBrief.Status value, Runnable confirm) {
        enabled.setSelected(value.enabled());
        enabled.setDisable(!value.loaded());
        refresh.setDisable(!value.loaded() || value.busy() || value.queued());
        play.setDisable(!value.loaded() || value.busy() || value.intro() == null || (value.queued() && confirm == null));
        Runnable action = value.queued() ? confirm : replay;
        play.setOnAction(event -> { if (action != null) action.run(); });
        refresh.setText(value.busy() ? "更新中…" : "刷新");
        status.setText(value.message());
        checked.setText(value.checkedAt() == null ? "尚未获取榜单"
                : "上次更新  " + value.checkedAt().atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MM-dd HH:mm")));
        if (value.edition() == null) {
            var empty = label("github-empty", value.busy() ? "正在获取项目…" : "点击「刷新」获取 3 个近期热门项目。", "#bcb5d2", 13);
            empty.setPadding(new Insets(28, 12, 28, 12)); empty.setAlignment(Pos.CENTER);
            cards.getChildren().setAll(empty);
        } else if (!value.edition().equals(showing)) {
            showing = value.edition();
            boolean daily = showing.origin() == Origin.TRENDING;
            title.setText(daily ? "GitHub Trending · 日榜" : "GitHub 搜索 · 近 7 天新项目");
            cards.getChildren().clear();
            int index = 1;
            for (var project : showing.projects()) {
                var summary = value.intro() != null && value.intro().project().equals(project) ? value.intro().summary() : "";
                cards.getChildren().add(card(index++, project, daily, summary));
            }
        }
    }
    private VBox card(int index, Project project, boolean daily, String summary) {
        var link = new Hyperlink(project.name() + " ↗");
        link.setId("github-project-" + index);
        link.setStyle("-fx-text-fill: #e1d4ff; -fx-font-size: 15px; -fx-font-weight: bold; -fx-padding: 1 0;");
        link.setMinWidth(0);
        link.setTooltip(new Tooltip(project.url().toString()));
        link.setAccessibleHelp(project.url().toString());
        link.setOnAction(event -> CompletableFuture.runAsync(() -> {
            try { Desktop.getDesktop().browse(project.url()); }
            catch (Exception unavailable) { Platform.runLater(() -> status.setText(project.url().toString())); }
        }));
        var stars = label("github-stars-" + index, (daily ? "当日 +" : "累计 ") + project.stars() + " ★", "#f5cd98", 12);
        stars.setMinWidth(Region.USE_PREF_SIZE);
        var topic = label("github-topic-" + index, project.topic(), "#8cded5", 12);
        var language = label("github-language-" + index, project.language(), "#bcb4cf", 12);
        var box = new VBox(6, row(link, stars), new HBox(12, topic, language));
        if (!summary.isEmpty()) {
            var intro = label("github-intro", "本期简介  ·  " + summary, "#e1d4ff", 14);
            intro.setLineSpacing(3);
            box.getChildren().add(intro);
        }
        if (!project.description().isBlank()) {
            var description = label("github-description-" + index, project.description(), "#ded9eb", 13);
            description.setLineSpacing(2); box.getChildren().add(description);
        }
        box.setPadding(new Insets(11, 14, 13, 14));
        box.setStyle("-fx-background-color: #2c293b; -fx-background-radius: 10;");
        return box;
    }
}
