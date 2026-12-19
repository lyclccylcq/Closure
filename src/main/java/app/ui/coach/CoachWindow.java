package app.ui.coach;

import app.chat.model.AssistantReply;
import app.coach.CoachBridge;
import app.coach.Hint;
import app.coach.HintSession;
import app.coach.Practice;
import app.service.ChatSpeechController;
import app.ui.UiFonts;
import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import static app.coach.Practice.Event.*;

/** A private scratchpad, intentionally separate from Lambda and its memory store. Swing EDT only. */
public final class CoachWindow extends JDialog {
    private static final Color BASE = new Color(0x151729), PANEL = new Color(0x21243a),
            TEXT = new Color(0xf0f4ff), DIM = new Color(0xb7bfdc), ACCENT = new Color(0x79e2ed);
    private final JFrame pet;
    private final Supplier<ChatSpeechController> voice;
    private final BooleanSupplier free;
    private final HintSession session;
    private final Path folder;
    private final Timer monitor = new Timer(500, e -> poll(now()));
    private final JWindow offer;
    private Hint.Material invitation;
    private final Timer focusTransfer;
    private final JLabel status = label("手动模式", ACCENT, 13);
    private final JLabel connection = label("仅限日常练习。连接后，在扩展里选择同步代码或只看状态。", DIM, 12);
    private final JLabel sourceInfo = label("粘贴相关片段　行号以这里为准", DIM, 13);
    private final JButton latest = button("latest", "使用网页原文", false, this::useLatest);
    private final JLabel topic = label("本次材料", TEXT, 15);
    private final JLabel progress = label("提示", ACCENT, 13);
    private final JTextArea goal = input("goal", 3);
    private final JTextArea code = input("snippet", 5);
    private final JTextArea hint = input("hint", 3);
    private final JRadioButton idea = option("idea", "找思路"), debug = option("debug", "找疏漏");
    private final JButton link = button("link", "连接浏览器", false, this::toggle);
    private final JButton submit = button("confirm", "确认发送并提示", true, this::confirm);
    private final JButton next = button("next", "再提示一步", false, this::next);
    private final JButton cancel = button("cancel", "停止", false, this::resetHint);
    private final JCheckBox aloud = new JCheckBox("播报询问和提示");
    private final JPanel snippet = column();
    private ChatSpeechController.SpeechSession speaker;
    private CoachBridge bridge;
    private Practice practice;
    private Hint card;
    private int level;
    private String slug = "";
    private String liveCode;
    private boolean sync, filling, modified, outdated;
    private long lastSeen, pageVisit;
    private boolean hidden, pending, manualOffer, modeChosen, automaticPaused;
    private Rectangle lastAnchor;

    public CoachWindow(JFrame pet, Supplier<ChatSpeechController> voice, BooleanSupplier free) {
        this(pet, voice, free, new HintSession(SwingUtilities::invokeLater),
                Path.of(System.getProperty("user.home"), ".closure-coach"));
    }

