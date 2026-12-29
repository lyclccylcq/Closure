package app.ui.coach;

import app.resetwatch.ResetAnnouncements;
import app.resetwatch.ResetAnnouncements.Mode;
import javax.swing.*;
import java.awt.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** A silent one-shot invitation. A text-only decision never upgrades itself to audio. */
public final class PetQuestion implements ResetAnnouncements.Approval {
    private final Window pet;
    private final Supplier<Window> owner;
    private final BooleanSupplier audible;

    public PetQuestion(Window pet, Supplier<Window> owner, BooleanSupplier audible) {
        this.pet = pet;
        this.owner = owner;
        this.audible = audible;
    }

    @Override public CompletableFuture<Mode> ask(ResetAnnouncements.Topic topic, BooleanSupplier allowed) {
        var answer = new CompletableFuture<Mode>();
        SwingUtilities.invokeLater(() -> {
            try {
                Window anchor = owner.get();
                if (answer.isDone() || anchor == null || !anchor.isShowing() || !allowed.getAsBoolean()) {
                    answer.cancel(false);
                    return;
                }
                boolean github = topic == ResetAnnouncements.Topic.GITHUB;
                var window = CoachInvitation.popup(anchor, github ? "github-offer" : "tibo-offer");
                BooleanSupplier valid = () -> !answer.isDone() && window.isShowing()
                        && anchor == owner.get() && allowed.getAsBoolean();
                var confirm = CoachWindow.button("report-confirm", label(mode()), true);
                confirm.addActionListener(e -> {
                    // Do not turn a click on a still-visible text-only option into speech.
                    Mode mode = mode();
                    if (!valid.getAsBoolean()) answer.cancel(false);
                    else if (!label(mode).equals(confirm.getText())) confirm.setText(label(mode));
                    else answer.complete(mode);
                });
                var follow = new Timer(150, e -> {
                    if (!valid.getAsBoolean()) answer.cancel(false);
                    else {
                        confirm.setText(label(mode()));
                        position(window, anchor);
                    }
                });
                answer.whenComplete((accepted, error) -> SwingUtilities.invokeLater(() -> {
                    follow.stop();
                    window.dispose();
                }));
                window.setContentPane(CoachInvitation.report(github ? "GitHub 热点" : "Tibo  ·  Codex 额度",
                        github ? "博士，要我介绍一个热门项目吗？" : "博士，要我汇报重置消息吗？",
                        github, confirm, () -> answer.cancel(false)));
                window.pack();
                if (answer.isDone() || !allowed.getAsBoolean()) { answer.cancel(false); return; }
                position(window, anchor);
                window.setVisible(true);
                follow.start();
            } catch (RuntimeException unavailable) { answer.cancel(false); }
        });
        return answer;
    }

    private Mode mode() { return audible.getAsBoolean() ? Mode.SPEAK : Mode.TEXT_ONLY; }
    private static String label(Mode mode) { return mode == Mode.SPEAK ? "现在播报" : "现在查看"; }

    private void position(JWindow window, Window anchor) {
        var bounds = anchor.getBounds();
        if (anchor != pet) {
            // The shared pet lives in the lower-right companion column while docked in Lambda.
            bounds = new Rectangle(bounds.x + bounds.width - 216, bounds.y + bounds.height - 206, 206, 196);
        }
        var target = CoachPlacement.beside(bounds, CoachPlacement.workArea(anchor), window.getPreferredSize(), true);
        if (!target.equals(window.getBounds())) window.setBounds(target);
    }
}
