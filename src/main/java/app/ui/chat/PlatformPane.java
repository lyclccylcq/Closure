package app.ui.chat;

import app.platform.Evolve;
import app.platform.Logos;
import app.platform.PlatformClient;
import app.platform.PlatformSessions;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;

import java.awt.Desktop;
import java.net.URI;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/** Each destination owns its form and session. All UI state stays on the FX thread. */
final class PlatformPane extends ComponentPane {
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("M/d  E", Locale.CHINA);
    private final boolean training;
    private final PlatformSessions sessions;
    private final CheckBox remember = new CheckBox("在这台 Mac 上记住登录");
    private final TextField server = new TextField();
    private final TextField username = new TextField();
    private final PasswordField secret = new PasswordField();
    private final Label status = label("", "platform-note");
    private final VBox body = new VBox(12);
    private final HBox account = new HBox(8);
    private final VBox form;
    private Evolve evolve;
    private Logos logos;
    private boolean busy, closed, checked, saved;
    private boolean allLessons;
    private String query = "";

    PlatformPane(Tool tool, Runnable back) {
        this(tool, back, PlatformSessions.local(tool == Tool.EVOLVE));
    }

    PlatformPane(Tool tool, Runnable back, PlatformSessions sessions) {
        super(tool, back);
        training = tool == Tool.EVOLVE;
        this.sessions = sessions;
        if (!training) header.getChildren().add(button("website", "打开 Logos 网站 ↗", this::browse));
        header.getChildren().add(account);
        status.setId("platform-status");
        status.setWrapText(true);
        status.setMinHeight(Region.USE_PREF_SIZE);
        body.getStyleClass().add("platform-body");
        setCenter(body);

        server.setId("platform-server");
        server.setPromptText("https://…");
        if (!training) server.setText(Logos.SERVER);
        username.setId("platform-username");
        username.setPromptText("Logos 成员账号");
        secret.setId("platform-secret");
        secret.setPromptText(training ? "Evolve 访问口令" : "Logos 密码");
        Button submit = button("connect", training ? "连接 Evolve" : "登录 Logos", this::connect);
        submit.getStyleClass().add("platform-primary");
        submit.setMaxWidth(Double.MAX_VALUE);
        secret.setOnAction(event -> submit.fire());
        Label intro = label(training ? "查看本周安排，取消或恢复单日训练。"
                : "使用独立的 Logos 账号查看学习计划、管理章节进度。", "platform-note");
        intro.setWrapText(true);
        Label hint = label(training ? "在 Evolve App 的「设置 → 账号与服务器」中查看地址和访问口令。"
                : "浏览器与这里分别登录。请确认服务器地址后再输入密码。", "platform-note");
        hint.setWrapText(true);
        form = new VBox(10, label(training ? "训练计划" : "学习进度", "platform-title"), intro,
                field("服务器地址", server));
        if (!training) form.getChildren().add(field("账号", username));
        form.getChildren().add(field(training ? "访问口令" : "密码", secret));
        remember.setId("platform-remember");
        remember.getStyleClass().add("platform-quiet");
        remember.setSelected(sessions != null);
        remember.setTooltip(new Tooltip(training ? "访问口令存入本机钥匙串，断开时移除。"
                : "只保存有效会话，不保存密码。退出登录时移除。"));
        if (sessions != null) form.getChildren().add(remember);
        form.getChildren().addAll(submit, hint);
        if (sessions == null) form.getChildren().add(label("仅在本次运行期间保持连接", "platform-quiet"));
        form.getStyleClass().add("platform-form");
        form.setMaxSize(420, Region.USE_PREF_SIZE);
        signIn("");
    }

    @Override void enter() {
        if (busy || closed) return;
        if (connected()) { refresh(); return; }
        if (!checked && sessions != null) {
            checked = true;
            run("正在恢复登录…", sessions::restore, restored -> {
                if (restored == null) return;
                server.setText(restored.server());
                if (restored.expired()) {
                    signIn("Logos 会话已到期，请重新登录。");
                    return;
                }
                evolve = restored.evolve();
                logos = restored.logos();
                if (logos != null) username.setText(logos.username());
                saved = true;
                showAccount(false);
                refresh();
            });
        }
    }

