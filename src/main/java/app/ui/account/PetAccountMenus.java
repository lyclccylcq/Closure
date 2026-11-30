package app.ui.account;

import app.billing.BalanceService;
import app.character.CharacterActivityListener;
import app.service.ChatSpeechController;
import javax.swing.*;
import java.awt.Component;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Shared account controller with desktop menus and independent workbench settings. */
public final class PetAccountMenus implements AutoCloseable {
    private final JFrame owner;
    private final Supplier<BalanceService> connections;
    private final Supplier<ChatSpeechController> speech;
    private final CharacterActivityListener activity;
    private final Consumer<String> bubble, errorBubble;
    private final Runnable afterSpeech;
    private final java.util.List<AbstractButton> queryItems = new java.util.ArrayList<>();
    private final java.util.List<AbstractButton> workbenchButtons = new java.util.ArrayList<>();
    private AccountManagerWindow workbenchSettings;
    private boolean workbenchFunds;
    private boolean busy;
    private final JMenuItem management = new JMenuItem("账户管理…");
    private final JMenu queries = new JMenu("账户查询");
    private final JMenuItem costs = new JMenuItem("今日消耗"), balance = new JMenuItem("查询余额"), sync = new JMenuItem("同步余额…");
    private BalanceService connection;
    private AccountQueries controller;
    private AccountManagerWindow manager;
    private BalanceSyncWindow funds;
    private boolean closed;

    public PetAccountMenus(JFrame owner, Supplier<BalanceService> connections, Supplier<ChatSpeechController> speech,
                           CharacterActivityListener activity, Consumer<String> bubble) {
        this(owner, connections, speech, activity, bubble, () -> {});
    }
    public PetAccountMenus(JFrame owner, Supplier<BalanceService> connections, Supplier<ChatSpeechController> speech,
                           CharacterActivityListener activity, Consumer<String> bubble, Runnable afterSpeech) {
        this(owner, connections, speech, activity, bubble, afterSpeech, bubble);
    }
    public PetAccountMenus(JFrame owner, Supplier<BalanceService> connections, Supplier<ChatSpeechController> speech,
                           CharacterActivityListener activity, Consumer<String> bubble, Runnable afterSpeech,
                           Consumer<String> errorBubble) {
        this.owner = owner; this.connections = connections; this.speech = speech; this.activity = activity; this.bubble = bubble;
        this.errorBubble = errorBubble;
        this.afterSpeech = afterSpeech; queryItems.addAll(java.util.List.of(costs, balance, sync));
        management.setName("account-management"); queries.setName("account-queries");
        costs.setName("account-costs"); balance.setName("account-balance"); sync.setName("account-sync");
        queries.add(costs); queries.add(balance); queries.addSeparator(); queries.add(sync);
        management.addActionListener(event -> openManager()); costs.addActionListener(event -> controller().costs());
        balance.addActionListener(event -> controller().balance()); sync.addActionListener(event -> openSync());
    }
    public JMenuItem managementItem() { return management; }
    public JMenu queryMenu() { return queries; }
    private AccountQueries controller() {
        if (closed) throw new IllegalStateException("Account tools closed");
        if (controller == null) {
            connection = connections.get();
            controller = new AccountQueries(connection, speech, activity, bubble, busy -> {
                this.busy = busy;
                for (AbstractButton item : queryItems) item.setEnabled(!busy);
            }, afterSpeech, errorBubble);
        }
        return controller;
    }
    public java.util.concurrent.CompletableFuture<app.billing.BalanceReport> overview() { return controller().overview(); }
    public void cancel(java.util.concurrent.CompletableFuture<app.billing.BalanceReport> request) {
        if (controller != null && request != null) controller.cancel(request);
    }
    public void openWorkbenchSettings(Component near,
            Consumer<Supplier<java.util.concurrent.CompletableFuture<app.billing.BalanceReport>>> query) {
        AccountQueries.requireEdt(); controller();
        if (workbenchSettings == null || !workbenchSettings.isDisplayable()) {
            closeWorkbenchSettings();
            workbenchSettings = new AccountManagerWindow(near, connection, controller::cancel, window -> {
                window.addRow(window.label("查询与余额同步"));
                JButton overview = window.button("汇报消耗与余额", "account-overview");
                JButton daily = window.button("今日消耗", "account-costs");
                JButton remaining = window.button("查询余额", "account-balance");
                JButton calibrate = window.button("同步余额…", "account-sync");
                overview.addActionListener(event -> query.accept(this::overview));
                daily.addActionListener(event -> query.accept(controller()::costs));
                remaining.addActionListener(event -> query.accept(controller()::balance));
                calibrate.addActionListener(event -> openSync(workbenchSettings, true));
                workbenchButtons.addAll(java.util.List.of(overview, daily, remaining, calibrate));
                queryItems.addAll(workbenchButtons);
                for (AbstractButton item : workbenchButtons) item.setEnabled(!busy);
                window.addRow(window.actions(overview));
                window.addRow(window.actions(daily, remaining, calibrate));
            });
        }
        workbenchSettings.setVisible(true); workbenchSettings.toFront();
    }
    public void closeWorkbenchSettings() {
        AccountQueries.requireEdt();
        queryItems.removeAll(workbenchButtons); workbenchButtons.clear();
        if (workbenchSettings != null) { workbenchSettings.dispose(); workbenchSettings = null; }
        if (workbenchFunds && funds != null) { funds.dispose(); funds = null; }
        workbenchFunds = false;
    }

    private void openManager() {
        controller();
        if (manager == null || !manager.isDisplayable()) manager = new AccountManagerWindow(owner, connection, controller::cancel);
        manager.setVisible(true); manager.toFront();
    }
    private void openSync() { openSync(owner, false); }
    private void openSync(Component near, boolean fromWorkbench) {
        if (funds == null || !funds.isDisplayable()) funds = new BalanceSyncWindow(near, controller());
        workbenchFunds = fromWorkbench;
        funds.setVisible(true); funds.toFront();
    }
    @Override public void close() {
        AccountQueries.requireEdt(); if (closed) return; closed = true;
        closeWorkbenchSettings();
        if (manager != null) manager.dispose(); if (funds != null) funds.dispose();
        if (controller != null) controller.close();
    }
}
