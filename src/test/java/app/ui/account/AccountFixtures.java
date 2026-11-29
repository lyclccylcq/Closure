package app.ui.account;

import app.billing.*;
import javax.swing.*;
import java.awt.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

final class AccountFixtures implements BalanceService {
    final AtomicInteger queries = new AtomicInteger(), saves = new AtomicInteger(), clears = new AtomicInteger(), closes = new AtomicInteger();
    final BlockingQueue<CompletableFuture<BalanceReport>> responses = new LinkedBlockingQueue<>();
    String key;
    BigDecimal funds = new BigDecimal("8.945");
    boolean persistent = true;
    CompletableFuture<AdminKeyState> stateGate;
    CompletableFuture<Void> saveGate;
    @Override public CompletableFuture<BalanceReport> query() {
        queries.incrementAndGet(); var future = responses.poll(); return future == null ? CompletableFuture.completedFuture(report()) : future;
    }
    BalanceReport report() {
        var now = Instant.parse("2026-11-29T04:00:00Z");
        return new BalanceReport("OpenAI", List.of(new BalanceReport.Line("今日费用", new BigDecimal("0.12345"), "USD", false, BalanceReport.Kind.COST)),
                "", now, null, funds == null ? null : new BalanceReport.Funding(funds, now));
    }
    @Override public boolean canConfigureOpenAiAdminKey() { return true; }
    @Override public boolean canSyncOpenAiBalance() { return true; }
    @Override public boolean persistsOpenAiAdminKey() { return persistent; }
    @Override public CompletableFuture<AdminKeyState> openAiAdminKeyStateAsync() {
        if (stateGate != null) { var gate = stateGate; stateGate = null; return gate; }
        return CompletableFuture.completedFuture(key == null ? AdminKeyState.MISSING : persistent ? AdminKeyState.SAVED : AdminKeyState.SESSION);
    }
    @Override public CompletableFuture<Void> configureOpenAiAdminKeyAsync(String value) {
        assert value.startsWith("synthetic-"); saves.incrementAndGet(); key = value;
        return saveGate == null ? CompletableFuture.completedFuture(null) : saveGate;
    }
    @Override public CompletableFuture<Void> clearOpenAiAdminKeyAsync() { clears.incrementAndGet(); key = null; return CompletableFuture.completedFuture(null); }
    @Override public CompletableFuture<BalanceReport> syncOpenAiBalance(BigDecimal value) { funds = value; return query(); }
    @Override public void close() { closes.incrementAndGet(); }
    static <T> T edt(Callable<T> action) throws Exception { var task = new FutureTask<>(action); SwingUtilities.invokeAndWait(task); return task.get(12, TimeUnit.SECONDS); }
    static void await(Callable<Boolean> check) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (System.nanoTime() < until) { if (check.call()) return; Thread.sleep(20); }
        org.junit.jupiter.api.Assertions.fail("Timed out waiting for account UI");
    }
    static <T extends Component> T named(Container root, String name, Class<T> type) {
        for (Component child : root.getComponents()) {
            if (name.equals(child.getName())) return type.cast(child);
            if (child instanceof JMenu menu) { T found = named(menu.getPopupMenu(), name, type); if (found != null) return found; }
            else if (child instanceof Container nested) { T found = named(nested, name, type); if (found != null) return found; }
        }
        return null;
    }
    static void snapshot(Window window, String file) throws Exception {
        var directory = java.nio.file.Path.of("target/account-tools"); java.nio.file.Files.createDirectories(directory);
        var image = new java.awt.image.BufferedImage(window.getWidth(), window.getHeight(), java.awt.image.BufferedImage.TYPE_INT_ARGB);
        var graphics = image.createGraphics(); try { window.paintAll(graphics); } finally { graphics.dispose(); }
        javax.imageio.ImageIO.write(image, "png", directory.resolve(file + ".png").toFile());
    }
}