    CoachWindow(JFrame pet, Supplier<ChatSpeechController> voice, BooleanSupplier free,
                HintSession session, Path folder) {
        super(pet, "可露 · 力扣陪练", false, pet.getGraphicsConfiguration());
        this.pet = pet;
        this.voice = voice;
        this.free = free;
        this.session = session;
        this.folder = folder;
        setName("coach");
        status.setName("status");
        sourceInfo.setName("source-info");
        connection.setName("connection");
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        addWindowFocusListener(new WindowAdapter() {
            @Override public void windowLostFocus(WindowEvent event) {
                // Raise on demand, but don't pin the large preview over the editor.
                setAlwaysOnTop(false);
            }
        });
        offer = new JWindow(pet);
        // macOS orders a non-activating popup above ordinary frontmost app windows.
        offer.setType(Window.Type.POPUP);
        focusTransfer = new Timer(650, e -> {
            if (invitation != null && !manualOffer) hideOffer();
        });
        focusTransfer.setRepeats(false);
        offer.setName("coach-offer");
        offer.setFocusableWindowState(false);
        offer.setAutoRequestFocus(false);
        offer.setAlwaysOnTop(true);
        if (offer.getGraphicsConfiguration().getDevice()
                .isWindowTranslucencySupported(GraphicsDevice.WindowTranslucency.PERPIXEL_TRANSLUCENT)) {
            offer.setBackground(new Color(0, 0, 0, 0));
            offer.getRootPane().setOpaque(false);
        } else offer.setBackground(BASE);
        getRootPane().registerKeyboardAction(e -> hidePanel(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW);

        var choices = new ButtonGroup();
        choices.add(idea);
        choices.add(debug);
        idea.setSelected(true);
        idea.addActionListener(e -> {
            modeChosen = true;
            if (!sync) code.setText("");
            mode();
        });
        debug.addActionListener(e -> {
            modeChosen = true;
            mode();
        });
        aloud.setName("aloud");
        aloud.setForeground(DIM);
        aloud.setOpaque(false);
        aloud.setSelected(true);
        aloud.setFont(font(12));
        aloud.addActionListener(e -> { if (!aloud.isSelected()) stopVoice(); });
        hint.setEditable(false);
        hint.setForeground(TEXT);
        code.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
        code.setTabSize(4);
        var body = column();
        body.setBorder(BorderFactory.createEmptyBorder(12, 18, 14, 18));
        body.add(row(label("力扣陪练", TEXT, 20), Box.createHorizontalGlue(), aloud, link));
        body.add(row(status));
        body.add(row(connection));
        body.add(Box.createVerticalStrut(8));
        body.add(row(topic));
        body.add(row(idea, debug));
        body.add(row(label("目标、限制或自测现象", DIM, 13)));
        body.add(scroll(goal));
        snippet.add(row(sourceInfo, Box.createHorizontalGlue(), latest));
        latest.setVisible(false);
        snippet.add(scroll(code));
        snippet.setVisible(false);
        body.add(snippet);
        body.add(row(label("请先删除隐私和密钥。确认后将题目标识和上方材料发给模型。「找思路」不发代码。", DIM, 12)));
        body.add(row(submit, button("local", "本地提示", false, () -> {
            resetHint();
            if (practice != null) practice.dismiss(now(), false);
            present(new Hint.Material("", "", "", debug.isSelected()).general(), version());
        }), Box.createHorizontalGlue(), cancel));
        body.add(Box.createVerticalStrut(6));
        body.add(row(progress, Box.createHorizontalGlue(), next));
        body.add(scroll(hint));
        body.add(row(label("练习中单击可露，随时求助。关窗结束并清空材料。", DIM, 12),
                Box.createHorizontalGlue(), button("hide", "收起", false, this::hidePanel)));
        var viewport = new JScrollPane(body);
        viewport.setBorder(null);
        viewport.getVerticalScrollBar().setUnitIncrement(18);
        setContentPane(viewport);
        setSize(574, 704);
        var invalidate = new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { changed(e); }
            public void removeUpdate(DocumentEvent e) { changed(e); }
            public void changedUpdate(DocumentEvent e) { changed(e); }
            private void changed(DocumentEvent e) {
                if (filling) return;
                if (sync && e.getDocument() == code.getDocument()) {
                    modified = true;
                    if (!outdated) sourceInfo.setText("已修改预览 · 仅发送框内内容");
                    latest.setEnabled(liveCode != null);
                }
                resetHint();
            }
        };
        goal.getDocument().addDocumentListener(invalidate);
        code.getDocument().addDocumentListener(invalidate);
        resetHint();
    }

    public boolean practicing() { return practice != null && !hidden; }

    /** Keep the live preview and explicit requests. An old pause must never reappear after a meeting. */
    public void pauseAutomaticQuestions(boolean paused) {
        if (automaticPaused == paused) return;
        automaticPaused = paused;
        if (practice == null) return;
        if (paused && invitation != null && !manualOffer) {
            stopVoice();
            hideOffer();
        }
        practice.restartAutomaticClock(now());
        if (!pending && invitation == null) updateStatus(now());
    }

    /** The delayed single click may follow Chrome's BLUR, but not an edit or tab change. */
    public Runnable manualReviewAction() {
        Practice current = practice;
        long visit = pageVisit;
        return () -> {
            if (practice != current || visit != pageVisit || !practicing() || !fresh() || pending) return;
            if (invitation != null) {
                // Taking over an automatic question must not replay it or change its scope.
                focusTransfer.stop();
                manualOffer = true;
                return;
            }
            practice.dismiss(now(), false);
            ask(true, false, false);
        };
    }

