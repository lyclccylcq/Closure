package app.ui.quick;

import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.embed.swing.JFXPanel;
import javafx.embed.swing.SwingFXUtils;
import javafx.geometry.Rectangle2D;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.Region;
import javafx.scene.text.Text;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.util.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import java.awt.Rectangle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "closure.nativeSpeechBubbleTest", matches = "true")
class PetSpeechBubbleWindowTest {
    private static final String GREETING = "下午好，博士！今天晴天，1到15度。出门带件外套，冻着了可不划算。";
    private PetSpeechBubbleWindow bubble;

    @Test
    void heightFitsWrappedTextWithoutChangingWidthOrJumpingWhileTyping() throws Exception {
        SwingUtilities.invokeAndWait(JFXPanel::new);
        fx(() -> { Platform.setImplicitExit(false); bubble = new PetSpeechBubbleWindow(); return null; });
        try {
            Rectangle2D screen = fx(() -> Screen.getPrimary().getVisualBounds());
            Rectangle edge = new Rectangle((int) screen.getMaxX() - 240, (int) screen.getMaxY() - 220, 220, 220);
            show(edge, GREETING);
            double greetingHeight = fx(() -> stage().getHeight());
            assertTrue(greetingHeight < 90, "Two-line greeting should be substantially shorter than the old 132px bubble");
            Thread.sleep(180);
            fx(() -> {
                assertEquals(greetingHeight, stage().getHeight(), 0.1, "Typing must not resize the window per character");
                assertFalse(label().getText().isEmpty()); assertNotEquals(GREETING, label().getText());
                assertOnScreen(screen); return null;
            });
            finish(GREETING);
            fx(() -> { assertFitted(); screenshot("greeting"); return null; });

            show(edge, "博士！"); finish("博士！");
            double shortHeight = fx(() -> {
                assertFitted(); screenshot("short"); return stage().getHeight();
            });
            assertTrue(shortHeight < greetingHeight - 10, "A single line must shrink from the wrapped greeting");

            String lines = "第一行，博士。\n第二行，注意休息。\n第三行，工程部在线！";
            show(edge, lines); finish(lines);
            fx(() -> {
                assertTrue(stage().getHeight() > greetingHeight + 10); assertFitted(); assertOnScreen(screen); return null;
            });

            String longText = "博士，采购清单我整理好了。材料价格和型号都要仔细核对，别急着下单。".repeat(25) + "最后一行也要完整保留。";
            show(edge, longText); finish(longText);
            fx(() -> {
                layout(); assertTrue(stage().getHeight() <= 240.1); assertOnScreen(screen);
                assertEquals(longText, label().getText());
                assertTrue(label().getHeight() > scroll().getViewportBounds().getHeight() * 2);
                assertEquals(label().prefHeight(label().getWidth()), label().getHeight(), 1, "Content must retain its full wrapped height");
                assertTrue(scroll().lookupAll(".scroll-bar").stream().filter(ScrollBar.class::isInstance)
                        .map(ScrollBar.class::cast).anyMatch(bar -> bar.isVisible() && bar.getOrientation() == javafx.geometry.Orientation.VERTICAL));
                scroll().setVvalue(1); screenshot("long-scrolled"); return null;
            });

            show(edge, "好了。"); finish("好了。");
            fx(() -> { assertEquals(shortHeight, stage().getHeight(), 1); assertFitted(); return null; });
            Rectangle moved = new Rectangle((int) screen.getMinX() + 30, (int) screen.getMinY() + 50, 220, 220);
            bubble.moveNextTo(moved);
            fx(() -> {
                assertEquals(moved.y + moved.height - 76, stage().getY(), 1);
                assertEquals(360, stage().getWidth(), 0.1); assertOnScreen(screen); return null;
            });
            bubble.hide(); fx(() -> { assertFalse(stage().isShowing()); return null; });
            show(moved, "博士。"); finish("博士。");
            fx(() -> { ((javafx.animation.PauseTransition) field("autoHideDelay")).setRate(500); return null; });
            await(() -> fx(() -> !stage().isShowing()));
            System.out.println("CLOSURE_SPEECH_BUBBLE_NATIVE_PASS width=360 shortHeight=" + shortHeight
                    + " greetingHeight=" + greetingHeight + " compact=true stableTyping=true scroll=true edge=true move=true hide=true");
        } finally {
            fx(() -> { bubble.dispose(); assertFalse(stage().isShowing()); return null; });
        }
    }

    private void show(Rectangle bounds, String text) throws Exception {
        bubble.showNextTo(bounds, text, Duration.seconds(30));
        fx(() -> { assertTrue(stage().isShowing()); assertEquals(360, stage().getWidth(), 0.1); return null; });
    }

    private void finish(String text) throws Exception {
        fx(() -> { ((Timeline) field("streamTimeline")).setRate(250); return null; });
        await(() -> fx(() -> label().getText().equals(text)));
        fx(() -> { layout(); return null; });
    }

    private void assertFitted() throws Exception {
        layout();
        Text expected = new Text(label().getText()); expected.setFont(label().getFont());
        expected.setWrappingWidth(scroll().getViewportBounds().getWidth());
        double glyphHeight = expected.getLayoutBounds().getHeight();
        Region root = (Region) stage().getScene().getRoot();
        double fitted = glyphHeight + root.getInsets().getTop() + root.getInsets().getBottom();
        assertEquals(fitted, stage().getHeight(), 3, "Only actual text height plus the existing padding is needed");
        assertTrue(label().getHeight() <= scroll().getViewportBounds().getHeight() + 1, "Ordinary text must not be clipped or scroll");
    }

    private void assertOnScreen(Rectangle2D screen) throws Exception {
        assertTrue(stage().getX() >= screen.getMinX() - 1 && stage().getY() >= screen.getMinY() - 1);
        assertTrue(stage().getX() + stage().getWidth() <= screen.getMaxX() + 1);
        assertTrue(stage().getY() + stage().getHeight() <= screen.getMaxY() + 1);
    }

    private void layout() throws Exception { var root = stage().getScene().getRoot(); root.applyCss(); root.layout(); }
    private void screenshot(String name) throws Exception {
        Path folder = Path.of("target/speech-bubble"); Files.createDirectories(folder);
        assertTrue(ImageIO.write(SwingFXUtils.fromFXImage(stage().getScene().getRoot().snapshot(null, null), null),
                "png", folder.resolve(name + ".png").toFile()));
    }
    private Object field(String name) throws Exception { var field = PetSpeechBubbleWindow.class.getDeclaredField(name); field.setAccessible(true); return field.get(bubble); }
    private Stage stage() throws Exception { return (Stage) field("stage"); }
    private Label label() throws Exception { return (Label) field("speechLabel"); }
    private ScrollPane scroll() throws Exception { return (ScrollPane) field("speechScroll"); }
    private static <T> T fx(Callable<T> action) throws Exception { var task = new FutureTask<>(action); Platform.runLater(task); return task.get(10, TimeUnit.SECONDS); }
    private static void await(Callable<Boolean> condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        while (System.nanoTime() < deadline) { if (condition.call()) return; Thread.sleep(30); }
        fail("Timed out waiting for bubble presentation");
    }
}
