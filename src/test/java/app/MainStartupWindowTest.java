package app;

import app.character.animation.AnimationController;
import app.character.animation.AnimationType;
import app.service.AssistantSpeechService;
import app.service.ChatSpeechController;
import app.ui.PetWindow;
import app.ui.chat.WorkbenchWindow;
import app.voice.VoiceProfileRegistry;
import app.voice.model.SpeechEmotion;
import app.voice.model.VoiceProfile;
import javafx.application.Platform;
import javafx.embed.swing.JFXPanel;
import javafx.embed.swing.SwingFXUtils;
import javafx.scene.control.Button;
import javafx.scene.control.ListView;
import javafx.scene.control.TextArea;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import javax.imageio.ImageIO;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Window;
import java.awt.event.MouseEvent;
import java.awt.event.WindowEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named="closure.nativeMainStartupTest",matches="true")
class MainStartupWindowTest {
    @Test
    void desktopClicksFollowLocalMidnightAndMuteWithoutOpeningLambda() throws Exception {
        Main.preparePetModel();
        var date = new AtomicReference<>(LocalDate.of(2026, 12, 24));
        PetWindow pet = swing(PetWindow::startupSmokeWindow);
        var animations = swing(() -> (AnimationController) field(pet, "animationController"));
        var spoken = new ArrayList<String>();
        var actions = new ArrayList<AnimationType>();
        var profiles = new VoiceProfileRegistry(Map.of(SpeechEmotion.NEUTRAL,
                new VoiceProfile("synthetic", Path.of("unused-reference.wav"), "示例", "zh")), message -> {}, true);
        var speech = new ChatSpeechController(new AssistantSpeechService() {
            @Override public CompletableFuture<Void> speak(String text, VoiceProfile profile) {
                throw new AssertionError("Desktop taps must use the fixed phrase path");
            }
            @Override public CompletableFuture<Void> speakFixedPhrase(String text, VoiceProfile profile) {
                spoken.add(text);
                actions.add(animations.currentAnimation());
                return CompletableFuture.completedFuture(null);
            }
            @Override public void stop() {}
        }, profiles, true, message -> {});
        try {
            swing(() -> {
                var clock = PetWindow.class.getDeclaredField("interactionDate");
                clock.setAccessible(true);
                clock.set(pet, (Supplier<LocalDate>) date::get);
                var voice = PetWindow.class.getDeclaredField("speechController");
                voice.setAccessible(true);
                voice.set(pet, speech);
                pet.setVisible(true);
                return null;
            });
            pet.firstPaint().get(10, TimeUnit.SECONDS);
            String eve = clickAndReadBubble(pet);
            assertTrue(eve.contains("平安夜快乐"));
            assertEquals(List.of(eve), spoken);
            speech.setMuted(true);
            String muted = clickAndReadBubble(pet);
            assertTrue(muted.contains("平安夜"));
            assertNotEquals(eve, muted);
            assertEquals(List.of(eve), spoken);
            speech.setMuted(false);
            date.set(LocalDate.of(2026, 12, 25));
            String christmas = clickAndReadBubble(pet);
            assertTrue(christmas.contains("圣诞快乐"));
            date.set(LocalDate.of(2026, 12, 26));
            String ordinary = clickAndReadBubble(pet);
            var dailyLines = Arrays.asList((String[]) field(pet, "INTERACTION_BUBBLE_LINES"));
            assertTrue(dailyLines.contains(ordinary));
            assertEquals(List.of(eve, christmas, ordinary), spoken);
            assertEquals(List.of(AnimationType.HAPPY, AnimationType.HAPPY, AnimationType.TAP), actions);
            date.set(LocalDate.of(2027, 2, 6));
            String spring = clickAndReadBubble(pet);
            assertTrue(spring.contains("春节"));
            speech.setMuted(true);
            String quietSpring = clickAndReadBubble(pet);
            assertTrue(quietSpring.contains("春节"));
            assertNotEquals(spring, quietSpring);
            speech.setMuted(false);
            date.set(LocalDate.of(2027, 4, 5));
            String qingming = clickAndReadBubble(pet);
            assertTrue(qingming.contains("清明"));
            assertEquals(List.of(eve, christmas, ordinary, spring, qingming), spoken);
            assertEquals(List.of(AnimationType.HAPPY, AnimationType.TAP), actions.subList(3, actions.size()));
            date.set(LocalDate.of(2028, 10, 1));
            String october = clickAndReadBubble(pet);
            assertTrue(dailyLines.contains(october));
            assertEquals(october, spoken.getLast());
            assertEquals(AnimationType.TAP, actions.getLast());
            date.set(LocalDate.of(2020, 10, 1));
            String moon = clickAndReadBubble(pet);
            assertTrue(moon.contains("中秋"));
            assertEquals(moon, spoken.getLast());
            assertEquals(AnimationType.HAPPY, actions.getLast());
            assertNull(swing(() -> field(pet, "workbenchWindow")));
        } finally {
            swing(() -> { pet.dispose(); return null; });
            speech.close();
        }
    }