    private boolean fresh() {
        if (now() - lastSeen <= 8_000) return true;
        poll(now());
        return false;
    }

    public void open() {
        if (invitation != null) {
            (invitation.debug() ? debug : idea).setSelected(true);
            practice.dismiss(now(), false);
            mode();
        } else if (offer.isVisible()) hideOffer();
        Rectangle area = CoachPlacement.workArea(pet);
        setMinimumSize(new Dimension(Math.min(540, area.width), Math.min(440, area.height)));
        if (!isShowing() || !area.contains(getBounds()) || getBounds().intersects(pet.getBounds())) {
            setBounds(CoachPlacement.beside(pet.getBounds(), area, getSize(), false));
        }
        setAlwaysOnTop(true);
        setVisible(true);
        toFront();
        requestFocus();
    }

    private void hidePanel() {
        resetHint();
        setVisible(false);
    }

    private void mode() {
        resetHint();
        snippet.setVisible(debug.isSelected());
        revalidate();
    }

    private void fill(String text) {
        filling = true;
        try {
            code.setText(text);
            code.setCaretPosition(0);
        } finally { filling = false; }
    }

    private void useLatest() {
        if (liveCode == null) return;
        modified = outdated = false;
        fill(liveCode);
        latest.setEnabled(false);
        sourceInfo.setText(liveCode.isBlank() ? "编辑器为空" :
                "已同步 " + liveCode.lines().count() + " 行 · 可在这里删改预览");
        resetHint();
    }

    private void snapshot(Practice.Signal signal) {
        liveCode = signal.code();
        if (signal.event() == SOURCE) {
            if (!modified) {
                useLatest();
                return;
            }
            // Never put removed material back into a user-edited preview on a timer.
            outdated = true;
            latest.setEnabled(true);
            sourceInfo.setText("网页有新版本 · 请重新载入并检查");
        } else {
            latest.setEnabled(false);
            if (!modified) fill("");
            outdated = modified;
            sourceInfo.setText(switch (signal.event()) {
                case TOO_LONG -> "超过 12000 字，未同步 · 可只找思路";
                case EDIT -> "正在同步网页代码…";
                case HIDDEN -> "已切到后台 · 已清空网页代码";
                default -> "读不到完整代码 · 请点一下题目编辑器";
            });
        }
        resetHint();
    }

    private void toggle() {
        if (bridge != null) {
            disconnect();
            return;
        }
        status.setText("正在打开本机连接…");
        link.setText("关闭连接");
        var connection = new CoachBridge[1];
        connection[0] = new CoachBridge(folder,
                event -> SwingUtilities.invokeLater(() -> {
                    if (bridge == connection[0]) onSignal(event, now());
                }),
                listening -> SwingUtilities.invokeLater(() -> {
                    if (bridge != connection[0]) return;
                    if (!listening) disconnect();
                    status.setText(listening ? "请在 Chrome 的普通练习页点击扩展，开启本题" :
                            "连接不可用，请检查其他实例。仍可手动求助");
                }));
        bridge = connection[0];
        bridge.start();
    }

    private void disconnect() {
        var old = bridge;
        bridge = null;
        if (old != null) old.close();
        link.setText("连接浏览器");
        clearProblem("手动模式");
    }

