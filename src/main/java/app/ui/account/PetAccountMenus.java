package app.ui.account;

import app.billing.BalanceService;
import app.character.CharacterActivityListener;
import app.service.ChatSpeechController;
import javax.swing.*;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Independent, lazily created account tools shared by desktop and docked pet context menus. */
public final class PetAccountMenus implements AutoCloseable {
    private final JFrame owner;
    private final Supplier<BalanceService> connections;
    private final Supplier<ChatSpeechController> speech;
    private final CharacterActivityListener activity;
    private final Consumer<String> bubble, errorBubble;
    private final Runnable afterSpeech;
    private final java.util.List<JMenuItem> queryItems = new java.util.ArrayList<>();
    private JPopupMenu workbenchPopup;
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
                for (JMenuItem item : queryItems) item.setEnabled(!busy);
            }, afterSpeech, errorBubble);
        }
        return controller;
    }
    public java.util.concurrent.CompletableFuture<app.billing.BalanceReport> overview() { return controller().overview(); }
    public void cancel(java.util.concurrent.CompletableFuture<app.billing.BalanceReport> request) {
        if (controller != null && request != null) controller.cancel(request);
    }
    public JPopupMenu workbenchPopup(Consumer<Supplier<java.util.concurrent.CompletableFuture<app.billing.BalanceReport>>> query) {
        if (workbenchPopup == null) {
            workbenchPopup = new JPopupMenu(); workbenchPopup.setName("workbench-account-popup");
            JMenuItem overview = new JMenuItem("查询消耗与余额"); overview.setName("account-overview");
            JMenuItem daily = new JMenuItem("今日消耗"); daily.setName("account-costs");
            JMenuItem remaining = new JMenuItem("查询余额"); remaining.setName("account-balance");
            JMenuItem calibrate = new JMenuItem("同步余额…"); calibrate.setName("account-sync");
            JMenuItem manage = new JMenuItem("账户管理…"); manage.setName("account-management");
            overview.addActionListener(event -> query.accept(this::overview)); daily.addActionListener(event -> query.accept(controller()::costs));
            remaining.addActionListener(event -> query.accept(controller()::balance)); calibrate.addActionListener(event -> openSync());
            manage.addActionListener(event -> openManager());
            queryItems.addAll(java.util.List.of(overview, daily, remaining, calibrate));
            for (JMenuItem item : queryItems) item.setEnabled(!busy);
            workbenchPopup.add(overview); workbenchPopup.add(daily); workbenchPopup.add(remaining);
            workbenchPopup.addSeparator(); workbenchPopup.add(calibrate); workbenchPopup.add(manage);
            app.ui.pet.PetMenuTheme.apply(workbenchPopup);
        }
        return workbenchPopup;
    }

    private void openManager() {
        controller();
        if (manager == null || !manager.isDisplayable()) manager = new AccountManagerWindow(owner, connection, controller::cancel);
        manager.setVisible(true); manager.toFront();
    }
    private void openSync() {
        if (funds == null || !funds.isDisplayable()) funds = new BalanceSyncWindow(owner, controller());
        funds.setVisible(true); funds.toFront();
    }
    @Override public void close() {
        AccountQueries.requireEdt(); if (closed) return; closed = true;
        if (workbenchPopup != null) workbenchPopup.setVisible(false);
        if (manager != null) manager.dispose(); if (funds != null) funds.dispose();
        if (controller != null) controller.close();
    }
}
