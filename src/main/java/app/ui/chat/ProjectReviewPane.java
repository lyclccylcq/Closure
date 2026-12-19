package app.ui.chat;

import app.service.ChatProjectAnalysis;
import app.service.ChatProjectEdits;
import app.service.ChatProjectEdits.Plan;
import app.service.ChatProjectAnalysis.Answer;
import app.service.ChatProjectAnalysis.Observation;
import app.service.ChatProjectMaterials;
import app.service.ChatProjectStructure;
import app.service.ChatProjectProposal;
import app.service.ChatProjectMaterials.Review;
import app.service.ChatProjectMaterials.Source;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.*;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Temporary materials with separate, explicit consent for sending and for local actions. */
final class ProjectReviewPane extends BorderPane implements AutoCloseable {
    static final String LOCAL_NOTE = "仅在本机预览。核对后再决定是否发送，每轮最多 20 KiB。";
    private final Path directory;
    private final BiConsumer<Path, Consumer<List<Path>>> chooser;
    private final ChatProjectAnalysis analysis;
    private final ProjectReviewHistory history;
    private final Runnable refresh;
    private Plan pending;
    private Runnable returnFromPlan;
    private AtomicBoolean running;
    private final TextArea question = input("question", "希望可露检查什么？例如，为什么空列表会让这次调用失败？");
    private final TextArea error = input("error", "可贴入报错或调用栈，请先移除个人信息和凭据。");
    private final Label status = muted(LOCAL_NOTE);
    private final Label phase = title("本机预览");
    private final Button clear = action("clear", "清空本轮", this::clear);
    private final Button check = action("check", "只做分析", () -> preview(false));
    private final Button suggest = action("suggest", "修改建议", () -> preview(true));
    private final Button structure = action("structure", "查看结构", this::showStructure);
    private ChatProjectStructure attached;
    private final HBox footer = row();
    private final HBox editor = new HBox(18);
    private final ProjectReviewFiles files = new ProjectReviewFiles(this::choose, this::chooseChange, this::detach, status::setText);
    private final ProjectChanges git = new ProjectChanges();
    private ProjectChanges.Snapshot snapshot;
    private ChatProjectMaterials materials;
    private Thread reader;
    private long generation;
    private boolean closed;
    private boolean waiting;