    @Override void leave() {
        secret.clear();
        setBottom(null);
    }

    @Override void dispose() {
        closed = true;
        leave();
        if (logos != null && !saved) revoke(logos);
        logos = null;
        evolve = null;
        body.getChildren().clear();
    }

    private static void revoke(Logos session) {
        Thread.startVirtualThread(() -> {
            try { session.logout(); }
            catch (RuntimeException ignored) { /* Closing the view never waits for a remote response. */ }
        });
    }

    private boolean connected() { return evolve != null || logos != null; }

    private void signIn(String message) {
        saved = false;
        evolve = null;
        logos = null;
        query = "";
        allLessons = false;
        account.getChildren().clear();
        setBottom(null);
        secret.clear();
        var center = new StackPane(form);
        VBox.setVgrow(center, Priority.ALWAYS);
        body.getChildren().setAll(center, status);
        status.setText(message);
    }

    private void connect() {
        String address = server.getText().strip();
        String user = username.getText().strip();
        String password = secret.getText();
        if (address.isEmpty() || password.isBlank() || (!training && user.isEmpty())) {
            status.setText("请填写服务器地址和登录信息。");
            return;
        }
        secret.clear();
        boolean keep = sessions != null && remember.isSelected();
        run(training ? "正在读取本周训练…" : "正在登录 Logos…", () -> {
            Evolve plan = training ? new Evolve(address, password) : null;
            Evolve.Week week = training ? plan.week() : null;
            Logos study = training ? null : Logos.login(address, user, password);
            boolean stored = false;
            if (keep) {
                try {
                    if (training) sessions.remember(plan);
                    else sessions.remember(study);
                    stored = true;
                } catch (PlatformSessions.Unavailable unavailable) {
                    // The connection itself is valid. Keep it usable in this process.
                }
            }
            return new Connection(plan, week, study, stored);
        }, connection -> {
            evolve = connection.evolve();
            logos = connection.logos();
            saved = connection.saved();
            showAccount(keep && !saved);
            if (training) training(connection.week());
            else refresh();
        });
    }

    private record Connection(Evolve evolve, Evolve.Week week, Logos logos, boolean saved) {}

    private void showAccount(boolean saveFailed) {
        account.getChildren().setAll(button("refresh", "刷新", this::refresh),
                button("disconnect", training ? "断开" : "退出登录", this::disconnect));
        if (saveFailed) account.getChildren().add(0, label("未能保存，仅本次有效", "platform-note"));
    }

    private void disconnect() {
        var session = logos;
        boolean forget = saved;
        signIn("");
        username.clear();
        run("正在退出…", () -> {
            String warning = forget ? forgetLogin() : "";
            if (session != null) {
                try { session.logout(); }
                catch (RuntimeException unavailable) {
                    return "暂时无法确认服务器是否撤销了会话。" + warning;
                }
            }
            return (training ? "已断开 Evolve。" : "已退出 Logos。") + warning;
        }, status::setText);
    }

    private String forgetLogin() {
        try { sessions.clear(); return ""; }
        catch (PlatformSessions.Unavailable unavailable) { return "未能完整移除本机登录记录，请检查钥匙串与目录权限。"; }
    }

    private void refresh() {
        setBottom(null);
        body.getChildren().setAll(status);
        if (evolve != null) run("正在刷新训练计划…", evolve::week, this::training);
        if (logos != null) run("正在刷新学习进度…", logos::study, this::reading);
    }

