package app.ui.coach;

import app.ai.*;
import app.coach.*;
import app.ui.PetWindow;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.*;
import java.io.DataOutputStream;
import java.nio.file.*;
import java.util.Arrays;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;
import javax.swing.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import static app.coach.Practice.Event.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "closure.nativeCoachTest", matches = "true")
@Timeout(45)
class CoachWindowTest {
    @TempDir Path temp;
    private JFrame owner;
    private CoachWindow panel;

    @AfterEach void close() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            if (panel != null) panel.dispose();
            if (owner != null) owner.dispose();
        });
    }

    @Test void menuOpensAndClosesACleanManualScratchpad() throws Exception {
        edt(() -> {
            var pet = PetWindow.startupSmokeWindow(() -> { throw new AssertionError(); });
            owner = pet;
            var menu = PetWindow.class.getDeclaredField("popupMenu");
            menu.setAccessible(true);
            component((JPopupMenu) menu.get(pet), "pet-coach", JMenuItem.class).doClick();
            var field = PetWindow.class.getDeclaredField("coach");
            field.setAccessible(true);
            panel = (CoachWindow) field.get(pet);
            assertTrue(panel.isShowing());
            assertFalse(panel.practicing());
            button("debug").doClick();
            area("snippet").setText("example");
            button("local").doClick();
            assertTrue(button("next").isEnabled());
            capture(panel, "coach-review");
            pet.dispose();
            assertFalse(panel.isDisplayable());
            assertTrue(area("snippet").getText().isEmpty());
            return null;
        });
    }

    @Test void nonFocusableOfferNeedsReviewAndConfirmationAndIgnoresStaleCompletion() throws Exception {
        var replies = new LinkedBlockingQueue<AiStreamListener>();
        var calls = new AtomicInteger();
        Path folder = temp.resolve("c");
        edt(() -> {
            owner = new JFrame();
            owner.setBounds(150, 280, 160, 100);
            owner.setVisible(true);
            panel = new CoachWindow(owner, () -> null, () -> true,
                    new HintSession(SwingUtilities::invokeLater, () -> (request, listener) -> {
                        calls.incrementAndGet();
                        replies.add(listener);
                    }), folder);
            panel.open();
            button("link").doClick();
            button("hide").doClick();
            return null;
        });
        awaitPanelFocusRelease();
        Path path = folder.resolve("coach.sock");
        await(() -> Files.exists(path));
        try (var peer = SocketChannel.open(UnixDomainSocketAddress.of(path))) {
            var out = new DataOutputStream(Channels.newOutputStream(peer));
            var in = Channels.newInputStream(peer);
            for (var event : new Practice.Event[]{START, EDIT, RUN, WRONG, EDIT, RUN, WRONG, EDIT, RUN, WRONG}) {
                byte[] json = ("{\"problem\":\"exercise\",\"event\":\"" + event + "\"}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
                out.writeInt(json.length);
                out.write(json);
                assertEquals(1, in.read());
            }
            edt(() -> {
                long now = TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) + 20_100;
                panel.onSignal(new Practice.Signal("exercise", TICK), now);
                panel.poll(now);
                Window offer = Arrays.stream(owner.getOwnedWindows()).filter(Window::isShowing).findFirst().orElseThrow();
                assertFalse(offer.getFocusableWindowState());
                capture(offer, "coach-invite");
                panel.onSignal(new Practice.Signal("exercise", BLUR), now + 1);
                assertTrue(offer.isShowing(), "The click can reach Swing after Chrome loses focus");
                component(offer, "review", JButton.class).doClick();
                assertFalse(offer.isShowing());
                assertTrue(panel.isShowing());
                assertEquals(0, calls.get());
                button("confirm").doClick();
                return null;
            });
            var listener = replies.poll(4, TimeUnit.SECONDS);
            assertNotNull(listener);
            listener.onToken("{\"topic\":\"WINDOW\",\"line\":0}");
            listener.onComplete();
            await(() -> button("next").isEnabled());
            edt(() -> {
                assertTrue(area("hint").getText().contains("窗口"));
                for (int i = 0; i < 3; i++) button("next").doClick();
                assertFalse(button("next").isEnabled());
                assertEquals(1, calls.get());
                button("debug").doClick();
                area("snippet").setText("synthetic snippet");
                button("confirm").doClick();
                return null;
            });
            var late = replies.poll(3, TimeUnit.SECONDS);
            assertNotNull(late);
            edt(() -> {
                panel.onSignal(new Practice.Signal("exercise", ACTIVE), 1);
                panel.onSignal(new Practice.Signal("exercise", EDIT), 1);
                assertTrue(area("snippet").getText().isEmpty());
                assertFalse(button("next").isEnabled());
                return null;
            });
            late.onToken("{\"topic\":\"WINDOW\",\"line\":0}");
            late.onComplete();
        }
        await(() -> !panel.practicing());
        edt(() -> {
            assertFalse(area("hint").getText().contains("窗口"));
            assertFalse(button("next").isEnabled());
            return null;
        });
    }

    @Test void blurGraceExpiresAndNeverSurvivesPageChanges() throws Exception {
        edt(() -> {
            owner = new JFrame();
            owner.setBounds(150, 280, 160, 100);
            owner.setVisible(true);
            panel = new CoachWindow(owner, () -> null, () -> true,
                    new HintSession(SwingUtilities::invokeLater, () -> { throw new AssertionError(); }), temp);
            return null;
        });
        for (var revoke : new Practice.Event[]{HIDDEN, END, null}) {
            Window offer = edt(() -> {
                long t = TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
                for (var event : new Practice.Event[]{START, EDIT, SUBMIT, WRONG, EDIT, SUBMIT, WRONG, EDIT, SUBMIT, WRONG}) {
                    panel.onSignal(new Practice.Signal("demo", event), t);
                }
                panel.onSignal(new Practice.Signal("demo", TICK), t + 20_100);
                panel.poll(t + 20_100);
                Window invite = Arrays.stream(owner.getOwnedWindows()).filter(Window::isShowing).findFirst().orElseThrow();
                panel.onSignal(new Practice.Signal("demo", BLUR), t + 20_101);
                assertTrue(invite.isShowing());
                if (revoke != null) {
                    panel.onSignal(new Practice.Signal("demo", revoke), t + 20_102);
                    assertFalse(invite.isShowing());
                }
                return invite;
            });
            await(() -> !offer.isShowing());
        }
    }

    @Test void emptyAndStarterDocumentsLeadToIdeaReviewWithoutSendingCode() throws Exception {
        var requests = new LinkedBlockingQueue<AiChatRequest>();
        var clients = new AtomicInteger();
        edt(() -> {
            owner = new JFrame();
            owner.setBounds(150, 280, 160, 100);
            owner.setVisible(true);
            panel = new CoachWindow(owner, () -> null, () -> true,
                    new HintSession(SwingUtilities::invokeLater, () -> {
                        clients.incrementAndGet();
                        return (request, listener) -> {
                            requests.add(request);
                            listener.onToken("{\"topic\":\"GOAL\",\"line\":0}");
                            listener.onComplete();
                        };
                    }), temp);
            return null;
        });
        for (String source : new String[]{"", "private-template", null}) {
            awaitPanelFocusRelease();
            int before = clients.get();
            edt(() -> {
                long t = TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
                panel.onSignal(new Practice.Signal("demo", source == null ? START : START_SYNC), t);
                panel.onSignal(new Practice.Signal("demo", ACTIVE), t);
                if (source != null) panel.onSignal(new Practice.Signal("demo", SOURCE, source), t + 1);
                panel.onSignal(new Practice.Signal("demo", TICK), t + 119_500);
                panel.poll(t + 119_500);
                String status = component(panel, "status", JLabel.class).getText();
                assertTrue(status.contains("读题") && status.contains("1 秒"));
                assertFalse(Arrays.stream(owner.getOwnedWindows()).anyMatch(Window::isShowing));
                panel.poll(t + 120_000);
                Window invite = Arrays.stream(owner.getOwnedWindows()).filter(Window::isShowing).findFirst().orElseThrow();
                assertFalse(invite.getFocusableWindowState());
                assertTrue(component(invite, "question", JLabel.class).getText().contains("理一下题意"));
                if (source != null && source.isEmpty()) capture(invite, "coach-reading");
                panel.onSignal(new Practice.Signal("demo", BLUR), t + 120_050);
                component(invite, "review", JButton.class).doClick();
                assertTrue(panel.isShowing());
                assertTrue(button("idea").isSelected());
                assertTrue(button("confirm").isEnabled());
                assertFalse(area("snippet").isShowing());
                if (source != null) {
                    button("debug").doClick();
                    assertEquals(source, area("snippet").getText());
                    button("idea").doClick();
                }
                assertEquals(before, clients.get());
                assertTrue(requests.isEmpty());
                button("confirm").doClick();
                return null;
            });
            var request = requests.poll(3, TimeUnit.SECONDS);
            assertNotNull(request);
            String material = request.getMessages().get(1).getContent();
            assertTrue(material.contains("找思路") && material.contains("demo"));
            assertFalse(material.contains("private-template"));
            await(() -> button("next").isEnabled());
            assertEquals(before + 1, clients.get());
            edt(() -> {
                button("hide").doClick();
                panel.onSignal(new Practice.Signal("demo", END), TimeUnit.NANOSECONDS.toMillis(System.nanoTime()));
                assertTrue(area("snippet").getText().isEmpty());
                return null;
            });
        }
    }

    @Test void livePreviewAndPauseNeverAuthorizeSendingOrRestoreRedactions() throws Exception {
        var requests = new LinkedBlockingQueue<AiChatRequest>();
        var replies = new LinkedBlockingQueue<AiStreamListener>();
        long t = TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
        edt(() -> {
            owner = new JFrame();
            owner.setBounds(150, 280, 160, 100);
            owner.setVisible(true);
            panel = new CoachWindow(owner, () -> null, () -> true,
                    new HintSession(SwingUtilities::invokeLater, () -> (request, listener) -> {
                        requests.add(request);
                        replies.add(listener);
                    }), temp);
            panel.onSignal(new Practice.Signal("demo", START_SYNC), t);
            panel.onSignal(new Practice.Signal("demo", ACTIVE), t);
            panel.onSignal(new Practice.Signal("demo", SOURCE, "original"), t);
            assertFalse(button("idea").isSelected());
            assertEquals("original", area("snippet").getText());
            panel.onSignal(new Practice.Signal("demo", EDIT), t);
            assertFalse(button("confirm").isEnabled());
            panel.onSignal(new Practice.Signal("demo", SOURCE, "// 先看最小的输入\n// 检查相等的情况\nprivate"), t + 100);
            panel.onSignal(new Practice.Signal("demo", TICK), t + 19_200);
            panel.poll(t + 19_200);
            assertTrue(component(panel, "status", JLabel.class).getText().contains("1 秒"));
            assertFalse(Arrays.stream(owner.getOwnedWindows()).anyMatch(Window::isShowing));
            panel.poll(t + 20_100);
            Window invite = Arrays.stream(owner.getOwnedWindows()).filter(Window::isShowing).findFirst().orElseThrow();
            panel.onSignal(new Practice.Signal("demo", BLUR), t + 20_101);
            component(invite, "review", JButton.class).doClick();
            assertTrue(area("snippet").isShowing());
            assertTrue(area("snippet").getText().endsWith("private"));
            assertTrue(requests.isEmpty());
            area("snippet").setText("visible 练习\nsecond");
            button("confirm").doClick();
            return null;
        });
        String sent = requests.poll(3, TimeUnit.SECONDS).getMessages().get(1).getContent();
        assertTrue(sent.contains("visible 练习\nsecond"));
        assertFalse(sent.contains("private"));
        var late = replies.poll(3, TimeUnit.SECONDS);
        edt(() -> {
            panel.onSignal(new Practice.Signal("demo", ACTIVE), t + 21_000);
            panel.onSignal(new Practice.Signal("demo", EDIT), t + 21_000);
            panel.onSignal(new Practice.Signal("demo", SOURCE, "// 请检查边界\n// 再走一步"), t + 21_100);
            assertEquals("visible 练习\nsecond", area("snippet").getText());
            assertFalse(button("confirm").isEnabled());
            button("latest").doClick();
            assertTrue(area("snippet").getText().contains("边界"));
            assertTrue(button("confirm").isEnabled());
            capture(panel, "coach-live");
            return null;
        });
        late.onToken("{\"topic\":\"WINDOW\",\"line\":1}");
        late.onComplete();
        edt(() -> {
            assertFalse(button("next").isEnabled());
            assertTrue(requests.isEmpty());
            button("idea").doClick();
            button("confirm").doClick();
            return null;
        });
        String idea = requests.poll(3, TimeUnit.SECONDS).getMessages().get(1).getContent();
        assertFalse(idea.contains("再走一步"));
        edt(() -> {
            panel.onSignal(new Practice.Signal("demo", HIDDEN), t + 22_000);
            assertTrue(area("snippet").getText().isEmpty());
            assertFalse(button("confirm").isEnabled());
            panel.onSignal(new Practice.Signal("demo", ACTIVE), t + 22_100);
            button("debug").doClick();
            panel.onSignal(new Practice.Signal("demo", SOURCE, "reloaded"), t + 22_500);
            panel.onSignal(new Practice.Signal("demo", TOO_LONG), t + 22_800);
            assertTrue(area("snippet").getText().isEmpty());
            assertFalse(button("confirm").isEnabled());
            panel.onSignal(new Practice.Signal("demo", SOURCE, "last"), t + 23_000);
            panel.onSignal(new Practice.Signal("demo", END), t + 23_100);
            assertFalse(panel.practicing());
            assertTrue(area("snippet").getText().isEmpty());
            assertTrue(requests.isEmpty());
            return null;
        });
    }

    private AbstractButton button(String name) { return component(panel, name, AbstractButton.class); }
    private JTextArea area(String name) { return component(panel, name, JTextArea.class); }

    private void awaitPanelFocusRelease() throws Exception {
        // Swing can still report focus after hiding. Let it process the focus loss before
        // simulating a foreground browser session and advancing the practice clock.
        await(() -> !panel.isShowing() && !panel.isFocused());
    }

    private static <T> T component(Component root, String id, Class<T> type) {
        if (id.equals(root.getName()) && type.isInstance(root)) return type.cast(root);
        if (root instanceof Container group) for (var child : group.getComponents()) {
            T found = component(child, id, type);
            if (found != null) return found;
        }
        return null;
    }

    private static <T> T edt(Callable<T> task) throws Exception {
        var result = new FutureTask<>(task);
        SwingUtilities.invokeAndWait(result);
        return result.get();
    }

    private static void await(BooleanSupplier condition) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!edt(condition::getAsBoolean)) {
            if (System.nanoTime() > end) fail("Timed out waiting for coach");
            Thread.sleep(25);
        }
    }

    private static void capture(Window view, String name) throws Exception {
        view.validate();
        var image = new BufferedImage(view.getWidth(), view.getHeight(), BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        try { view.printAll(g); } finally { g.dispose(); }
        ImageIO.write(image, "png", Path.of("target", name + ".png").toFile());
    }
}