    void onSignal(Practice.Signal signal, long time) {
        var event = signal.event();
        if (event.opens()) {
            clearProblem("已连接");
            slug = signal.problem();
            topic.setText("当前题目  ·  " + slug);
            topic.setToolTipText(slug);
            practice = new Practice();
            sync = event == START_SYNC;
            connection.setText(sync ? "本题代码同步 · 只暂存在本机，确认后才交给模型" :
                    "只看练习状态 · 未开启代码同步");
            if (sync) {
                latest.setVisible(true);
                latest.setEnabled(false);
                sourceInfo.setText("请回到练习页，等待编辑器就绪…");
                debug.setSelected(true);
                mode();
            }
            monitor.start();
        }
        if (practice == null || !signal.problem().equals(slug)) return;
        lastSeen = time;
        if (event == TICK) {
            // Advance on browser heartbeats too, even if the desktop timer was coalesced.
            poll(time);
            return;
        }
        if (event.snapshot()) {
            if (sync && practice.active()) snapshot(signal);
            return;
        }
        practice.accept(event, time);
        if (practice.completed()) {
            clearProblem(event == ACCEPTED ? "提交通过，已清空本题" : "本题连接结束，已清空材料");
            return;
        }
        if (event == ACTIVE || event.opens()) {
            hidden = false;
            if (!pending) submit.setEnabled(canSend());
        }
        if (event == EDIT || event == RUN || event == SUBMIT || event == HIDDEN) pageVisit++;
        if (event == HIDDEN) hidden = true;
        if (sync && (event == EDIT || event == HIDDEN)) {
            if (event == HIDDEN) {
                goal.setText("");
                fill("");
            }
            snapshot(signal);
        } else if (event == EDIT || event == RUN || event == SUBMIT || event == HIDDEN) {
            resetHint();
            if (event == EDIT || event == HIDDEN) code.setText("");
            if (event == HIDDEN) goal.setText("");
        }
        if (invitation != null) {
            if (event == ACTIVE) {
                // A manual click can own the first transfer to the pet. Once back on
                // the page, leaving Chrome again should withdraw either kind of card.
                manualOffer = false;
                if (focusTransfer.isRunning()) hideOffer();
            } else if (event == BLUR && !(manualOffer && pet.isActive())) {
                manualOffer = false;
                stopVoice();
                focusTransfer.restart();
            }
        }
        updateStatus(time);
    }

    private void updateStatus(long time) {
        if (automaticPaused) {
            status.setText("免打扰中  ·  仍可单击可露主动询问");
            return;
        }
        String note = practice.pauseStatus(time);
        status.setText(practice.status() + (note.isEmpty() ? "" : "  ·  " + note));
    }

    void poll(long time) {
        if (practice == null) return;
        if (time - lastSeen > 8_000) {
            disconnect();
            status.setText("页面已失去响应，请重新连接");
            return;
        }
        if (offer.isVisible() && !pet.getBounds().equals(lastAnchor)) placeOffer();
        if (practice.active() && !offer.isVisible()) updateStatus(time);
        if (automaticPaused) return;
        boolean reading = practice.reading(), editor = practice.atEditor();
        if (practice.offer(time, !isFocused() && !pending && !offer.isVisible()
                && pet.isShowing() && free.getAsBoolean())) ask(false, reading, editor);
    }

    private void ask(boolean manual, boolean reading, boolean editor) {
        resetHint();
        if (isShowing()) setVisible(false);
        // The quick path never attaches the scratchpad's goal or manually pasted code.
        // With no edit, an automatic question must not silently include a starter template.
        String snippet = sync && liveCode != null && !outdated ? code.getText() : "";
        boolean check = !reading && (!modeChosen || debug.isSelected())
                && !snippet.isBlank() && snippet.length() <= Practice.MAX_CODE;
        var material = new Hint.Material(slug, "", check ? snippet : "", check);
        invitation = material;
        manualOffer = manual;
        String stage = editor ? "准备动笔" : reading ? "读题" : check ? "查疏漏" : "找思路";
        String question = check ? "博士，要不要一起查查疏漏？" : editor ? "博士，要不要一起想想第一步？"
                : reading ? "博士，要不要一起理一下题意？" : "博士，要不要一起理理思路？";
        String scope = check ? "向模型发送题目标识和 " + snippet.lines().count()
                + (modified ? " 行删改后的代码" : " 行代码") : "只向模型发送题目标识，不发代码";
        showOffer(CoachInvitation.ask(stage, question, slug, scope, check, () -> confirmInvitation(material),
                this::open, () -> dismiss(false), () -> dismiss(true)));
        status.setText(question);
        speak(question, version());
    }

    private void confirmInvitation(Hint.Material material) {
        if (material != invitation || !offer.isShowing() || pending || !practicing() || !fresh()) return;
        if (material.debug() && (outdated || liveCode == null || !material.snippet().equals(code.getText()))) {
            resetHint();
            return;
        }
        focusTransfer.stop();
        invitation = null;
        stopVoice();
        showOffer(CoachInvitation.waiting(!material.debug(), this::resetHint));
        request(material);
    }

