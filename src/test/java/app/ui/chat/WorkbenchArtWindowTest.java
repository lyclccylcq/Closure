package app.ui.chat;

import app.service.ChatService;
import app.ui.UiFonts;
import javafx.embed.swing.JFXPanel;
import javafx.embed.swing.SwingFXUtils;
import javafx.scene.control.*;
import javafx.scene.image.ImageView;
import javafx.scene.paint.Color;
import javafx.scene.paint.LinearGradient;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import javax.imageio.ImageIO;
import java.nio.file.*;
import java.util.List;
import java.util.concurrent.TimeUnit;
import static app.ui.chat.ChatWindowLifecycleTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real workbench scenes with isolated synthetic conversations and no external services. */
@EnabledIfSystemProperty(named="closure.nativeWorkbenchArtTest",matches="true")
class WorkbenchArtWindowTest {
    @Test void aNewMessageCanBeHitTestedBeforeTheFirstLayout() throws Exception {
        swing(() -> new JFXPanel());
        fx(() -> {
            for (int width : List.of(90, 200)) {
                var message = new app.chat.model.ChatMessage(app.chat.model.MessageRole.USER, "新消息");
                var row = new MessageBubble(message);
                var bubble = (Label) row.lookup(".user-message-bubble");
                assertEquals(16, ((javafx.scene.shape.Polygon) bubble.getShape()).getPoints().size());
                assertDoesNotThrow(() -> { row.getBoundsInLocal(); });
                bubble.resize(width, 44);
                assertEquals(width, bubble.getShape().getLayoutBounds().getWidth(), 0.01);
            }
            return null;
        });
    }

    @Test void persistentWorkbenchShowsQuickActionsAndKeepsTheCurrentDraft(
            @org.junit.jupiter.api.io.TempDir Path temp) throws Exception {
        try (var registry = new app.memory.Conversations(temp, () -> null)) {
            registry.read(store -> {
                store.ensure("planner", "下周的日程安排", "");
                store.ensure("review", "项目改动清单", "");
                store.ensure("active", "采购计划", "");
                store.putSetting("active-session", "active");
                store.begin("active", "turn", "这周工作室还缺哪些东西？");
                String reply = "博士，清单已经整理好了。\n\n先补两盒打印纸和一卷标签纸，备用电池还够用。";
                store.finish("turn", "{}", reply, reply, "NEUTRAL", store.version(), true, List.of());
                store.draft("active", "把标签纸也加到采购单里吧。");
                return null;
            }).get(5, TimeUnit.SECONDS);
            var window = swing(() -> {
                var owner = new WorkbenchWindow(registry, null, false, app.character.CharacterActivityListener.NONE);
                owner.setVisible(true);
                return owner;
            });
            try {
                window.whenReady().get(12, TimeUnit.SECONDS);
                var frame = app.character.animation.sprite.SpriteModel.local().frame("idle", 0);
                swing(() -> { window.showPetFrame(frame); return null; });
                var view = fx(() -> (WorkbenchView) ((JFXPanel) window.getContentPane()).getScene().getRoot());
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
                while (!fx(() -> view.lookup(".workbench-assistant-message") != null
                        && view.lookup("#workbench-mascot") != null)) {
                    assertTrue(System.nanoTime() < deadline, "Local conversation and companion reached the view");
                    Thread.sleep(20);
                }
                fx(() -> {
                    view.applyCss();
                    view.layout();
                    assertNotNull(view.lookup("#workbench-more"));
                    for (String id : List.of("workbench-memory", "workbench-reset-watch")) {
                        Button button = (Button) view.lookup("#" + id);
                        assertNotNull(button.getGraphic());
                        assertFalse(button.getText().isBlank());
                    }
                    var editor = (TextArea) view.lookup("#workbench-editor");
                    assertEquals("把标签纸也加到采购单里吧。", editor.getText());
                    Path output = Files.createDirectories(Path.of("target/workbench-art"));
                    ImageIO.write(SwingFXUtils.fromFXImage(view.snapshot(null,null),null),
                            "png", output.resolve("workbench-conversation.png").toFile());
                    var summary = (ToggleButton) view.lookup("#workbench-toggle-summary");
                    double width = editor.getWidth();
                    summary.fire();
                    ImageIO.write(SwingFXUtils.fromFXImage(view.snapshot(null,null),null),
                            "png", output.resolve("workbench-summary.png").toFile());
                    assertEquals(width, editor.getWidth(), .5);
                    summary.fire();
                    var sidebar = (ToggleButton) view.lookup("#workbench-toggle-navigation");
                    sidebar.fire();
                    var quick = (Button) view.lookup("#workbench-quick-add");
                    assertTrue(quick.isVisible() && quick.isManaged());
                    assertEquals("新会话", quick.getAccessibleText());
                    sidebar.fire();
                    assertFalse(quick.isManaged());
                    assertEquals("把标签纸也加到采购单里吧。", editor.getText());
                    return null;
                });
                swing(() -> { window.setSize(900, 600); return null; });
                while (fx(() -> view.getWidth() > 900)) {
                    assertTrue(System.nanoTime() < deadline, "Window reached its minimum width");
                    Thread.sleep(20);
                }
                fx(() -> {
                    ((ToggleButton) view.lookup("#workbench-toggle-summary")).fire();
                    view.applyCss();
                    view.layout();
                    return null;
                });
                fx(() -> {
                    view.applyCss();
                    view.layout();
                    var editor = (TextArea) view.lookup("#workbench-editor");
                    assertTrue(editor.getWidth() > 100, "Keep a usable editor with both panels and pet");
                    for (String style : List.of(".workbench-user-message", ".workbench-assistant-message")) {
                        Label message = (Label) view.lookup(style);
                        var rendered = (javafx.scene.text.Text) message.lookup(".text");
                        assertEquals(message.getText(), rendered.getText(), "The transcript should wrap without truncation");
                    }
                    var hint = (Label) view.lookup(".workbench-shortcut");
                    assertTrue(hint.getText().contains("Shift"), "Sharing the dock leaves room for the full shortcut");
                    var send = view.lookup("#workbench-send");
                    var dock = view.lookup("#workbench-pet-dock");
                    assertFalse(send.localToScene(send.getBoundsInLocal()).intersects(dock.localToScene(dock.getBoundsInLocal())));
                    ImageIO.write(SwingFXUtils.fromFXImage(view.snapshot(null,null),null), "png",
                            Path.of("target/workbench-art/workbench-compact.png").toFile());
                    var panels = (SplitPane) view.lookup(".workbench-panels");
                    panels.setDividerPositions(.46);
                    view.layout();
                    assertFalse(hint.getText().contains("Shift"), "Shorten the hint after widening the summary");
                    assertTrue(editor.getWidth() > 100);
                    assertEquals("把标签纸也加到采购单里吧。", editor.getText());
                    return null;
                });
            } finally { swing(() -> { window.dispose(); return null; }); }
        }
    }