    private static String clickAndReadBubble(PetWindow pet) throws Exception {
        swing(() -> { clickPet(pet, 1); return null; });
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            Object bubble = swing(() -> field(pet, "interactionClickTimer") == null
                    ? field(pet, "speechBubbleWindow") : null);
            if (bubble != null) {
                String text = fx(() -> {
                    var stage = (javafx.stage.Stage) field(bubble, "stage");
                    var stream = (javafx.animation.Timeline) field(bubble, "streamTimeline");
                    if (!stage.isShowing() || stream.getStatus() != javafx.animation.Animation.Status.STOPPED) return null;
                    return ((javafx.scene.control.Label) field(bubble, "speechLabel")).getText();
                });
                if (text != null) return text;
            }
            Thread.sleep(30);
        }
        throw new AssertionError("Timed out waiting for the complete desktop caption");
    }

    @Test
    void startupCreatesOnlyThePetAndBothGesturesShareLambda() throws Exception {
        var profiles=new VoiceProfileRegistry(Map.of(SpeechEmotion.NEUTRAL,
                new VoiceProfile("synthetic",Path.of("unused-reference.wav"),"示例","zh")),message -> {},true);
        var spoken=new AtomicInteger();
        var speech=new ChatSpeechController(new AssistantSpeechService(){
            @Override public CompletableFuture<Void> speak(String text,VoiceProfile profile){
                spoken.incrementAndGet(); return CompletableFuture.completedFuture(null);
            }
            @Override public void stop(){}
        },profiles,true,message -> {});
        var created=new AtomicInteger();
        Main.preparePetModel();
        PetWindow pet=swing(() -> {
            PetWindow window=PetWindow.startupSmokeWindow(() -> {
                created.incrementAndGet();
                return WorkbenchWindow.startupSmokeWindow(speech);
            });
            var field=PetWindow.class.getDeclaredField("speechController");
            field.setAccessible(true);
            field.set(window,speech);
            assertFalse(window.firstPaint().isDone());
            window.setVisible(true);
            return window;
        });
        try{
            pet.firstPaint().get(10, TimeUnit.SECONDS);
            swing(() -> {
                assertTrue(pet.isShowing());
                assertEquals(new Dimension(200, 200), pet.getSize());
                Component panel = pet.getContentPane().getComponent(0);
                assertEquals(pet.getSize(), panel.getPreferredSize());
                assertEquals(pet.getSize(), panel.getSize());
                assertEquals(0,created.get());
                assertFalse(Arrays.stream(Window.getWindows()).anyMatch(WorkbenchWindow.class::isInstance),
                        "Startup must not even construct a hidden workbench");
                assertNull(field(pet,"workbenchWindow"));
                openContextMenu(pet);
                assertEquals(0,created.get(),"Showing the pet menu must not create a workbench");
                JPopupMenu menu=(JPopupMenu)field(pet,"popupMenu");
                assertTrue(menu.isShowing());
                assertNotNull(workbenchItem(menu).getIcon());
                var mute = Arrays.stream(menu.getComponents())
                        .filter(c -> "pet-mute".equals(c.getName()))
                        .map(javax.swing.JCheckBoxMenuItem.class::cast).findFirst().orElseThrow();
                assertEquals("静音模式", mute.getText());
                assertTrue(mute.isEnabled() && mute.isShowing() && !mute.isSelected());
                mute.doClick(0);
                assertTrue(mute.isSelected());
                assertFalse(speech.isAutoSpeakEnabled());
                speech.speakFixedPhrase("触碰");
                assertEquals(0, spoken.get());
                menu.setVisible(false);
                clickPet(pet, 1);
                assertNotNull(field(pet, "interactionClickTimer"));
                assertEquals(0, created.get(), "Single click must only schedule the interaction bubble");
                clickPet(pet, 2);
                assertNull(field(pet, "interactionClickTimer"), "Double click cancels the interaction bubble");
                assertEquals(1, created.get());
                return null;
            });
            WorkbenchWindow workbench=swing(() -> (WorkbenchWindow)field(pet,"workbenchWindow"));
            assertNotNull(workbench);
            workbench.whenReady().get(10,TimeUnit.SECONDS);
            swing(() -> {
                assertEquals(1,created.get());
                assertTrue(workbench.isShowing());
                assertFalse(pet.isAlwaysOnTop());
                assertFalse(pet.isShowing());
                assertEquals("Closure · Lambda", workbench.getTitle());
                assertSame(speech,workbench.speechController());
                workbench.speechController().speakText("工作台");
                assertFalse(speech.isAutoSpeakEnabled());
                assertEquals(0, spoken.get());
                return null;
            });
            fx(() -> {
                var root=((JFXPanel)workbench.getContentPane()).getScene().getRoot();
                assertEquals("Lambda 会话", root.lookup("#workbench-sessions").getAccessibleText());
                ((Button)root.lookup("#workbench-new-session")).fire();
                assertEquals(2,((ListView<?>)root.lookup("#workbench-sessions")).getItems().size());
                ((TextArea)root.lookup("#workbench-editor")).setText("双击打开，从菜单回来，草稿还在。");
                root.applyCss(); root.layout();
                Path directory=Path.of(System.getProperty("closure.startupEvidence","target/startup"));
                Files.createDirectories(directory);
                assertTrue(ImageIO.write(SwingFXUtils.fromFXImage(root.snapshot(null,null),null),
                        "png",directory.resolve("lambda-from-double-click.png").toFile()));
                return null;
            });
            swing(() -> {
                workbench.dispatchEvent(new WindowEvent(workbench,WindowEvent.WINDOW_CLOSING));
                assertFalse(workbench.isVisible());
                return null;
            });
            swing(() -> {
                openContextMenu(pet);
                JPopupMenu menu=(JPopupMenu)field(pet,"popupMenu");
                assertTrue(menu.isShowing());
                var mute = Arrays.stream(menu.getComponents())
                        .filter(c -> "pet-mute".equals(c.getName()))
                        .map(javax.swing.JCheckBoxMenuItem.class::cast).findFirst().orElseThrow();
                assertTrue(mute.isSelected());
                mute.doClick(0);
                assertTrue(speech.isAutoSpeakEnabled());
                workbenchItem(menu).doClick();
                menu.setVisible(false);
                assertSame(workbench,field(pet,"workbenchWindow"));
                assertEquals(1, Arrays.stream(Window.getWindows()).filter(WorkbenchWindow.class::isInstance).count());
                assertTrue(workbench.isShowing());
                assertEquals(1,created.get());
                return null;
            });
            fx(() -> {
                var root=((JFXPanel)workbench.getContentPane()).getScene().getRoot();
                assertEquals(2,((ListView<?>)root.lookup("#workbench-sessions")).getItems().size());
                assertEquals("双击打开，从菜单回来，草稿还在。",
                        ((TextArea)root.lookup("#workbench-editor")).getText());
                return null;
            });
            assertEquals(0,spoken.get());
            System.out.println("CLOSURE_PET_MENU_STARTUP_NATIVE_PASS petOnly=true noHiddenWorkbench=true"
                    + " doubleClickCreates=true menuRestores=true sameWindow=true sessions=true sharedSpeech=true noGeneration=true");
        }finally{
            swing(() -> { pet.dispose(); return null; });
            fx(() -> null);
            speech.close();
        }
    }

    @Test void quietMenuIsReachableAtTheEdgeAndDoesNotChangeMuteOrOpenLambda() throws Exception {
        Main.preparePetModel();
        var pet = swing(() -> {
            var owner = PetWindow.startupSmokeWindow(() -> { throw new AssertionError("No workbench"); });
            var bounds = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
            owner.setLocation(bounds.x + bounds.width - 125,bounds.y + bounds.height - 125);
            owner.setVisible(true);
            return owner;
        });
        try {
            pet.firstPaint().get(10,TimeUnit.SECONDS);
            swing(() -> {
                openContextMenu(pet);
                var menu = (JPopupMenu)field(pet,"popupMenu");
                var quiet = (javax.swing.JMenu)field(pet,"quietMenu");
                var mute = (javax.swing.JCheckBoxMenuItem)field(pet,"muteItem");
                assertTrue(quiet.isShowing() && quiet.isEnabled());
                assertEquals("免打扰",quiet.getText());
                quiet.setPopupMenuVisible(true);
                var sub = quiet.getPopupMenu();
                assertTrue(sub.isShowing());
                var area = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
                assertTrue(area.contains(new java.awt.Rectangle(sub.getLocationOnScreen(),sub.getSize())),
                        "An edge submenu may not extend beyond the screen");
                var image = new java.awt.image.BufferedImage(sub.getWidth(),sub.getHeight(),java.awt.image.BufferedImage.TYPE_INT_ARGB);
                var g = image.createGraphics();
                try { sub.printAll(g); } finally { g.dispose(); }
                ImageIO.write(image,"png",Path.of("target","quiet-menu.png").toFile());
                item(sub,"pet-quiet-25").doClick(0);
                assertTrue(quiet.getText().contains("至 "));
                assertFalse(((app.character.DesktopRoamingController)field(pet,"roamingController")).isEnabled());
                item(sub,"pet-quiet-60").doClick(0);
                var state = (app.reminder.QuietHours)field(pet,"quiet");
                assertTrue(state.settings().until() - System.currentTimeMillis() > 59 * 60_000);
                item(sub,"pet-quiet-manual").doClick(0);
                assertEquals("免打扰 · 已开启",quiet.getText());
                assertFalse(mute.isSelected());
                mute.doClick(0);
                item(sub,"pet-quiet-resume").doClick(0);
                assertTrue(mute.isSelected());
                assertTrue(((app.character.DesktopRoamingController)field(pet,"roamingController")).isEnabled());
                assertFalse(item(sub,"pet-quiet-resume").isEnabled());
                assertNull(field(pet,"workbenchWindow"));
                menu.setVisible(false);
                return null;
            });
        } finally {
            swing(() -> { pet.dispose(); return null; });
        }
    }

    private static JMenuItem item(JPopupMenu menu,String id) {
        return Arrays.stream(menu.getComponents()).filter(c -> id.equals(c.getName()))
                .map(JMenuItem.class::cast).findFirst().orElseThrow();
    }

    private static void openContextMenu(PetWindow pet) throws Exception{
        Component panel=(Component)field(pet,"petAnimationPanel");
        panel.dispatchEvent(new MouseEvent(panel,MouseEvent.MOUSE_PRESSED,System.currentTimeMillis(),0,
                90,100,pet.getX()+90,pet.getY()+100,1,true,MouseEvent.BUTTON3));
    }

    private static void clickPet(PetWindow pet, int count) throws Exception {
        Component panel = (Component) field(pet, "petAnimationPanel");
        for (int event : new int[]{MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED}) {
            panel.dispatchEvent(new MouseEvent(panel, event, System.currentTimeMillis(), 0,
                    90, 100, pet.getX() + 90, pet.getY() + 100, count, false, MouseEvent.BUTTON1));
        }
    }

    private static JMenuItem workbenchItem(JPopupMenu menu){
        var items = Arrays.stream(menu.getComponents()).filter(JMenuItem.class::isInstance).map(JMenuItem.class::cast).toList();
        assertTrue(items.stream().noneMatch(item -> "通讯".equals(item.getText()) || "工作台".equals(item.getText())));
        var matches = items.stream().filter(item -> "Lambda".equals(item.getText())).toList();
        assertEquals(1, matches.size());
        return matches.getFirst();
    }

    private static Object field(Object object,String name) throws Exception{
        var field=object.getClass().getDeclaredField(name);field.setAccessible(true);return field.get(object);
    }

    private static <T> T fx(Callable<T> action) throws Exception{
        var task=new FutureTask<>(action);Platform.runLater(task);return task.get(10,TimeUnit.SECONDS);
    }

    private static <T> T swing(Callable<T> action) throws Exception{
        var task=new FutureTask<>(action);SwingUtilities.invokeLater(task);return task.get(15,TimeUnit.SECONDS);
    }
}