    ProjectReviewPane(Path directory, ProjectChanges.Snapshot summary,
                      BiConsumer<Path, Consumer<List<Path>>> chooser,
                      ChatProjectAnalysis analysis, ProjectReviewHistory history, Runnable refresh, Runnable exit) {
        this.directory = directory;
        this.snapshot = summary;
        this.chooser = chooser;
        this.analysis = analysis;
        this.history = history;
        this.refresh = refresh;
        setId("review-page");
        getStyleClass().add("review-page");
        getStylesheets().add(ProjectReviewPane.class.getResource("/ui/project-review.css").toExternalForm());
        var heading = title("项目分析");
        heading.getStyleClass().add("review-heading");
        heading.setId("review-heading");
        heading.setMinWidth(Region.USE_PREF_SIZE);
        phase.setMinWidth(Region.USE_PREF_SIZE);
        phase.setId("review-phase");
        phase.getStyleClass().add("review-phase");
        var location = muted(directory.toString());
        location.setTooltip(new Tooltip(directory.toString()));
        location.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
        location.setPrefWidth(0);
        location.setGraphic(WorkbenchTheme.accent("read-only"));
        var back = action("back", "返回会话", exit);
        back.setTooltip(new Tooltip("返回会清空本轮材料并请求停止后续操作。本机操作记录保留。"));
        clear.getStyleClass().add("review-minor");
        var header = row(WorkbenchTheme.logo(), heading, phase, grow(location), clear, back);
        header.getStyleClass().add("workbench-toolbar");
        header.setSpacing(14);
        setTop(header);
        status.setId("review-status");
        status.setWrapText(true);
        var bottom = row(grow(status), footer);
        bottom.getStyleClass().add("review-footer");
        setBottom(bottom);
        check.setGraphic(WorkbenchTheme.glyph("changes"));
        check.setTooltip(new Tooltip("核对材料后，请可露定位问题并列出检查方法"));
        suggest.setTooltip(new Tooltip("核对材料后，请可露提出修改和关联测试。写入需另行确认。"));
        primary(check);

        var clearError = action("remove-error", "清空报错", () -> error.setText(""));
        clearError.disableProperty().bind(error.textProperty().isEmpty());
        clearError.getStyleClass().add("review-minor");
        var aside = new VBox(9, files.listing, row(title("报错"), muted("选填"), spacer(), clearError), error);
        aside.getStyleClass().add("review-aside");
        aside.prefWidthProperty().bind(javafx.beans.binding.Bindings.max(288,
                javafx.beans.binding.Bindings.min(widthProperty().multiply(.30), 365)));
        aside.setMinWidth(272);
        VBox.setVgrow(files.listing, Priority.ALWAYS);
        error.setPrefRowCount(5);
        var body = new VBox(10, files.inspector, title("问题或修改目标"), question);
        body.setMinWidth(0);
        VBox.setVgrow(files.inspector, Priority.ALWAYS);
        HBox.setHgrow(body, Priority.ALWAYS);
        editor.getChildren().addAll(aside, body);
        editor.getStyleClass().add("review-body");
        setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ESCAPE) {
                if (running != null) requestStop();
                else if (pending != null) dismiss(pending);
                else if (waiting) stop();
                else if (reader != null && materials != null) {
                    ++generation;
                    reader.interrupt();
                    reader = null;
                    edit("已停止读取，原有材料保留。");
                } else if (getCenter() != editor) edit(LOCAL_NOTE);
                else exit.run();
                event.consume();
            }
        });
    }

    void start() {
        edit("正在核对项目目录…");
        load(() -> new ChatProjectMaterials(directory), ready -> {
            materials = ready;
            status.setText(LOCAL_NOTE);
            busy(false);
        });
    }

    private void busy(boolean value) {
        if (getCenter() instanceof ProjectReviewChanges || getCenter() instanceof ProjectReviewProposal
                || getCenter() instanceof ProjectReviewResults) getCenter().setDisable(value);
        footer.setDisable(value);
        editor.setDisable(value || materials == null);
        check.setDisable(value || materials == null);
        suggest.setDisable(value || materials == null);
        clear.setDisable(value || materials == null);
    }

    private <T> void load(Callable<T> read, Consumer<T> then) {
        busy(true);
        long ticket = ++generation;
        reader = Thread.startVirtualThread(() -> {
            try {
                T value = read.call();
                Platform.runLater(() -> {
                    if (closed || ticket != generation) {
                        if (value instanceof Checked checked) checked.plan().close();
                        return;
                    }
                    reader = null;
                    busy(false);
                    then.accept(value);
                });
            } catch (Exception failure) {
                Platform.runLater(() -> {
                    if (closed || ticket != generation) return;
                    reader = null;
                    busy(false);
                    status.setText(failure instanceof IOException && !(failure instanceof java.nio.file.FileSystemException)
                            ? failure.getMessage() : "无法读取，检查目录和权限后重新选择。");
                });
            }
        });
    }

    private void choose() {
        if (closed || materials == null || reader != null) return;
        busy(true);
        long ticket = ++generation;
        chooser.accept(directory, paths -> {
            if (closed || ticket != generation) return;
            busy(false);
            if (paths.isEmpty()) return;
            if (paths.size() + files.size() > ChatProjectMaterials.MAX_FILES) {
                status.setText("每轮最多选择 " + ChatProjectMaterials.MAX_FILES + " 份材料。");
                return;
            }
            status.setText("正在本机检查所选文件…");
            var project = materials;
            load(() -> {
                var selected = new ArrayList<Source>();
                for (var path : paths) selected.add(project.select(path));
                return selected;
            }, files::add);
        });
    }

    private void chooseChange() {
        if (closed || materials == null || reader != null) return;
        if (files.size() >= ChatProjectMaterials.MAX_FILES) {
            status.setText("已达材料上限，请先移除一份材料。");
            return;
        }
        var project = materials;
        var original = snapshot;
        status.setText("正在本机核对改动清单…");
        record Choices(ProjectChanges.Snapshot summary, List<ProjectChanges.Candidate> entries) { }
        load(() -> {
            var summary = original == null ? git.read(directory) : original;
            return new Choices(summary, ProjectChanges.candidates(summary, project));
        }, choices -> {
            snapshot = choices.summary();
            var picker = new ProjectReviewChanges(choices.entries(), () -> {
                snapshot = null;
                chooseChange();
            }, entry -> {
                status.setText("正在本机检查" + entry.change().version().label + "差异…");
                load(() -> project.selectPatch(entry.change(), git::patch), source -> {
                    edit(LOCAL_NOTE);
                    files.add(List.of(source));
                });
            });
            setCenter(picker);
            phase.setText("选择差异");
            primary(picker.add);
            footer.getChildren().setAll(action("cancel-diff", "返回材料", () -> edit(LOCAL_NOTE)), picker.add);
            status.setText(snapshot.repository()
                    ? "仅列出当前目录内的普通文本改动。未跟踪文件可返回后单独选择。"
                    : "这里没有 Git 仓库。返回后可直接选择文件。");
        });
    }

    private void detach() {
        attached = null;
        structure.setText("查看结构");
        structure.getStyleClass().remove("review-attached");
    }

    private void showStructure() {
        if (closed || materials == null || reader != null || waiting || getCenter() != editor) return;
        var project = materials;
        List<Source> selection;
        try { selection = files.selections(); }
        catch (IOException invalid) { status.setText(invalid.getMessage()); return; }
        status.setText("正在整理本轮材料…");
        load(() -> project.structure(selection), report -> {
            setCenter(new ProjectReviewStructure(report));
            phase.setText("材料结构");
            status.setText(attached == null
                    ? "当前仅本机查看。附上摘要后，仍需核对并确认发送。"
                    : "本轮已附上摘要。增删材料或调整行范围会自动移除摘要。");
            var back = action("structure-back", "返回材料", () -> edit(LOCAL_NOTE));
            var toggle = action("attach", attached == null ? "附上结构摘要" : "移除结构摘要", () -> {
                if (attached != null) {
                    detach();
                    edit("本轮已移除结构摘要，原有材料保留。");
                } else {
                    attached = report;
                    structure.setText("已附结构 · 调整");
                    structure.getStyleClass().add("review-attached");
                    edit("已附上结构摘要。增删材料或调整行范围会自动移除摘要。");
                }
            });
            if (attached == null) primary(toggle);
            footer.getChildren().setAll(back, toggle);
        });
    }

    private void edit(String note) {
        discardPlan();
        setCenter(editor);
        footer.getChildren().setAll(action("history", "操作记录", () -> showHistory(0)), structure, suggest, check);
        phase.setText("本机预览");
        status.setText(note);
        busy(false);
    }

    private void preview(boolean proposal) {
        if (closed || materials == null || waiting || getCenter() != editor) return;
        Review review;
        try {
            review = proposal
                    ? materials.previewProposal(files.selections(), error.getText(), question.getText(), attached)
                    : materials.preview(files.selections(), error.getText(), question.getText(), attached);
        }
        catch (IOException invalid) { status.setText(invalid.getMessage()); return; }

        var summary = title(proposal ? "请求修改建议" : "请求项目分析");
        var size = muted(review.sources().size() + " 份材料  ·  合计 " + bytes(review.size()));
        var outgoing = codeArea("payload");
        outgoing.setAccessibleText("将发送的完整用户材料");
        outgoing.setText(review.payload());
        outgoing.positionCaret(0);
        VBox.setVgrow(outgoing, Priority.ALWAYS);
        var actions = row();
        var preview = new VBox(12, row(summary, size, spacer(), actions), outgoing);
        preview.getStyleClass().add("review-body");
        setCenter(preview);
        phase.setText("等待确认");
        status.setText(proposal
                ? "请先检查隐私。只向当前模型发送上方材料。生成建议不写文件，写入需另行确认。"
                : "请检查凭据和私人信息。仅向当前模型发送上方材料，不带入会话或记忆。");
        // Keep the confirmation away from the previous button's hit area, even on double click.
        var send = action("send", "确认发送", () -> {
            actions.getChildren().clear();
            confirm(review, preview);
        });
        send.setGraphic(WorkbenchTheme.glyph("send"));
        primary(send);
        footer.getChildren().clear();
        actions.getChildren().setAll(revise(), send);
        outgoing.requestFocus();
    }

    private Button revise() { return action("edit", "调整材料", () -> edit(LOCAL_NOTE)); }

    private void confirm(Review review, Node preview) {
        if (closed || waiting || getCenter() != preview) return;
        long ticket = ++generation;
        waiting = true;
        clear.setDisable(true);
        phase.setText(review.isProposal() ? "整理建议" : "分析中");
        status.setText("正在复核本轮材料。停止后不会自动重试。");
        footer.getChildren().setAll(action("stop", "停止分析", this::stop));
        java.util.concurrent.CompletableFuture<Runnable> result = review.isProposal()
                ? analysis.propose(review).thenApply(proposal -> () -> showProposal(proposal))
                : analysis.confirm(review).thenApply(answer -> () -> display(review, answer));
        result.whenComplete((show, failure) -> Platform.runLater(() -> {
            if (closed || ticket != generation) return;
            waiting = false;
            clear.setDisable(false);
            if (failure != null) edit(ChatProjectAnalysis.explain(failure));
            else show.run();
        }));
    }

    private void stop() {
        ++generation;
        analysis.cancel();
        waiting = false;
        edit("已停止。已经发出的材料无法撤回，再次分析需重新确认。");
    }

    private void showProposal(ChatProjectProposal proposal) {
        phase.setText("修改建议");
        boolean empty = proposal.files().isEmpty();
        var preview = new Button("核对写入");
        preview.setId("review-prepare");
        preview.getStyleClass().add("workbench-action");
        preview.setMinWidth(Region.USE_PREF_SIZE);
        preview.setDisable(true);
        primary(preview);
        var changes = new ProjectReviewProposal(proposal, count -> {
            preview.setDisable(count == 0);
            preview.setText(count == 0 ? "核对写入" : "核对写入 " + count + " 份");
        });
        preview.setOnAction(event -> {
            if (getCenter() != changes) return;
            var ids = changes.selectedFiles();
            preparePlan(() -> ChatProjectEdits.prepare(proposal, ids), 0);
        });
        setCenter(changes);
        status.setText(empty ? "本次没有可预览的修改。可返回调整问题或材料。"
                : "建议来自模型。勾选后可核对写入范围，尚未修改文件或运行测试。");
        footer.getChildren().setAll(action("discard", empty ? "调整材料" : "放弃建议",
                () -> edit("材料已保留，再次发送需重新确认。")));
        if (!empty) footer.getChildren().add(preview);
    }

    private void showHistory(int focus) {
        if (closed || materials == null || running != null || reader != null) return;
        if (history.busy()) {
            status.setText("上一批操作正在收尾，完成后可查阅记录。");
            return;
        }
        var entries = history.records(materials);
        var results = new ProjectReviewResults(entries, focus, (entry, ids) ->
                preparePlan(() -> entry.receipt().prepareUndo(ids), entry.number()));
        setCenter(results);
        phase.setText("操作记录");
        status.setText("工作台只在本机内存中保留最近 " + ProjectReviewHistory.LIMIT + " 次操作，退出后不可撤销。");
        footer.getChildren().setAll(action("history-back", "返回材料", () -> edit(LOCAL_NOTE)));
        if (!entries.isEmpty()) footer.getChildren().add(action("forget", "清除本项目记录", () -> {
            if (getCenter() == results) confirmForget();
        }));
    }

    private void confirmForget() {
        var warning = new VBox(14);
        warning.getStyleClass().add("review-body");
        var back = action("keep-records", "保留记录", () -> showHistory(0));
        var remove = action("forget-confirm", "确认清除记录", () -> {
            if (getCenter() != warning || closed) return;
            if (history.clear(materials)) showHistory(0);
            else status.setText("请等当前操作结束后再清除。");
        });
        warning.getChildren().addAll(title("清除本项目的操作记录？"), paragraph(materials.project().toString()),
                paragraph("将一并清除这个项目的撤销副本，之后无法通过可露恢复。磁盘上的项目文件保持原样。"),
                row(back, remove));
        setCenter(warning);
        phase.setText("清除记录");
        status.setText("其他项目的记录会保留。");
        footer.getChildren().clear();
        back.requestFocus();
    }

    private record Checked(Plan plan, List<Integer> changed) { }

    private void preparePlan(Callable<Plan> prepare, int undoOf) {
        if (closed || reader != null || waiting || running != null || pending != null) return;
        if (history.busy()) {
            status.setText("上一批操作正在收尾，请稍后再核对。");
            return;
        }
        status.setText("正在本机复核所选文件…");
        load(() -> {
            Plan plan = prepare.call();
            return new Checked(plan, plan.changedSources());
        }, checked -> showConfirmation(checked, undoOf));
    }

    private void showConfirmation(Checked checked, int undoOf) {
        Node previous = getCenter();
        var previousActions = List.copyOf(footer.getChildren());
        String previousPhase = phase.getText();
        Plan plan = checked.plan();
        pending = plan;
        returnFromPlan = () -> {
            setCenter(previous);
            footer.getChildren().setAll(previousActions);
            phase.setText(previousPhase);
            status.setText("已放弃本次确认。可以调整选择，文件保持原样。");
        };
        var page = new ProjectReviewExecution(plan, checked.changed(), () -> dismiss(plan), () -> {
            if (checked.changed().isEmpty()) execute(plan, undoOf);
        });
        setCenter(page);
        footer.getChildren().clear();
        phase.setText(plan.undo() ? "确认撤销" : "确认写入");
        status.setText(checked.changed().isEmpty()
                ? "仅操作受信的本机项目。请暂停其他写入。中途停止不会恢复已完成的文件。"
                : "返回后可排除有变化的文件。若要调整建议，请重新选择材料。");
    }

    private void dismiss(Plan plan) {
        if (pending != plan || closed) return;
        var back = returnFromPlan;
        discardPlan();
        back.run();
    }

    private void discardPlan() {
        if (pending != null) pending.close();
        pending = null;
        returnFromPlan = null;
    }

    private void requestStop() {
        if (running == null) return;
        running.set(true);
        status.setText("已请求停止，正在核对已完成的操作…");
        footer.setDisable(true);
    }

    private void execute(Plan plan, int undoOf) {
        if (closed || pending != plan || running != null) return;
        pending = null;
        returnFromPlan = null;
        long ticket = ++generation;
        running = new AtomicBoolean();
        clear.setDisable(true);
        getCenter().setDisable(true);
        phase.setText(plan.undo() ? "撤销中" : "写入中");
        status.setText("正在复核整批文件…");
        footer.getChildren().setAll(action("stop-execution", "停止后续", this::requestStop));
        history.start(materials, plan, undoOf, running, source -> Platform.runLater(() -> {
            if (!closed && generation == ticket && running != null && !running.get())
                status.setText("正在处理第 " + source + " 份材料…");
        })).whenComplete((entry, error) -> Platform.runLater(() -> {
            var invalidated = new java.util.HashSet<String>();
            if (entry != null) for (var outcome : entry.receipt().outcomes()) {
                switch (outcome.state()) {
                    case WRITTEN, UNDONE, CONFLICT, UNVERIFIED -> invalidated.add(outcome.name());
                    default -> { }
                }
            }
            if (!invalidated.isEmpty()) refresh.run();
            if (closed || generation != ticket) return;
            running = null;
            busy(false);
            if (error != null) {
                edit("这次操作没有可核对的结果。请检查实际文件，再重新选择。");
                return;
            }
            if (!invalidated.isEmpty()) {
                snapshot = null;
                files.invalidate(invalidated);
            }
            showHistory(entry.number());
        }));
    }

    private void display(Review review, Answer answer) {
        phase.setText("分析结果");
        var sourceName = title("");
        sourceName.setId("review-location");
        sourceName.setPrefWidth(0);
        var code = codeArea("evidence");
        code.setAccessibleText("确认时的材料快照");
        var source = new VBox(10, row(grow(sourceName), muted("发送时的快照")), code);
        source.setMinWidth(0);
        VBox.setVgrow(code, Priority.ALWAYS);
        HBox.setHgrow(source, Priority.ALWAYS);
        var output = new VBox(10);
        output.getStyleClass().add("review-results");
        output.getChildren().add(title("从材料看到的现象"));
        int index = 0;
        for (Observation point : answer.observations()) {
            Source file = review.sources().get(point.source() - 1);
            var ref = action("ref-" + (++index), file.reference(point.line()),
                    () -> locate(file, point.line(), code, sourceName));
            ref.setGraphic(WorkbenchTheme.glyph("file"));
            ref.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
            ref.setTooltip(new Tooltip(ref.getText()));
            ref.setMinWidth(0);
            ref.setMaxWidth(Double.MAX_VALUE);
            ref.getStyleClass().add("review-ref");
            output.getChildren().addAll(ref, paragraph(point.text()));
        }
        output.getChildren().add(title("待验证的判断"));
        if (answer.hypotheses().isEmpty()) output.getChildren().add(muted("暂无进一步判断。"));
        for (String reason : answer.hypotheses()) output.getChildren().add(paragraph(reason));
        output.getChildren().add(title("下一步检查"));
        int order = 0;
        for (String item : answer.checks()) output.getChildren().add(paragraph(++order + "．" + item));
        var scroll = new ScrollPane(output);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.prefWidthProperty().bind(widthProperty().multiply(.41));
        scroll.setMinWidth(324);
        scroll.getStyleClass().add("review-scroll");
        var result = new HBox(16, scroll, source);
        result.getStyleClass().add("review-body");
        setCenter(result);
        var first = answer.observations().getFirst();
        locate(review.sources().get(first.source() - 1), first.line(), code, sourceName);
        status.setText("点击文件行查看原文。判断仍需核对，本轮没有改动文件。");
        footer.getChildren().setAll(revise());
    }

    private static void locate(Source file, int line, TextArea code, Label title) {
        title.setText(file.reference(line));
        title.setTooltip(new Tooltip(title.getText()));
        title.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
        String numbered = file.numbered();
        code.setText(numbered);
        int start = 0;
        for (int i = file.first(); i < line; i++) start = numbered.indexOf('\n', start) + 1;
        int end = numbered.indexOf('\n', start);
        code.requestFocus();
        code.selectRange(start, end < 0 ? numbered.length() : end);
    }

    private void clear() {
        if (closed || running != null || reader != null) return;
        ++generation;
        analysis.cancel();
        waiting = false;
        files.clear();
        error.setText("");
        question.setText("");
        edit(LOCAL_NOTE);
    }

    @Override public void close() {
        closed = true;
        if (running != null) running.set(true);
        discardPlan();
        ++generation;
        if (reader != null) reader.interrupt();
        git.close();
        snapshot = null;
        analysis.close();
        files.clear();
        question.setText("");
        error.setText("");
        materials = null;
        footer.getChildren().clear();
        setCenter(null);
    }

    static String describe(Source file) {
        return "第 " + file.first() + "–" + file.last() + " 行  ·  " + bytes(file.size());
    }
    private static String bytes(int bytes) {
        return bytes < 1024 ? bytes + " B" : String.format(Locale.ROOT, "%.1f KiB", bytes / 1024.0);
    }

    static Button action(String id, String text, Runnable task) {
        var button = new Button(text);
        button.setId("review-" + id);
        button.setMnemonicParsing(false);
        button.getStyleClass().add("workbench-action");
        button.setMinWidth(Region.USE_PREF_SIZE);
        button.setOnAction(event -> task.run());
        return button;
    }

    static void primary(Button button) {
        button.getStyleClass().add("review-primary");
        ChatStyles.chamfer(button, 8);
    }

    static Label title(String text) {
        var label = new Label(text);
        label.getStyleClass().add("review-title");
        return label;
    }

    static Label muted(String text) {
        var label = new Label(text);
        label.getStyleClass().add("review-muted");
        return label;
    }

    static Label paragraph(String text) {
        var label = new Label(text);
        label.setWrapText(true);
        label.setMaxWidth(Double.MAX_VALUE);
        label.getStyleClass().add("review-paragraph");
        return label;
    }

    static HBox row(Node... nodes) {
        var row = new HBox(8, nodes);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    static Region spacer() { return grow(new Region()); }

    static <T extends Region> T grow(T node) {
        node.setMinWidth(0);
        node.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(node, Priority.ALWAYS);
        return node;
    }

    private static TextArea input(String name, String hint) {
        var area = new TextArea();
        area.setId("review-" + name);
        area.setAccessibleText(hint);
        area.setPromptText(hint);
        area.setWrapText(true);
        area.setPrefRowCount(3);
        area.setMinHeight(58);
        return area;
    }

    static TextArea codeArea(String id) {
        var area = input(id, "");
        area.setEditable(false);
        area.setWrapText(false);
        area.getStyleClass().add("review-code");
        return area;
    }
}
