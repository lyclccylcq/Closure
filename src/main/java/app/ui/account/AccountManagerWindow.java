package app.ui.account;

import app.billing.AdminKeyState;
import app.billing.BalanceService;
import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.Component;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;

/** Credential form with optional workbench tools; opening or saving never queries or speaks. */
public final class AccountManagerWindow extends AccountDialog {
    private final BalanceService balances;
    private final Runnable beforeChange;
    private String placeholder = "正在确认保存状态…";
    private final JPasswordField input = new JPasswordField() {
        @Override protected void paintComponent(java.awt.Graphics graphics) {
            super.paintComponent(graphics);
            if (getDocument().getLength() == 0) {
                var copy = graphics.create();
                try {
                    copy.setColor(new java.awt.Color(0xa79ab9)); copy.setFont(getFont());
                    var metrics = copy.getFontMetrics();
                    copy.drawString(placeholder, getInsets().left, (getHeight()-metrics.getHeight())/2+metrics.getAscent());
                } finally { copy.dispose(); }
            }
        }
    };
    private final JButton save = button("保存", "account-admin-save"), clear = button("清除密钥", "account-admin-clear"), refresh = button("刷新状态", "account-admin-refresh");
    private CompletableFuture<?> pending;
    private long epoch;
    private boolean closed, saving;

    public AccountManagerWindow(Component near, BalanceService balances, Runnable beforeChange) {
        this(near, balances, beforeChange, null);
    }
    AccountManagerWindow(Component near, BalanceService balances, Runnable beforeChange,
                         java.util.function.Consumer<AccountManagerWindow> tools) {
        super(tools == null ? "Closure · 账户管理" : "Closure · 设置／管理"); AccountQueries.requireEdt();
        if (tools != null) setName("workbench-settings-window");
        this.balances = balances; this.beforeChange = beforeChange;
        addRow(label("OpenAI Admin API key")); field(input, "account-admin-key"); addRow(input);
        addRow(label(balances.persistsOpenAiAdminKey() ? "保存到 macOS 钥匙串，之后查询时自动读取。" : "当前系统仅在本次运行中使用。"));
        addRow(label("已保存的密钥不回填；只在更换时输入。"));
        addRow(actions(save, clear, refresh)); addRow(status);
        input.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent event) { updateSave(); }
            public void removeUpdate(DocumentEvent event) { updateSave(); }
            public void changedUpdate(DocumentEvent event) { updateSave(); }
        });
        refresh.addActionListener(event -> refreshState());
        save.addActionListener(event -> change(false)); clear.addActionListener(event -> change(true));
        input.addActionListener(event -> change(false));
        if (tools != null) tools.accept(this);
        updateSave(); finishLayout(near); refreshState();
    }
    private void updateSave() {
        char[] value = input.getPassword();
        try {
            boolean hasText = false; for (char symbol : value) if (!Character.isWhitespace(symbol)) { hasText = true; break; }
            save.setEnabled(!saving && hasText);
        }
        finally { Arrays.fill(value, '\0'); }
    }
    private void refreshState() {
        if (closed || saving) return;
        if (pending != null) pending.cancel(true);
        long ticket = ++epoch;
        status.setText("正在确认保存状态…");
        input.putClientProperty("closure.adminKeyState", AdminKeyState.UNKNOWN); placeholder = "正在确认保存状态…"; input.repaint();
        CompletableFuture<AdminKeyState> operation;
        try { operation = balances.openAiAdminKeyStateAsync(); }
        catch (RuntimeException failure) { operation = CompletableFuture.failedFuture(failure); }
        pending = operation;
        operation.whenComplete((state, error) -> SwingUtilities.invokeLater(() -> {
            if (closed || ticket != epoch) return;
            pending = null;
            AdminKeyState known = state == null ? AdminKeyState.UNKNOWN : state;
            input.putClientProperty("closure.adminKeyState", error == null ? known : AdminKeyState.UNKNOWN);
            placeholder = error != null ? "暂时无法确认，请刷新状态" : switch (known) {
                case SAVED -> "已保存到钥匙串 · 留空不更改";
                case SESSION -> "仅本次运行已配置 · 可保存新密钥";
                case MISSING -> "输入 OpenAI Admin API key";
                case UNKNOWN -> "无法确认，请刷新状态";
            };
            input.getAccessibleContext().setAccessibleDescription(placeholder); input.setToolTipText(placeholder); input.repaint();
            if (error != null) status.setText(AccountQueries.message(AccountQueries.unwrap(error)));
            else status.setText(switch (known) {
                case SAVED -> "管理密钥已保存，留空不更改，无需重填。";
                case SESSION -> "当前运行已配置管理密钥。";
                case MISSING -> "尚未配置管理密钥。";
                case UNKNOWN -> "已保存的密钥不会回填输入框。";
            });
        }));
    }
    private void change(boolean remove) {
        if (closed || saving) return;
        char[] value = input.getPassword();
        String key;
        try { key = new String(value); } finally { Arrays.fill(value, '\0'); }
        if (!remove && key.isBlank()) return;
        input.setText("");
        if (pending != null) pending.cancel(true);
        long ticket = ++epoch; saving = true; input.setEnabled(false); clear.setEnabled(false); refresh.setEnabled(false); updateSave();
        placeholder = remove ? "正在清除…" : "正在保存…";
        input.putClientProperty("closure.adminKeyState", AdminKeyState.UNKNOWN); input.repaint();
        beforeChange.run(); status.setText(placeholder);
        CompletableFuture<Void> operation;
        try { operation = remove ? balances.clearOpenAiAdminKeyAsync() : balances.configureOpenAiAdminKeyAsync(key); }
        catch (RuntimeException failure) { operation = CompletableFuture.failedFuture(failure); }
        pending = operation;
        operation.whenComplete((ignored, error) -> SwingUtilities.invokeLater(() -> {
            if (closed || ticket != epoch) return;
            pending = null; saving = false; input.setEnabled(true); clear.setEnabled(true); refresh.setEnabled(true); updateSave();
            if (error != null) {
                placeholder = "保存未确认，请刷新状态"; input.repaint();
                status.setText(AccountQueries.message(AccountQueries.unwrap(error)));
            } else refreshState();
        }));
    }
    @Override public void dispose() {
        if (!closed) { closed = true; epoch++; input.setText(""); if (pending != null) pending.cancel(true); }
        super.dispose();
    }
}
