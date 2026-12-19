package app.ui.coach;

import app.ai.*;
import app.coach.*;
import app.ui.PetWindow;
import java.awt.*;
import java.awt.event.MouseEvent;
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

    @Test void realMenuOpensBesideThePetAndRetrievesAnOffScreenPanel() throws Exception {
        edt(() -> {
            owner = PetWindow.startupSmokeWindow(() -> { throw new AssertionError(); });
            owner.setVisible(true);
            Rectangle area = CoachPlacement.workArea(owner);
            for (int x : new int[]{area.x, area.x + area.width - owner.getWidth()}) {
                for (int y : new int[]{area.y, area.y + area.height - owner.getHeight()}) {
                    owner.setLocation(x, y);
                    if (panel != null) panel.setLocation(area.x + area.width + 100, area.y - 200);
                    mouse(MouseEvent.MOUSE_PRESSED, 1, MouseEvent.BUTTON3, 0, true);
                    mouse(MouseEvent.MOUSE_RELEASED, 1, MouseEvent.BUTTON3, 0, false);
                    var menu = (JPopupMenu) petField("popupMenu").get(owner);
                    assertTrue(menu.isShowing());
                    menu.setVisible(false);
                    component(menu, "pet-coach", JMenuItem.class).doClick(0);
                    panel = (CoachWindow) petField("coach").get(owner);
                    assertSame(owner, panel.getOwner());
                    assertTrue(panel.isShowing() && panel.isAlwaysOnTop());
                    assertTrue(area.contains(panel.getBounds()), () -> "Panel " + panel.getBounds() + " outside " + area);
                    assertFalse(panel.getBounds().intersects(owner.getBounds()));
                    button("hide").doClick(0);
                }
            }
            return null;
        });
    }

    @Test void petClickOpensTheCurrentPreviewWithoutSendingAndRejectsOtherGestures() throws Exception {
        var requests = new LinkedBlockingQueue<AiChatRequest>();
        edt(() -> {
            owner = PetWindow.startupSmokeWindow(() -> { throw new AssertionError(); });
            owner.setVisible(true);
            panel = new CoachWindow(owner, () -> null, () -> true,
                    new HintSession(SwingUtilities::invokeLater, () -> (request, listener) -> {
                        requests.add(request);
                        listener.onToken("{\"topic\":\"GOAL\",\"line\":0}");
                        listener.onComplete();
                    }), temp);
            petField("coach").set(owner, panel);
            panel.open();
            button("hide").doClick(0);
            long t = now();
            panel.onSignal(new Practice.Signal("demo", START_SYNC), t);
            panel.onSignal(new Practice.Signal("demo", ACTIVE), t);
            panel.onSignal(new Practice.Signal("demo", SOURCE, "keep\nremove"), t);
            mouse(MouseEvent.MOUSE_PRESSED, 1, MouseEvent.BUTTON1, 0, false);
            mouse(MouseEvent.MOUSE_DRAGGED, 1, MouseEvent.NOBUTTON, -20, false);
            mouse(MouseEvent.MOUSE_RELEASED, 1, MouseEvent.BUTTON1, 0, false);
            mouse(MouseEvent.MOUSE_CLICKED, 1, MouseEvent.BUTTON1, 0, false);
            assertNull(petField("interactionClickTimer").get(owner));
            petField("waitingForSpeech").setBoolean(owner, true);
            clickPet(1);
            assertNotNull(petField("interactionClickTimer").get(owner));
            clickPet(2);
            assertTrue(petField("pendingWorkbenchOpen").getBoolean(owner));
            assertNull(petField("interactionClickTimer").get(owner));
            assertFalse(panel.isShowing());
            petField("pendingWorkbenchOpen").setBoolean(owner, false);
            petField("waitingForSpeech").setBoolean(owner, false);
            // Chrome can blur before Swing sees even the first mouse press.
            panel.onSignal(new Practice.Signal("demo", BLUR), now());
            clickPet(1);
            return null;
        });
        await(panel::isShowing);
        edt(() -> {
            assertTrue(button("debug").isSelected());
            assertEquals("keep\nremove", area("snippet").getText());
            area("snippet").setText("keep");
            button("hide").doClick(0);
            clickPet(1);
            return null;
        });
        await(panel::isShowing);
        edt(() -> {
            assertEquals("keep", area("snippet").getText());
            assertTrue(requests.isEmpty());
            button("confirm").doClick();
            return null;
        });
        var request = requests.poll(3, TimeUnit.SECONDS);
        assertNotNull(request);
        String sent = request.getMessages().get(1).getContent();
        assertTrue(sent.contains("keep"));
        assertFalse(sent.contains("remove"));
        await(() -> button("next").isEnabled());
        assertTrue(requests.isEmpty());
    }

    @Test void manualReviewWorksWhenMutedAndCannotFollowTheUserToAnotherProblem() throws Exception {
        edt(() -> {
            owner = new JFrame();
            owner.setBounds(80, 150, 180, 180);
            owner.setVisible(true);
            panel = new CoachWindow(owner, () -> null, () -> true,
                    new HintSession(SwingUtilities::invokeLater, () -> { throw new AssertionError(); }), temp);
            long t = now();
            panel.onSignal(new Practice.Signal("demo", START_SYNC), t);
            panel.onSignal(new Practice.Signal("demo", ACTIVE), t);
            panel.onSignal(new Practice.Signal("demo", SOURCE, ""), t);
            panel.onSignal(new Practice.Signal("demo", TICK), t + 120_000);
            panel.poll(t + 120_000);
            component(invite(), "mute", JButton.class).doClick();
            assertFalse(invite().isVisible());
            assertTrue(component(panel, "status", JLabel.class).getText().contains("不再主动询问"));
            panel.manualReviewAction().run();
            assertTrue(panel.isShowing() && button("idea").isSelected() && button("confirm").isEnabled());
            button("hide").doClick(0);
            var click = panel.manualReviewAction();
            panel.onSignal(new Practice.Signal("demo", HIDDEN), now());
            click.run();
            assertFalse(panel.isShowing());
            panel.onSignal(new Practice.Signal("demo", ACTIVE), now());
            click.run();
            assertFalse(panel.isShowing(), "A quick tab round trip still revokes the old click");
            var nextClick = panel.manualReviewAction();
            panel.onSignal(new Practice.Signal("demo", START), now());
            nextClick.run();
            assertFalse(panel.isShowing(), "Even a new session on the same problem requires a new click");
            panel.manualReviewAction().run();
            assertTrue(panel.isShowing() && button("idea").isSelected());
            return null;
        });
    }

    @Test void aStillOpenPanelCanOfferIdeasAndPreserveTheUsersChosenMode() throws Exception {
        edt(() -> {
            owner = new JFrame();
            owner.setBounds(100, 300, 180, 180);
            owner.setVisible(true);
            panel = new CoachWindow(owner, () -> null, () -> true,
                    new HintSession(SwingUtilities::invokeLater, () -> { throw new AssertionError(); }), temp);
            panel.open();
            panel.onSignal(new Practice.Signal("demo", START_SYNC), now());
            panel.onSignal(new Practice.Signal("demo", ACTIVE), now());
            panel.onSignal(new Practice.Signal("demo", SOURCE, ""), now());
            assertTrue(button("debug").isSelected());
            assertFalse(button("confirm").isEnabled());
            panel.manualReviewAction().run();
            assertTrue(button("idea").isSelected() && button("confirm").isEnabled());
            panel.onSignal(new Practice.Signal("demo", SOURCE, "private"), now());
            panel.manualReviewAction().run();
            assertTrue(button("debug").isSelected() && area("snippet").isShowing());
            button("idea").doClick(0);
            button("hide").doClick(0);
            panel.manualReviewAction().run();
            assertTrue(button("idea").isSelected());
            assertFalse(area("snippet").isShowing());
            assertEquals("private", area("snippet").getText());
            return null;
        });
    }

    @Test void unattendedOfferSurvivesHeartbeatsUntilActionOrDeparture() throws Exception {
        edt(() -> {
            owner = new JFrame();
            owner.setSize(180, 180);
            owner.setVisible(true);
            Rectangle screen = CoachPlacement.workArea(owner);
            panel = new CoachWindow(owner, () -> null, () -> true,
                    new HintSession(SwingUtilities::invokeLater, () -> { throw new AssertionError(); }), temp);
            for (var event : new Practice.Event[]{EDIT, RUN, SUBMIT, HIDDEN, END, null}) {
                owner.setLocation(screen.x + screen.width - 80, screen.y + screen.height - 90);
                long t = now();
                panel.onSignal(new Practice.Signal("demo", START), t);
                panel.onSignal(new Practice.Signal("demo", ACTIVE), t);
                boolean reading = event == EDIT || event == HIDDEN || event == null;
                if (!reading) panel.onSignal(new Practice.Signal("demo", EDIT), t);
                long due = t + (reading ? 120_000 : 20_000);
                for (long elapsed = 0; elapsed <= 125_000; elapsed += 2_000) {
                    if (elapsed == 16_000) owner.setLocation(screen.x, screen.y);
                    panel.onSignal(new Practice.Signal("demo", TICK), due + elapsed);
                    panel.poll(due + elapsed);
                    assertTrue(invite().isShowing(), "Invite vanished at " + elapsed);
                    assertTrue(screen.contains(invite().getBounds()));
                    assertFalse(invite().getFocusableWindowState());
                    assertFalse(invite().isAutoRequestFocus());
                }
                if (event == null) component(invite(), "later", JButton.class).doClick();
                else panel.onSignal(new Practice.Signal("demo", event), due + 126_000);
                assertFalse(invite().isShowing());
            }
            return null;
        });
    }

    private static long now() { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime()); }

    private Window invite() {
        return Arrays.stream(owner.getOwnedWindows()).filter(w -> "coach-offer".equals(w.getName()))
                .findFirst().orElseThrow();
    }

    private static java.lang.reflect.Field petField(String name) throws Exception {
        var field = PetWindow.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private void clickPet(int count) {
        for (int type : new int[]{MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED}) {
            mouse(type, count, MouseEvent.BUTTON1, 0, false);
        }
    }

    private void mouse(int type, int count, int button, int dx, boolean popup) {
        Component pet = owner.getContentPane().getComponent(0);
        pet.dispatchEvent(new MouseEvent(pet, type, System.currentTimeMillis(), 0, 100, 100,
                owner.getX() + 100 + dx, owner.getY() + 100, count, popup, button));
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
        var image = new BufferedImage(view.getWidth(), view.getHeight(),
                view instanceof JWindow ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        try { view.printAll(g); } finally { g.dispose(); }
        ImageIO.write(image, "png", Path.of("target", name + ".png").toFile());
    }
}