    private void showOffer(CoachInvitation content) {
        offer.setContentPane(content);
        offer.pack();
        placeOffer();
        if (!offer.isVisible()) offer.setVisible(true);
    }

    private void placeOffer() {
        lastAnchor = pet.getBounds();
        offer.setBounds(CoachPlacement.beside(lastAnchor, CoachPlacement.workArea(pet),
                offer.getPreferredSize(), true));
    }

    private void dismiss(boolean mute) {
        if (practice != null) {
            if (mute) practice.dismiss(now(), true);
            else practice.defer(now());
            status.setText(mute ? "本题不再主动询问" : "陪练中  ·  先留时间给你");
        }
        resetHint();
    }

    private void hideOffer() {
        focusTransfer.stop();
        invitation = null;
        if (offer.isVisible()) {
            offer.setVisible(false);
            // Release callbacks, including the one containing this offer's frozen material.
            offer.setContentPane(new JPanel());
        }
    }

    private void clearProblem(String message) {
        monitor.stop();
        practice = null;
        slug = "";
        liveCode = null;
        sync = modified = outdated = modeChosen = false;
        latest.setVisible(false);
        sourceInfo.setText("粘贴相关片段　行号以这里为准");
        connection.setText(bridge == null ? "仅限日常练习。连接后，在扩展里选择同步代码或只看状态。" :
                "本机连接已开 · 请在扩展中重新选择练习题");
        hidden = false;
        hideOffer();
        goal.setText("");
        fill("");
        idea.setSelected(true);
        snippet.setVisible(false);
        topic.setText("本次材料");
        topic.setToolTipText(null);
        status.setText(message);
        resetHint();
    }

    private void confirm() {
        if (pending || !canSend()) return;
        resetHint();
        String detail = goal.getText().strip();
        String fragment = debug.isSelected() ? code.getText() : "";
        if (debug.isSelected() ? fragment.isBlank() : detail.isEmpty() && slug.isEmpty()) {
            hint.setText(debug.isSelected() ? (sync ? "还没有可用代码。请回到编辑器，或切到「找思路」。" :
                    "请先放入你想复查的代码片段。") : "用一句话告诉我题目想求什么。");
            return;
        }
        Hint.Material material;
        try { material = new Hint.Material(slug, detail, fragment, debug.isSelected()); }
        catch (IllegalArgumentException longText) {
            hint.setText("目标最多 2000 个字符，片段最多 12000 个字符。只保留相关部分就好。");
            return;
        }
        request(material);
    }

    private void request(Hint.Material material) {
        if (practice != null) practice.dismiss(now(), false);
        pending = true;
        submit.setEnabled(false);
        cancel.setEnabled(true);
        hint.setText("正在看这一步…");
        long expected = version();
        session.confirm(material, reply -> present(reply, expected));
    }

    private void present(Hint value, long expected) {
        pending = false;
        card = value;
        level = 1;
        submit.setEnabled(canSend());
        cancel.setEnabled(true);
        showLevel(expected);
    }

    private void next() {
        if (card != null && level < Hint.LEVELS) {
            level++;
            showLevel(version());
        }
    }

    private void showLevel(long expected) {
        String text = card.text(level);
        progress.setText((card.local() ? "通用提示 · 未分析代码" : "本题提示") + "    " + level + " / " + Hint.LEVELS);
        hint.setText(text);
        next.setEnabled(level < Hint.LEVELS);
        if (offer.isVisible()) {
            showOffer(CoachInvitation.hint(progress.getText(), text, level < Hint.LEVELS, this::next, this::resetHint));
        }
        if (offer.isShowing() || isShowing()) speak(text, expected);
    }

    private boolean canSend() {
        return !hidden && !(sync && debug.isSelected() && (outdated || code.getDocument().getLength() == 0));
    }

    private void resetHint() {
        hideOffer();
        session.cancel();
        pending = false;
        stopVoice();
        card = null;
        next.setEnabled(false);
        cancel.setEnabled(false);
        submit.setEnabled(canSend());
        progress.setText("提示");
        hint.setText("一次只看一条线索。需要更多时，再点「再提示一步」。");
    }

    private long version() {
        var controller = voice.get();
        return controller == null ? -1 : controller.speechRequestVersion();
    }

