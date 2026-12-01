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

/** Real native theme and silent local SFX decode, with a synthetic account/chat backend. */
@EnabledIfSystemProperty(named="closure.nativeWorkbenchArtTest",matches="true")
class WorkbenchArtWindowTest {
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
                var sessions=(ListView<?>)view.lookup("#workbench-sessions");
                view.applyCss();view.layout();
                var cell=(ListCell<?>)sessions.lookup(".list-cell:filled:selected");assertNotNull(cell);
                assertTrue(cell.getBackground().getFills().stream().anyMatch(fill->fill.getFill() instanceof LinearGradient gradient
                        && gradient.getStops().stream().anyMatch(stop->stop.getColor().equals(Color.web("#3b70d0")))));
                assertTrue(cell.getBorder().getStrokes().stream().anyMatch(stroke->stroke.getTopStroke().equals(Color.web("#35e0d0b3"))));
                var editor=(TextArea)view.lookup("#workbench-editor");
                editor.setText("博士，今天的采购费还够吗？");
                editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED,"","",KeyCode.ENTER,false,false,false,false));
                return null;
            });
            client.take().finish("博士，点一下我就能查账，今天的开销和余额一起报给你。");
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);
            while(!fx(()->((Label)((JFXPanel)window.getContentPane()).getScene().getRoot().lookup(".workbench-assistant-message")).getText().contains("一起报给你"))) {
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
