package app.ui.account;

import app.billing.BalanceReport;
import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.Component;
import java.math.BigDecimal;
import java.util.concurrent.CompletableFuture;

/** Funding calibration only; account credentials live in a different window. */
public final class BalanceSyncWindow extends AccountDialog {
    private final AccountQueries queries;
    private final JTextField input = new JTextField();
    private final JButton sync = button("同步并播报", "account-funds-sync");
    private CompletableFuture<BalanceReport> pending;
    private boolean closed;

    public BalanceSyncWindow(Component near, AccountQueries queries) {
        super("Closure · 同步余额"); AccountQueries.requireEdt(); this.queries = queries;
        addRow(label("充值后官方账单中的当前余额（USD）")); field(input, "account-funds-input"); addRow(input);
        addRow(label("同步后根据新增消耗估算余额，官方统计可能延迟。"));
        addRow(actions(sync)); addRow(status);
        input.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { updateButton(); }
            public void removeUpdate(DocumentEvent e) { updateButton(); }
            public void changedUpdate(DocumentEvent e) { updateButton(); }
        });
        sync.addActionListener(event -> sync()); input.addActionListener(event -> sync());
        updateButton(); finishLayout(near);
    }
    private void updateButton() { sync.setEnabled(pending == null && !input.getText().isBlank()); }
    private void sync() {
        if (closed || pending != null || input.getText().isBlank()) return;
        BigDecimal amount;
        try {
            String text = input.getText().trim();
            if (text.length() > 32) throw new NumberFormatException();
            amount = new BigDecimal(text);
            if (amount.signum() < 0 || amount.scale() > 8 || amount.precision() > 20) throw new NumberFormatException();
        } catch (NumberFormatException invalid) { status.setText("请填写有效的当前美元余额（不能为负数）。"); return; }
        status.setText("正在同步…"); input.setEnabled(false); sync.setEnabled(false);
        pending = queries.sync(amount);
        pending.whenComplete((report, error) -> SwingUtilities.invokeLater(() -> {
            if (closed) return;
            pending = null; input.setEnabled(true);
            if (error == null) { input.setText(""); status.setText("余额已同步，可再次查询或点击可露汇报。"); }
            else status.setText(AccountQueries.message(AccountQueries.unwrap(error)));
            updateButton();
        }));
    }
    @Override public void dispose() {
        if (!closed) { closed = true; input.setText(""); if (pending != null) queries.cancel(pending); }
        super.dispose();
    }
}