    private <T> void run(String progress, Supplier<T> job, Consumer<T> success) {
        if (busy || closed) return;
        busy = true;
        account.setDisable(true);
        form.setDisable(true);
        status.setText(progress);
        boolean hadSavedLogin = saved;
        Thread.startVirtualThread(() -> {
            try {
                T value = job.get();
                Platform.runLater(() -> {
                    if (closed) {
                        if (value instanceof Connection c && c.logos() != null && !c.saved()) revoke(c.logos());
                        return;
                    }
                    ready();
                    success.accept(value);
                });
            } catch (RuntimeException e) {
                boolean rejected = e instanceof PlatformClient.Problem p && p.needsLogin();
                String warning = rejected && hadSavedLogin ? forgetLogin() : "";
                Platform.runLater(() -> {
                    if (closed) return;
                    ready();
                    String message = e instanceof PlatformClient.Problem || e instanceof PlatformSessions.Unavailable
                            ? e.getMessage() : "无法读取平台数据，请检查服务版本。";
                    if (rejected) {
                        signIn(message + warning);
                    } else if (e instanceof PlatformSessions.Unavailable) {
                        checked = false;
                        status.setText(message + " 返回会话后再进入可重试。");
                    } else if (connected()) {
                        body.getChildren().setAll(status);
                        status.setText(message + " 请刷新核对最新状态。");
                    } else {
                        status.setText(message);
                    }
                });
            }
        });
    }

    private void ready() {
        busy = false;
        account.setDisable(false);
        form.setDisable(false);
        status.setText("");
    }

    private void browse() {
        Thread.startVirtualThread(() -> {
            try { Desktop.getDesktop().browse(URI.create(Logos.WEBSITE)); }
            catch (Exception unavailable) {
                Platform.runLater(() -> status.setText("请用浏览器访问 " + Logos.WEBSITE));
            }
        });
    }

    private void confirm(String prompt, Runnable change) {
        Label target = label(prompt, "platform-copy");
        target.setWrapText(true);
        target.setMaxHeight(100);
        target.setTooltip(new Tooltip(prompt));
        target.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(target, Priority.ALWAYS);
        Button yes = button("confirm", "确认同步", () -> {
            setBottom(null);
            body.getChildren().setAll(status);
            run("正在同步修改…", () -> {
                change.run();
                return true;
            }, ignored -> refresh());
        });
        yes.getStyleClass().add("platform-primary");
        var bar = line(target, button("dismiss", "返回", () -> setBottom(null)), yes);
        bar.getStyleClass().add("platform-confirm");
        setBottom(bar);
    }

    private void training(Evolve.Week week) {
        var session = evolve;
        var days = week.days();
        long finished = days.stream().filter(Evolve.Day::done).count();
        var heading = line(label("本周训练", "platform-title"), spacer(),
                label(week.today() + "    ·    已训练 " + finished + " 天", "platform-accent"));
        var list = rows(days, day -> {
            String state = day.active() ? "进行中" : day.done() ? "已完成" : day.cancelled() ? "已取消"
                    : day.type().equals("rest") ? "休息" : day.past() ? "未训练" : "待训练";
            String when = day.today() ? "今天  " + DAY.format(day.date()) : DAY.format(day.date());
            var stamp = label(when, day.today() ? "platform-accent" : "platform-note");
            stamp.setMinWidth(115);
            var type = switch (day.type()) { case "rest" -> "休息"; case "cardio" -> "有氧"; default -> "力量"; };
            var detail = type + (day.focus().isBlank() ? "" : "  ·  " + day.focus());
            HBox row = line(stamp, description(day.name(), detail), label(state, "platform-note"));
            if (day.today()) row.getStyleClass().add("platform-today");
            if (day.editable()) {
                String verb = day.cancelled() ? "恢复训练" : "取消训练";
                row.getChildren().add(button("change-" + day.date(), verb, () ->
                        confirm(day.date() + "  " + day.name() + "，确认" + verb + "？"
                                + (day.cancelled() ? "仅恢复当日安排。" : "仅影响这一天，无记录的训练也会取消。"),
                                () -> session.change(day))));
            }
            return row;
        });
        // Fit the week at the supported minimum window size. Keep scrolling for smaller hosts.
        list.fixedCellSizeProperty().bind(Bindings.max(51, Bindings.min(68,
                list.heightProperty().subtract(2).divide(7))));
        list.setPlaceholder(label("还没有训练计划，请先在 Evolve 制定周计划。", "platform-note"));
        status.setText("按 Evolve 的日期显示。调整单日安排会同步到 Evolve，周计划模板保持不变。");
        body.getChildren().setAll(heading, status, list);
    }

