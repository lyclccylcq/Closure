package app.ui.account;

import app.billing.BalanceException;
import app.billing.BalanceReport;
import app.billing.BalanceService;
import app.character.CharacterActivityListener;
import app.character.ChatActivity;
import app.chat.model.AssistantReply;
import app.service.ChatSpeechController;
import app.ui.chat.WorkbenchWindow;
import app.voice.model.SpeechEmotion;
import javax.swing.SwingUtilities;
import java.math.BigDecimal;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** One pet owns the account connection and its speech. All state transitions run on the EDT. */
public final class AccountQueries implements AutoCloseable {
    private final BalanceService balances;
    private final Supplier<ChatSpeechController> speech;
    private final Consumer<String> bubble, errorBubble;
    private final Consumer<Boolean> busy;
    private static final int QUERY_TIMEOUT_MILLIS = 15_000;
    private final int timeoutMillis;
    private javax.swing.Timer timeout;
    private enum Part { COSTS, BALANCE, OVERVIEW }
    private final ChatActivity activity;
    private ChatSpeechController speaker;
    private ChatSpeechController.SpeechSession session;
    private CompletableFuture<BalanceReport> pending, result;
    private ChatActivity.Request thinking;
    private long epoch;
    private boolean closed;

    public AccountQueries(BalanceService balances, Supplier<ChatSpeechController> speech,
                          CharacterActivityListener listener, Consumer<String> bubble, Consumer<Boolean> busy) {
        this(balances, speech, listener, bubble, busy, bubble);
    }
    public AccountQueries(BalanceService balances, Supplier<ChatSpeechController> speech,
                          CharacterActivityListener listener, Consumer<String> bubble, Consumer<Boolean> busy,
                          Consumer<String> errorBubble) {
        this(balances, speech, listener, bubble, busy, errorBubble, QUERY_TIMEOUT_MILLIS);
    }
    AccountQueries(BalanceService balances, Supplier<ChatSpeechController> speech,
                   CharacterActivityListener listener, Consumer<String> bubble, Consumer<Boolean> busy,
                   Consumer<String> errorBubble, int timeoutMillis) {
        this.balances = balances; this.speech = speech; this.bubble = bubble; this.busy = busy;
        this.errorBubble = java.util.Objects.requireNonNull(errorBubble);
        if (timeoutMillis < 1) throw new IllegalArgumentException("Query timeout must be positive");
        this.timeoutMillis = timeoutMillis; activity = new ChatActivity(listener);
    }
    public CompletableFuture<BalanceReport> costs() { return request(Part.COSTS, null); }
    public CompletableFuture<BalanceReport> balance() { return request(Part.BALANCE, null); }
    public CompletableFuture<BalanceReport> sync(BigDecimal amount) { return request(Part.BALANCE, amount); }

    public CompletableFuture<BalanceReport> overview() { return request(Part.OVERVIEW, null); }

    private CompletableFuture<BalanceReport> request(Part part, BigDecimal calibration) {
        requireEdt();
        if (closed || pending != null) return CompletableFuture.failedFuture(new BalanceException("账户查询正在处理或已经关闭。"));
        ChatSpeechController current = speech.get();
        if (current != speaker) {
            if (session != null) session.stop();
            speaker = current; session = current == null ? null : current.createSession();
        }
        long speechVersion = speaker == null ? 0 : speaker.speechRequestVersion();
        long ticket = ++epoch;
        CompletableFuture<BalanceReport> completed = new CompletableFuture<>(); result = completed;
        busy.accept(true); thinking = activity.start();
        bubble.accept(calibration == null ? "博士，等我翻一下账本。" : "博士，我把采购费重新对一下。");
        try { pending = calibration == null ? balances.query() : balances.syncOpenAiBalance(calibration); }
        catch (RuntimeException error) { pending = CompletableFuture.failedFuture(error); }
        if (pending == null) pending = CompletableFuture.failedFuture(new BalanceException("账户查询没有返回结果。"));
        timeout = new javax.swing.Timer(timeoutMillis, event -> expire(ticket, completed, speechVersion));
        timeout.setRepeats(false); timeout.start();
        pending.whenComplete((report, error) -> SwingUtilities.invokeLater(() -> {
            if (closed || epoch != ticket) return;
            stopTimeout(); pending = null; result = null;
            if (thinking != null) { thinking.close(); thinking = null; }
            busy.accept(false);
            if (error != null || report == null) {
                Throwable cause = unwrap(error);
                if (speaker == null || speaker.speechRequestVersion() == speechVersion) errorBubble.accept(message(cause));
                completed.completeExceptionally(cause == null ? new BalanceException("账户查询没有返回结果。") : cause);
                return;
            }
            if (speaker == null || speaker.speechRequestVersion() == speechVersion) {
                String text = switch (part) { case COSTS -> report.costSpeechText(); case BALANCE -> report.balanceSpeechText(); case OVERVIEW -> report.overviewSpeechText(); };
                bubble.accept(text);
                if (session != null) {
                    SpeechEmotion emotion = report.emptyFunds() ? SpeechEmotion.SERIOUS
                            : report.lowFunds() ? SpeechEmotion.TEASING : SpeechEmotion.NEUTRAL;
                    session.speakIfUnchanged(new AssistantReply(text, text, emotion), speechVersion);
                }
            }
            completed.complete(report);
        }));
        return completed;
    }

    private void stopTimeout() { if (timeout != null) { timeout.stop(); timeout = null; } }
    private void expire(long ticket, CompletableFuture<BalanceReport> completed, long speechVersion) {
        requireEdt(); if (closed || epoch != ticket || pending == null) return;
        epoch++; stopTimeout();
        CompletableFuture<BalanceReport> operation = pending; pending = null; result = null;
        if (thinking != null) { thinking.close(); thinking = null; }
        busy.accept(false);
        var failure = new BalanceException("博士，这次查账等待太久了，稍后再点我试试吧。");
        if (speaker == null || speaker.speechRequestVersion() == speechVersion) errorBubble.accept(failure.getMessage());
        completed.completeExceptionally(failure); operation.cancel(true);
    }

    public void cancel(CompletableFuture<BalanceReport> operation) {
        requireEdt(); if (operation == result) cancel();
    }
    public void cancel() {
        requireEdt(); epoch++; stopTimeout();
        CompletableFuture<?> operation = pending, reply = result; pending = null; result = null;
        if (operation != null) operation.cancel(true);
        if (reply != null) reply.cancel(true);
        if (thinking != null) { thinking.close(); thinking = null; }
        if (session != null) session.stop();
        busy.accept(false);
    }
    @Override public void close() {
        requireEdt(); if (closed) return; closed = true; cancel(); activity.close(); balances.close();
    }
    static void requireEdt() { if (!SwingUtilities.isEventDispatchThread()) throw new IllegalStateException("Account UI requires EDT"); }
    static Throwable unwrap(Throwable error) {
        while (error instanceof CompletionException && error.getCause() != null) error = error.getCause();
        return error;
    }
    static String message(Throwable error) {
        if (error instanceof BalanceException failure) {
            if (failure.action() == BalanceException.Action.CONFIGURE_OPENAI_ADMIN)
                return "博士，还没配置管理密钥。请打开 " + WorkbenchWindow.DISPLAY_NAME
                        + " 的“设置／管理”，或桌面右键的“账户管理…”保存。";
            return failure.getMessage();
        }
        return "博士，账本暂时没查到，稍后再试一下吧。";
    }
}
