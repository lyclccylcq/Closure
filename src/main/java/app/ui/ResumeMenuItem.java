package app.ui;

import app.platform.ResumeAssistant.Result;

import javax.swing.JMenuItem;
import javax.swing.SwingUtilities;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Checking the app signature and activating the native window must not stall the pet. */
final class ResumeMenuItem extends JMenuItem {
    ResumeMenuItem(Supplier<Result> open, Consumer<String> notify) {
        super("简历助手…");
        setName("pet-resume");
        addActionListener(event -> {
            if (!isEnabled()) return;
            setEnabled(false);
            Thread.startVirtualThread(() -> {
                Result outcome = request(open);
                SwingUtilities.invokeLater(() -> {
                    setEnabled(true);
                    switch (outcome) {
                        case OPENED -> { }
                        case MISSING -> notify.accept("请从含简历助手的「可露希尔.app」启动，或将它放在个人「应用程序」文件夹。");
                        case UNSUPPORTED -> notify.accept("简历助手需要 macOS 14 或更高版本。");
                        case FAILED -> notify.accept("未能打开简历助手。请检查可露希尔应用包是否完整，再试一次。");
                    }
                });
            });
        });
    }

    private static Result request(Supplier<Result> open) {
        try {
            return open.get();
        } catch (RuntimeException error) {
            return Result.FAILED;
        }
    }
}
