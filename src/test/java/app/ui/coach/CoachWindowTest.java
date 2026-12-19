package app.ui.coach;

import app.ai.*;
import app.coach.*;
import app.ui.PetWindow;
import app.service.AssistantSpeechService;
import app.service.ChatSpeechController;
import app.voice.VoiceProfileRegistry;
import app.voice.model.SpeechEmotion;
import app.voice.model.VoiceProfile;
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

    @Test void nonFocusableOfferAllowsOptionalReviewAndIgnoresStaleCompletion() throws Exception {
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

    @Test void petClickAsksDirectlyAndRejectsOtherGesturesWithoutSending() throws Exception {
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
        await(() -> invite().isShowing());
        edt(() -> {
            assertFalse(panel.isShowing());
            assertTrue(scope().contains("2 行代码"));
            assertTrue(requests.isEmpty());
            capture(invite(), "coach-check");
            action("review").doClick(0);
            assertTrue(panel.isShowing() && button("debug").isSelected());
            assertEquals("keep\nremove", area("snippet").getText());
            area("goal").setText("private-draft");
            area("snippet").setText("keep");
            button("hide").doClick(0);
            clickPet(1);
            return null;
        });
        await(() -> invite().isShowing());
        edt(() -> {
            assertFalse(panel.isShowing());
            assertEquals("keep", area("snippet").getText());
            assertTrue(scope().contains("1 行删改后的代码"));
            assertTrue(requests.isEmpty());
            var send = action("coach-send");
            send.doClick(0);
            assertNotNull(action("stop"));
            send.doClick(0); // A second delivery of the same button cannot confirm twice.
            return null;
        });
        var request = requests.poll(3, TimeUnit.SECONDS);
        assertNotNull(request);
        String sent = request.getMessages().get(1).getContent();
        assertTrue(sent.contains("keep"));
        assertFalse(sent.contains("remove") || sent.contains("private-draft"));
        await(() -> action("coach-next") != null);
        edt(() -> {
            assertFalse(panel.isShowing());
            assertTrue(invite().isShowing());
            capture(invite(), "coach-hint");
            for (int i = 0; i < 3; i++) action("coach-next").doClick(0);
            assertNull(action("coach-next"));
            action("done").doClick(0);
            assertFalse(invite().isShowing());
            return null;
        });
        assertTrue(requests.isEmpty());
    }

    @Test void togglingQuietBetweenSubmitAndAcceptanceStillClearsTheProblemAndLocalCode() throws Exception {
        edt(() -> {
            owner = new JFrame();
            owner.setVisible(true);
            panel = new CoachWindow(owner,() -> null,() -> true,
                    new HintSession(SwingUtilities::invokeLater,() -> { throw new AssertionError("No model"); }),temp);
            long t = now();
            panel.onSignal(new Practice.Signal("demo",START_SYNC),t);
            panel.onSignal(new Practice.Signal("demo",ACTIVE),t);
            panel.onSignal(new Practice.Signal("demo",SOURCE,"temporary preview"),t);
            assertFalse(area("snippet").getText().isEmpty());
            panel.onSignal(new Practice.Signal("demo",SUBMIT),t + 10);
            panel.pauseAutomaticQuestions(true);
            panel.pauseAutomaticQuestions(false);
            panel.onSignal(new Practice.Signal("demo",ACCEPTED),t + 20);
            assertFalse(panel.practicing());
            assertTrue(area("snippet").getText().isEmpty());
            assertFalse(invite().isShowing());
            return null;
        });
    }

    @Test void desktopFocusWithdrawsAutomaticQuestionsButManualReviewStillUsesTheCurrentPreview() throws Exception {
        var requests = new LinkedBlockingQueue<AiChatRequest>();
        edt(() -> {
            owner = new JFrame();
            owner.setBounds(80,150,180,180);
            owner.setVisible(true);
            panel = new CoachWindow(owner,() -> null,() -> true,
                    new HintSession(SwingUtilities::invokeLater, () -> (request, listener) -> requests.add(request)),temp);
            long t = now();
            panel.onSignal(new Practice.Signal("demo", START_SYNC),t);
            panel.onSignal(new Practice.Signal("demo", ACTIVE),t);
            panel.onSignal(new Practice.Signal("demo", EDIT),t);
            panel.onSignal(new Practice.Signal("demo", SOURCE,"before"),t);
            panel.onSignal(new Practice.Signal("demo", TICK),t + 20_100);
            assertTrue(invite().isShowing());
            panel.pauseAutomaticQuestions(true);
            assertFalse(invite().isShowing());
            panel.onSignal(new Practice.Signal("demo", EDIT),t + 180_000);
            panel.onSignal(new Practice.Signal("demo", SOURCE,"during"),t + 180_000);
            panel.onSignal(new Practice.Signal("demo", TICK),t + 200_000);
            assertFalse(invite().isShowing());
            assertTrue(component(panel,"status",JLabel.class).getText().contains("免打扰"));
            panel.pauseAutomaticQuestions(false);
            panel.poll(t + 200_300);
            assertFalse(invite().isShowing(),"A pause predating resume must not trigger on resume");
            panel.pauseAutomaticQuestions(true);
            assertEquals("during",area("snippet").getText());
            panel.manualReviewAction().run();
            assertTrue(invite().isShowing() && !panel.isShowing());
            assertTrue(requests.isEmpty());
            action("coach-send").doClick(0);
            return null;
        });
        var request = requests.poll(3,TimeUnit.SECONDS);
        assertNotNull(request);
        String sent = request.getMessages().get(1).getContent();
        assertTrue(sent.contains("during") && !sent.contains("before"),sent);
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
            assertTrue(invite().isShowing() && !panel.isShowing() && scope().contains("不发代码"));
            action("later").doClick(0);
            var click = panel.manualReviewAction();
            panel.onSignal(new Practice.Signal("demo", HIDDEN), now());
            click.run();
            assertFalse(invite().isShowing());
            panel.onSignal(new Practice.Signal("demo", ACTIVE), now());
            click.run();
            assertFalse(invite().isShowing(), "A quick tab round trip still revokes the old click");
            var nextClick = panel.manualReviewAction();
            panel.onSignal(new Practice.Signal("demo", START), now());
            nextClick.run();
            assertFalse(invite().isShowing(), "Even a new session on the same problem requires a new click");
            panel.manualReviewAction().run();
            assertTrue(invite().isShowing() && scope().contains("不发代码"));
            var oldSend = action("coach-send");
            var delayed = panel.manualReviewAction();
            panel.onSignal(new Practice.Signal("demo", EDIT), now());
            delayed.run();
            oldSend.doClick(0);
            assertFalse(invite().isShowing());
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
            assertFalse(panel.isShowing());
            assertTrue(invite().isShowing() && scope().contains("不发代码"));
            var oldSend = action("coach-send");
            panel.onSignal(new Practice.Signal("demo", SOURCE, "private"), now());
            assertFalse(invite().isShowing());
            panel.manualReviewAction().run();
            oldSend.doClick(0);
            assertTrue(scope().contains("1 行代码"));
            action("review").doClick(0);
            assertTrue(button("debug").isSelected() && area("snippet").isShowing());
            button("idea").doClick(0);
            button("hide").doClick(0);
            panel.manualReviewAction().run();
            assertTrue(invite().isShowing() && scope().contains("不发代码"));
            assertFalse(area("snippet").isShowing());
            assertEquals("private", area("snippet").getText());
            return null;
        });
    }

    @Test void focusedEditorAsksOnceAndOnlySendsTheProblemAfterOneClick() throws Exception {
        var requests = new LinkedBlockingQueue<AiChatRequest>();
        var speech = new SilentSpeech();
        try (var controller = speech.controller()) {
            edt(() -> {
                owner = new JFrame();
                owner.setBounds(180, 340, 120, 120);
                owner.setAlwaysOnTop(true);
                owner.setVisible(true);
                panel = new CoachWindow(owner, () -> controller, () -> true,
                        new HintSession(SwingUtilities::invokeLater, () -> (request, listener) -> {
                            requests.add(request);
                            listener.onToken("{\"topic\":\"EDGE\",\"line\":0}");
                            listener.onComplete();
                        }), temp);
                long t = now();
                panel.onSignal(new Practice.Signal("demo", START_SYNC), t);
                panel.onSignal(new Practice.Signal("demo", ACTIVE), t);
                panel.onSignal(new Practice.Signal("demo", SOURCE, "private-template"), t);
                panel.onSignal(new Practice.Signal("demo", EDITOR_FOCUS), t + 12_000);
                panel.onSignal(new Practice.Signal("demo", TICK), t + 71_999);
                assertFalse(invite().isVisible());
                String status = component(panel, "status", JLabel.class).getText();
                assertTrue(status.contains("光标") && status.contains("1 秒"));
                panel.onSignal(new Practice.Signal("demo", TICK), t + 72_000);
                assertTrue(invite().isShowing() && !panel.isShowing());
                assertEquals(Window.Type.POPUP, invite().getType());
                assertTrue(invite().isAlwaysOnTop());
                assertFalse(invite().getFocusableWindowState() || invite().isAutoRequestFocus());
                assertTrue(scope().contains("不发代码"));
                assertTrue(action("coach-send").getText().contains("思路"));
                capture(invite(), "coach-caret");
                panel.onSignal(new Practice.Signal("demo", TICK), t + 155_000);
                assertEquals(1, speech.texts.size());
                assertTrue(speech.texts.getFirst().contains("第一步"));
                assertTrue(requests.isEmpty());
                panel.onSignal(new Practice.Signal("demo", BLUR), t + 155_001);
                action("coach-send").doClick(0);
                return null;
            });
            var sent = requests.poll(3, TimeUnit.SECONDS);
            assertNotNull(sent);
            String prompt = sent.getMessages().get(1).getContent();
            assertTrue(prompt.contains("找思路") && prompt.contains("demo"));
            assertFalse(prompt.contains("private-template"));
            await(() -> action("coach-next") != null);
            edt(() -> {
                assertEquals(2, speech.texts.size());
                assertEquals(component(invite(), "coach-text", JTextArea.class).getText(), speech.texts.getLast());
                action("coach-next").doClick(0);
                assertEquals(3, speech.texts.size());
                controller.setMuted(true);
                action("coach-next").doClick(0);
                assertEquals(3, speech.texts.size());
                action("done").doClick(0);
                panel.manualReviewAction().run();
                assertTrue(invite().isShowing());
                assertEquals(3, speech.texts.size());
                assertTrue(requests.isEmpty());
                assertTrue(speech.texts.stream().noneMatch(s -> s.contains("private") || s.contains("demo")));
                return null;
            });
        }
    }

    @Test void manualAndLocalSpeechRespectSettingsAndLateRepliesDoNotInterrupt() throws Exception {
        var replies = new LinkedBlockingQueue<AiStreamListener>();
        var speech = new SilentSpeech();
        try (var controller = speech.controller()) {
            edt(() -> {
                owner = new JFrame();
                owner.setBounds(100, 240, 120, 120);
                owner.setVisible(true);
                panel = new CoachWindow(owner, () -> controller, () -> false,
                        new HintSession(SwingUtilities::invokeLater, () -> (request, listener) -> replies.add(listener)), temp);
                panel.onSignal(new Practice.Signal("demo", START_SYNC), now());
                panel.onSignal(new Practice.Signal("demo", ACTIVE), now());
                panel.onSignal(new Practice.Signal("demo", SOURCE, "private"), now());
                panel.manualReviewAction().run();
                assertEquals(1, speech.texts.size(), "An explicit request does not depend on the pet's idle pose");
                assertTrue(speech.texts.getFirst().contains("疏漏"));
                var previous = action("coach-send");
                panel.onSignal(new Practice.Signal("demo", EDIT), now());
                assertFalse(invite().isShowing());
                assertTrue(speech.active.isCancelled());
                panel.onSignal(new Practice.Signal("demo", SOURCE, "revision"), now());
                panel.manualReviewAction().run();
                previous.doClick(0);
                assertNotNull(action("coach-send"));
                action("coach-send").doClick(0);
                controller.speakText("另一条消息。");
                return null;
            });
            var older = replies.poll(3, TimeUnit.SECONDS);
            assertNotNull(older);
            older.onError(new IllegalArgumentException());
            await(() -> action("coach-next") != null);
            edt(() -> {
                assertEquals("另一条消息。", speech.texts.getLast());
                assertFalse(speech.active.isCancelled());
                capture(invite(), "coach-general");
                action("coach-next").doClick(0);
                assertEquals(4, speech.texts.size(), "Requested local fallback is spoken");
                action("done").doClick(0);
                panel.open();
                button("local").doClick(0);
                assertEquals(5, speech.texts.size());
                button("aloud").doClick(0);
                assertTrue(speech.active.isCancelled());
                button("next").doClick(0);
                panel.manualReviewAction().run();
                assertTrue(invite().isShowing());
                assertEquals(5, speech.texts.size());
                assertTrue(speech.texts.stream().noneMatch(s -> s.contains("private") || s.contains("revision")));
                assertTrue(replies.isEmpty());
                return null;
            });
        }
    }

    @Test void manualCardCanDeferAndOnlyKeepsTheInitialTransferToThePet() throws Exception {
        var speech = new SilentSpeech();
        try (var controller = speech.controller()) {
            edt(() -> {
                owner = new JFrame();
                owner.setBounds(200, 100, 120, 120);
                owner.setVisible(true);
                panel = new CoachWindow(owner, () -> controller, () -> true,
                        new HintSession(SwingUtilities::invokeLater, () -> { throw new AssertionError(); }), temp);
                panel.onSignal(new Practice.Signal("demo", START), now());
                panel.onSignal(new Practice.Signal("demo", ACTIVE), now());
                panel.onSignal(new Practice.Signal("demo", BLUR), now());
                panel.manualReviewAction().run();
                action("later").doClick(0);
                long t = now();
                panel.onSignal(new Practice.Signal("demo", ACTIVE), t);
                panel.onSignal(new Practice.Signal("demo", EDIT), t);
                panel.onSignal(new Practice.Signal("demo", TICK), t + 20_000);
                assertFalse(invite().isShowing());
                assertTrue(component(panel, "status", JLabel.class).getText().contains("暂不打扰"));
                panel.onSignal(new Practice.Signal("demo", BLUR), t + 21_000);
                panel.manualReviewAction().run();
                panel.onSignal(new Practice.Signal("demo", ACTIVE), t + 22_000);
                assertTrue(invite().isShowing());
                assertFalse(speech.active.isCancelled());
                panel.onSignal(new Practice.Signal("demo", BLUR), t + 23_000);
                assertTrue(speech.active.isCancelled());
                assertEquals(2, speech.texts.size());
                return null;
            });
            await(() -> !invite().isShowing());
        }
    }

    @Test void oldCodeAndLateAnswersCannotReviveAQuickRequest() throws Exception {
        var replies = new LinkedBlockingQueue<AiStreamListener>();
        edt(() -> {
            owner = new JFrame();
            owner.setBounds(200, 100, 120, 120);
            owner.setVisible(true);
            panel = new CoachWindow(owner, () -> null, () -> true,
                    new HintSession(SwingUtilities::invokeLater, () -> (request, listener) -> replies.add(listener)), temp);
            panel.onSignal(new Practice.Signal("demo", START_SYNC), now());
            panel.onSignal(new Practice.Signal("demo", ACTIVE), now());
            panel.onSignal(new Practice.Signal("demo", SOURCE, "private"), now());
            area("snippet").setText("redacted");
            panel.onSignal(new Practice.Signal("demo", SOURCE, "fresh-private"), now());
            panel.manualReviewAction().run();
            assertTrue(scope().contains("不发代码"));
            assertEquals("redacted", area("snippet").getText());
            action("coach-send").doClick(0);
            return null;
        });
        var late = replies.poll(3, TimeUnit.SECONDS);
        assertNotNull(late);
        edt(() -> {
            panel.onSignal(new Practice.Signal("demo", HIDDEN), now());
            assertFalse(invite().isShowing());
            assertTrue(area("snippet").getText().isEmpty());
            panel.onSignal(new Practice.Signal("demo", ACTIVE), now());
            panel.onSignal(new Practice.Signal("demo", SOURCE, "new"), now());
            panel.manualReviewAction().run();
            assertTrue(scope().contains("不发代码"), "Tab changes cannot silently restore redactions");
            return null;
        });
        late.onToken("{\"topic\":\"TRACE\",\"line\":0}");
        late.onComplete();
        edt(() -> {
            assertTrue(invite().isShowing() && action("coach-send") != null);
            assertNull(action("coach-next"));
            panel.onSignal(new Practice.Signal("demo", RUN), now());
            assertFalse(invite().isShowing());
            assertTrue(replies.isEmpty());
            return null;
        });
    }

    private final class SilentSpeech implements AssistantSpeechService {
        final java.util.List<String> texts = new java.util.ArrayList<>();
        CompletableFuture<Void> active;

        ChatSpeechController controller() {
            var neutral = new VoiceProfile("test", temp.resolve("fixture"), "offline", "zh");
            var profiles = new VoiceProfileRegistry(java.util.Map.of(SpeechEmotion.NEUTRAL, neutral), s -> {}, true);
            return new ChatSpeechController(this, profiles, true, s -> fail(s));
        }

        public CompletableFuture<Void> speak(String text, VoiceProfile profile) {
            texts.add(text);
            return active = new CompletableFuture<>();
        }

        public void stop() { if (active != null) active.cancel(false); }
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

    private JButton action(String name) { return component(invite(), name, JButton.class); }
    private String scope() { return component(invite(), "scope", JLabel.class).getText(); }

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
