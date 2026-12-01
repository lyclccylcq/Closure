package app.ui.account;

import app.billing.AdminKeyState;
import app.billing.BalanceException;
import app.billing.BalanceService;
import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.Component;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;

/** The saved mask is painted only; it never becomes password input or exposes the stored secret. */
public final class AccountManagerWindow extends AccountDialog {
    private final BalanceService balances;
    private final Runnable beforeChange;
    private boolean masked;
    private final JPasswordField input = new JPasswordField() {
        @Override protected void paintComponent(java.awt.Graphics graphics) {
            super.paintComponent(graphics);
            if (masked && getDocument().getLength() == 0) {
                var copy = graphics.create();
                try {
                    copy.setColor(getForeground()); copy.setFont(getFont());
                    var metrics = copy.getFontMetrics();
                    String mask = String.valueOf(getEchoChar()).repeat(8);
                    copy.drawString(mask, getInsets().left, (getHeight() - metrics.getHeight()) / 2 + metrics.getAscent());
                } finally { copy.dispose(); }
            }
        }
    };
    private final JButton save = button("保存", "account-admin-save"), reset = button("重置", "account-admin-clear");
    private CompletableFuture<?> pending;
    private long epoch;
    private boolean closed, saving;

    public AccountManagerWindow(Component near, BalanceService balances, Runnable beforeChange) { this(near, balances, beforeChange, null); }
    AccountManagerWindow(Component near, BalanceService balances, Runnable beforeChange,
                         java.util.function.Consumer<AccountManagerWindow> tools) {
        super(tools == null ? "Closure · 账户管理" : "Closure · 设置／管理"); AccountQueries.requireEdt();
        if (tools != null) setName("workbench-settings-window");
        this.balances = balances; this.beforeChange = beforeChange;
        addRow(label("OpenAI Admin API key")); field(input, "account-admin-key"); input.setEchoChar('●'); addRow(input);
        addRow(label(balances.persistsOpenAiAdminKey() ? "保存到 macOS 钥匙串，重启后自动使用。" : "当前系统仅在本次运行中使用。"));
        addRow(label("已保存时显示掩码；输入新密钥后保存可更换。"));
        addRow(actions(save, reset)); addRow(status);
        input.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent event) { updateSave(); }
            public void removeUpdate(DocumentEvent event) { updateSave(); }
            public void changedUpdate(DocumentEvent event) { updateSave(); }
        });
        save.addActionListener(event -> change(false)); reset.addActionListener(event -> change(true)); input.addActionListener(event -> change(false));
        if (tools != null) tools.accept(this);
        updateSave(); finishLayout(near); refreshSavedState();
    }
    private void updateSave() {
        char[] value = input.getPassword();
        try { boolean typed = false; for (char symbol : value) if (!Character.isWhitespace(symbol)) { typed = true; break; } save.setEnabled(!saving && typed); }
        finally { Arrays.fill(value, '\0'); }
    }
    void refreshSavedState() {
        if (closed || saving) return;
        if (pending != null) pending.cancel(true);
        long ticket = ++epoch; status.setText("正在确认保存状态…");
        CompletableFuture<AdminKeyState> operation;
        try { operation = balances.openAiAdminKeyStateAsync(); }
        catch (RuntimeException error) { operation = CompletableFuture.failedFuture(error); }
        pending = operation;
        operation.whenComplete((state, error) -> SwingUtilities.invokeLater(() -> {
            if (closed || ticket != epoch) return;
            pending = null;
            AdminKeyState known = error != null || state == null ? AdminKeyState.UNKNOWN : state;
            present(known);
            status.setText(error != null ? failureMessage(error) : switch (known) {
                case SAVED -> "管理密钥已保存并隐藏，无需重新填写。";
                case SESSION -> "管理密钥已配置并隐藏，仅本次运行有效。";
                case MISSING -> "尚未配置管理密钥。";
                case UNKNOWN -> "暂时无法确认保存状态，请重新打开设置重试。";
            });
        }));
    }
    private void present(AdminKeyState state) {
        masked = state == AdminKeyState.SAVED || state == AdminKeyState.SESSION;
        input.putClientProperty("closure.adminKeyState", state); input.putClientProperty("closure.adminKeyMasked", masked);
        String description = masked ? "管理密钥已隐藏，输入新值可更换" : "输入 OpenAI Admin API key";
        input.getAccessibleContext().setAccessibleDescription(description); input.setToolTipText(description); input.repaint();
    }
    private void change(boolean remove) {
        if (closed || saving) return;
        char[] value = input.getPassword(); String key;
        try { key = new String(value); } finally { Arrays.fill(value, '\0'); }
        if (!remove && key.isBlank()) return;
        input.setText(""); if (pending != null) pending.cancel(true);
        long ticket = ++epoch; saving = true; input.setEnabled(false); reset.setEnabled(false); updateSave();
        present(AdminKeyState.UNKNOWN); beforeChange.run(); status.setText(remove ? "正在重置…" : "正在保存…");
        CompletableFuture<Void> operation;
        try { operation = remove ? balances.clearOpenAiAdminKeyAsync() : balances.configureOpenAiAdminKeyAsync(key); }
        catch (RuntimeException error) { operation = CompletableFuture.failedFuture(error); }
        pending = operation;
        operation.whenComplete((ignored, error) -> SwingUtilities.invokeLater(() -> {
            if (closed || ticket != epoch) return;
            pending = null; saving = false; input.setEnabled(true); reset.setEnabled(true); updateSave();
            if (error != null) status.setText(failureMessage(error)); else refreshSavedState();
        }));
    }
    private static String failureMessage(Throwable error) {
        Throwable cause = AccountQueries.unwrap(error);
        return cause instanceof BalanceException failure ? failure.getMessage() : AccountQueries.message(cause);
    }
    @Override public void dispose() { if (!closed) { closed = true; epoch++; input.setText(""); if (pending != null) pending.cancel(true); } super.dispose(); }
}