    @Test void themeHasGraphicButtonsBlueCyanSelectionAndSeparateOptionalEffects() throws Exception {
        var client=new Client();
        WorkbenchWindow window=swing(()->{var value=new WorkbenchWindow(()->new ChatService(client));value.setVisible(true);return value;});
        try {
            window.whenReady().get(12,TimeUnit.SECONDS);
            fx(()->{
                var view=(WorkbenchView)((JFXPanel)window.getContentPane()).getScene().getRoot();
                var local=WorkbenchAssets.local();
                for(String id:List.of("workbench-new-session","workbench-project-entry","workbench-toggle-navigation","workbench-send","workbench-settings"))
                    assertNotNull(((ButtonBase)view.lookup("#"+id)).getGraphic(),id);
                if(local.path("new-session").isPresent())assertEquals(local.path("new-session").orElseThrow(),Path.of(java.net.URI.create(WorkbenchTheme.NEW_SESSION.getUrl())));
                assertEquals(UiFonts.DEFAULT_FAMILY,((Label)view.lookup(".workbench-title")).getFont().getFamily());
                var brand=(Label)view.lookup(".workbench-brand");
                assertTrue(brand.getTextFill() instanceof Color);
                assertTrue(contrast((Color)brand.getTextFill(),Color.web("#201b36"))>=4.5,"Logo text remains legible against its background");
                var logo=(ImageView)view.lookup("#workbench-logo");assertNotNull(logo.getEffect());assertTrue(logo.getFitWidth()>=24);
                assertNull(view.lookup("#workbench-toggle-sounds"));
                var settings=(Button)view.lookup("#workbench-settings");
                assertTrue(settings.getGraphic() instanceof ImageView);
                assertEquals(local.path("settings-bat").orElseThrow(),Path.of(java.net.URI.create(((ImageView)settings.getGraphic()).getImage().getUrl())));
                var absent=new WorkbenchAssets(Path.of(System.getProperty("java.io.tmpdir"),"closure-missing-theme-"+java.util.UUID.randomUUID()));
                assertTrue(WorkbenchTheme.settingsIcon(absent) instanceof javafx.scene.layout.StackPane);
                for (String role : List.of("memory", "reset-watch", "read-only")) {
                    assertInstanceOf(javafx.scene.layout.StackPane.class, WorkbenchTheme.accent(absent, role));
                }
                var send = (Button) view.lookup("#workbench-send");
                assertEquals("发送", send.getAccessibleText());
                assertTrue(send.isDisabled());
                assertInstanceOf(javafx.scene.shape.Polygon.class, send.getShape());
                assertInstanceOf(javafx.scene.shape.Polygon.class, ((Button)view.lookup("#workbench-new-session")).getShape());
                assertInstanceOf(javafx.scene.shape.Polygon.class,
                        ((javafx.scene.layout.Region)view.lookup(".workbench-composer-surface")).getShape());
                var sessions=(ListView<?>)view.lookup("#workbench-sessions");
                view.applyCss();view.layout();
                var cell=(ListCell<?>)sessions.lookup(".list-cell:filled:selected");assertNotNull(cell);
                assertNotNull(cell.getGraphic());
                assertTrue(cell.getGraphic().isVisible());
                assertTrue(cell.getBackground().getFills().stream().anyMatch(fill->fill.getFill() instanceof LinearGradient gradient
                        && gradient.getStops().stream().anyMatch(stop->stop.getColor().equals(Color.web("#3b70d0")))));
                assertTrue(cell.getBorder().getStrokes().stream().anyMatch(stroke->stroke.getTopStroke().equals(Color.web("#35e0d0b3"))));
                var editor=(TextArea)view.lookup("#workbench-editor");
                editor.setText("博士，今天的采购费还够吗？");
                assertFalse(send.isDisabled());
                editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED,"","",KeyCode.ENTER,false,false,false,false));
                return null;
            });
            client.take().finish("博士，点一下我就能查账，今天的开销和余额一起报给你。");
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);
            // A completed model response can precede insertion of the first JavaFX message row.
            while (!fx(() -> {
                var view = ((JFXPanel) window.getContentPane()).getScene().getRoot();
                return view.lookup(".workbench-assistant-message") instanceof Label reply
                        && reply.getText().contains("一起报给你");
            })) {
                assertTrue(System.nanoTime()<deadline,"Chat result reached the themed window");Thread.sleep(20);
            }
            // Use the already installed frame, without constructing a second renderer.
            var frame=app.character.animation.sprite.SpriteModel.local().frame("idle",0);
            swing(()->{window.showPetFrame(frame);return null;});
            window.showPetBubble("博士，今天消耗了约0.1美元；估算余额还有约8.9美元。",javafx.util.Duration.seconds(20));
            fx(()->{
                var view=(WorkbenchView)((JFXPanel)window.getContentPane()).getScene().getRoot();
                view.applyCss();view.layout();
                assertNull(view.lookup("#workbench-account-summary")); assertNull(view.lookup("#workbench-account-title"));
                var row = view.lookup(".assistant-message-row");
                assertNotNull(row);
                var avatar = assertInstanceOf(ImageView.class, row.lookup("ImageView"));
                assertTrue(avatar.isVisible() && avatar.getImage().getUrl().endsWith("/images/closure-chibi.png"));
                assertNotNull(((ImageView)view.lookup("#workbench-mascot")).getImage());
                Path output=Path.of("target/workbench-art");Files.createDirectories(output);
                ImageIO.write(SwingFXUtils.fromFXImage(view.snapshot(null,null),null),"png",output.resolve("workbench-ledger.png").toFile());
                return null;
            });
            System.out.println("CLOSURE_WORKBENCH_ART_NATIVE_PASS selectedBlueCyan=true icons=true simplifiedChineseFont=true noUiSounds=true batSettings=true logoContrast=true batFallback=true textReport=true bottomSettings=true");
        } finally { swing(()->{window.dispose();return null;}); }
    }    private static double contrast(Color first,Color second) {double a=luminance(first),b=luminance(second);return (Math.max(a,b)+.05)/(Math.min(a,b)+.05);}
    private static double luminance(Color color) {double[] rgb={color.getRed(),color.getGreen(),color.getBlue()};for(int i=0;i<3;i++)rgb[i]=rgb[i]<=.04045?rgb[i]/12.92:Math.pow((rgb[i]+.055)/1.055,2.4);return .2126*rgb[0]+.7152*rgb[1]+.0722*rgb[2];}

}
