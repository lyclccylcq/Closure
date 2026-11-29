package app.ui.chat;

import app.service.ChatService;
import app.ui.UiFonts;
import javafx.embed.swing.JFXPanel;
import javafx.embed.swing.SwingFXUtils;
import javafx.scene.control.*;
import javafx.scene.image.ImageView;
import javafx.scene.media.AudioClip;
import javafx.scene.paint.Color;
import javafx.scene.paint.LinearGradient;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import javax.imageio.ImageIO;
import java.nio.file.*;
import java.time.Instant;
import java.math.BigDecimal;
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
                for(String role:List.of("click","coin"))if(local.path(role).isPresent())
                    assertDoesNotThrow(()->new AudioClip(local.path(role).orElseThrow().toUri().toString())); // decode only, no play
                for(String id:List.of("workbench-new-session","workbench-project-entry","workbench-toggle-navigation","workbench-toggle-sounds","workbench-send"))
                    assertNotNull(((ButtonBase)view.lookup("#"+id)).getGraphic(),id);
                if(local.path("new-session").isPresent())assertEquals(local.path("new-session").orElseThrow(),Path.of(java.net.URI.create(WorkbenchTheme.NEW_SESSION.getUrl())));
                assertEquals(UiFonts.DEFAULT_FAMILY,((Label)view.lookup(".workbench-title")).getFont().getFamily());
                var sounds=(ToggleButton)view.lookup("#workbench-toggle-sounds");
                assertTrue(sounds.isSelected());sounds.fire();assertFalse(sounds.isSelected());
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
            client.take().finish("查好啦，博士。今天的开销和估算余额都记在右侧账本啦。");
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);
            while(!fx(()->((Label)((JFXPanel)window.getContentPane()).getScene().getRoot().lookup(".workbench-assistant-message")).getText().contains("右侧账本"))) {
                assertTrue(System.nanoTime()<deadline,"Chat result reached the themed window");Thread.sleep(20);
            }
            // Use the already installed frame, without constructing a second renderer.
            var frame=app.character.animation.sprite.SpriteModel.local().frame("idle",0);
            swing(()->{window.showPetFrame(frame);return null;});
            var now=Instant.parse("2026-11-29T04:00:00Z");
            var report=new app.billing.BalanceReport("OpenAI",List.of(new app.billing.BalanceReport.Line("今日费用",new BigDecimal("0.123"),"USD",false,app.billing.BalanceReport.Kind.COST)),"",now,null,new app.billing.BalanceReport.Funding(new BigDecimal("8.945"),now));
            window.showAccountReport(report);
            fx(()->{
                var view=(WorkbenchView)((JFXPanel)window.getContentPane()).getScene().getRoot();
                view.applyCss();view.layout();
                assertEquals("今日消耗 0.1 USD\n估算余额 8.9 USD",((Label)view.lookup("#workbench-account-summary")).getText());
                assertNotNull(((ImageView)view.lookup("#workbench-mascot")).getImage());
                Path output=Path.of("target/workbench-art");Files.createDirectories(output);
                ImageIO.write(SwingFXUtils.fromFXImage(view.snapshot(null,null),null),"png",output.resolve("workbench-ledger.png").toFile());
                return null;
            });
            System.out.println("CLOSURE_WORKBENCH_ART_NATIVE_PASS selectedBlueCyan=true icons=true simplifiedChineseFont=true soundsToggle=true silentAudioDecode=true accountSummary=true");
        } finally { swing(()->{window.dispose();return null;}); }
    }
}