    private void reading(Logos.Study study) {
        var session = logos;
        boolean inPlan = study.planned() && !allLessons;
        var source = inPlan ? study.plan() : study.library();
        long read = source.stream().filter(Logos.Lesson::read).count();
        var heading = line(label(inPlan ? "学习计划" : "全部章节", "platform-title"), spacer(),
                label("已读 " + read + " / " + source.size() + " 节", "platform-accent"));
        status.setText(session.username() + "    ·    " + (!study.planned() ? "尚未制定学习计划"
                : "计划内今日已读 " + study.todayDone() + " 节，目标 " + study.goal() + " 节    ·    截止 " + study.end()
                + (study.missing() == 0 ? "" : "    ·    " + study.missing() + " 节暂不可用")));
        TextField search = new TextField(query);
        search.setPromptText("按章节名称搜索");
        search.setId("platform-search");
        HBox.setHgrow(search, Priority.ALWAYS);
        var filters = line(search);
        if (study.planned()) filters.getChildren().add(button("scope", inPlan ? "全部章节" : "回到计划", () -> {
            allLessons = !allLessons;
            query = "";
            setBottom(null);
            reading(study);
        }));
        var list = rows(source, lesson -> {
            String verb = lesson.read() ? "标为未读" : "标为已读";
            var action = button("progress", verb, () -> confirm("在 Logos 将《" + lesson.title() + "》" + verb + "？",
                    () -> session.change(lesson)));
            var mark = label(lesson.read() ? "已读" : "未读", lesson.read() ? "platform-accent" : "platform-note");
            return line(mark, description(lesson.title(), lesson.read() ? lesson.completedOn().toString() : ""), action);
        });
        list.setPlaceholder(label("没有符合条件的章节", "platform-note"));
        Runnable filter = () -> {
            setBottom(null);
            query = search.getText();
            String key = query.strip().toLowerCase(Locale.ROOT);
            list.getItems().setAll(source.stream().filter(l -> l.title().toLowerCase(Locale.ROOT).contains(key)).toList());
        };
        search.textProperty().addListener(ignored -> filter.run());
        if (!query.isEmpty()) filter.run();
        else if (inPlan) source.stream().filter(l -> !l.read()).findFirst().ifPresent(list::scrollTo);
        body.getChildren().setAll(heading, status, filters, list);
    }

    private static <T> ListView<T> rows(List<T> items, Function<T,HBox> render) {
        ListView<T> list = new ListView<>();
        list.setId("platform-list");
        list.getItems().setAll(items);
        list.setMinHeight(0);
        VBox.setVgrow(list, Priority.ALWAYS);
        list.setFixedCellSize(64);
        list.setCellFactory(owner -> new ListCell<>() {
            @Override protected void updateItem(T item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) { setGraphic(null); return; }
                HBox row = render.apply(item);
                row.getStyleClass().add("platform-row");
                row.prefWidthProperty().bind(owner.widthProperty().subtract(30));
                row.setMinHeight(0);
                row.maxHeightProperty().bind(owner.fixedCellSizeProperty().subtract(4));
                row.prefHeightProperty().bind(row.maxHeightProperty());
                setGraphic(row);
            }
        });
        return list;
    }

    private static VBox description(String name, String extra) {
        var title = label(name, "platform-copy");
        title.setTooltip(new Tooltip(name));
        var box = new VBox(3, title);
        box.setMinWidth(0);
        box.setAlignment(Pos.CENTER_LEFT);
        if (!extra.isEmpty()) {
            var detail = label(extra, "platform-quiet");
            detail.setTooltip(new Tooltip(extra));
            box.getChildren().add(detail);
        }
        HBox.setHgrow(box, Priority.ALWAYS);
        return box;
    }

    private static VBox field(String text, TextField input) {
        Label label = label(text, "platform-copy");
        label.setLabelFor(input);
        return new VBox(5, label, input);
    }
}