    private void speak(String text, long expected) {
        var controller = voice.get();
        if (controller == null || expected < 0 || !aloud.isSelected() || !controller.isAutoSpeakEnabled()) return;
        if (speaker == null) speaker = controller.createSession();
        speaker.speakIfUnchanged(new AssistantReply(text, text, null), expected);
    }

    private void stopVoice() { if (speaker != null) speaker.stop(); }

    @Override public void dispose() {
        disconnect();
        session.close();
        offer.dispose();
        super.dispose();
    }

    private static long now() { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime()); }
    private static Font font(int size) { return UiFonts.preferredSwingFont(Font.PLAIN, size); }

    private static JPanel column() {
        var box = new JPanel();
        box.setBackground(BASE);
        box.setLayout(new BoxLayout(box, BoxLayout.Y_AXIS));
        box.setAlignmentX(LEFT_ALIGNMENT);
        return box;
    }

    private static JPanel row(Component... items) {
        var bar = new JPanel();
        bar.setOpaque(false);
        bar.setLayout(new BoxLayout(bar, BoxLayout.X_AXIS));
        bar.setAlignmentX(LEFT_ALIGNMENT);
        bar.setBorder(BorderFactory.createEmptyBorder(4, 0, 4, 0));
        for (Component item : items) {
            if (bar.getComponentCount() > 0) bar.add(Box.createHorizontalStrut(8));
            bar.add(item);
        }
        bar.setMaximumSize(new Dimension(Integer.MAX_VALUE, bar.getPreferredSize().height));
        return bar;
    }

    private static JLabel label(String text, Color color, int size) {
        var label = new JLabel(text);
        label.setFont(font(size));
        label.setForeground(color);
        return label;
    }

    private static JTextArea input(String name, int rows) {
        var input = new JTextArea(rows, 1);
        input.setName(name);
        input.setFont(font(14));
        input.setWrapStyleWord(false);
        input.setLineWrap(true);
        input.setBackground(PANEL);
        input.setForeground(TEXT);
        input.setCaretColor(ACCENT);
        input.setBorder(BorderFactory.createEmptyBorder(6, 10, 6, 10));
        return input;
    }

    private static JScrollPane scroll(JTextArea text) {
        var scroll = new JScrollPane(text);
        scroll.setBorder(BorderFactory.createLineBorder(new Color(0x393d59)));
        scroll.setAlignmentX(LEFT_ALIGNMENT);
        scroll.setMaximumSize(new Dimension(Integer.MAX_VALUE, scroll.getPreferredSize().height + 6));
        return scroll;
    }

    private static JRadioButton option(String name, String text) {
        var option = new JRadioButton(text);
        option.setName(name);
        option.setOpaque(false);
        option.setForeground(TEXT);
        option.setFont(font(14));
        return option;
    }

    static JButton button(String name, String title, boolean primary, Runnable action) {
        var button = new JButton(title) {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                try {
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    var model = getModel();
                    Color surface = !isEnabled() ? PANEL : model.isPressed() ? getBackground().darker()
                            : model.isRollover() ? getBackground().brighter() : getBackground();
                    g.setColor(surface);
                    if (surface.getAlpha() == 0 && (model.isRollover() || model.isPressed())) {
                        g.setColor(new Color(255, 255, 255, model.isPressed() ? 38 : 20));
                    }
                    g.fillRoundRect(0, 0, getWidth(), getHeight(), 14, 14);
                    if (hasFocus()) {
                        g.setColor(primary ? BASE : ACCENT);
                        g.drawRoundRect(2, 2, getWidth() - 5, getHeight() - 5, 8, 8);
                    }
                } finally { g.dispose(); }
                super.paintComponent(graphics);
            }
        };
        button.setUI(new javax.swing.plaf.basic.BasicButtonUI());
        button.setName(name);
        button.setFont(font(13));
        button.setOpaque(false);
        button.setRolloverEnabled(true);
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        button.setContentAreaFilled(false);
        button.setBackground(primary ? ACCENT : new Color(0x333654));
        button.setForeground(primary ? BASE : TEXT);
        button.setBorder(BorderFactory.createEmptyBorder(6, 12, 6, 12));
        button.addActionListener(e -> action.run());
        return button;
    }
}
