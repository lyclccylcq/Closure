package app.ui.chat;

import app.assets.BundledAssets;
import app.character.animation.sprite.SpriteModel;
import app.ui.PetWindow;
import javafx.embed.swing.JFXPanel;
import javafx.embed.swing.SwingFXUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static app.ui.chat.ChatWindowLifecycleTest.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named="closure.nativeBundledResourcesTest", matches="true")
class BundledResourcesWindowTest {
    @TempDir Path home;
    @Test void cleanHomeUsesBundledPetThemeAndMascotWithoutImporters() throws Exception {
        List<String> keys=List.of("user.home","closure.petAssetsDirectory","closure.workbenchThemeDirectory","closure.workbenchMascotDirectory");
        Map<String,String> before=new HashMap<>();for(String key:keys)before.put(key,System.getProperty(key));
        home=home.toRealPath();
        System.setProperty("user.home",home.toString());for(String key:keys.subList(1,keys.size()))System.setProperty(key,"");
        PetWindow pet=null;WorkbenchWindow workbench=null;
        try {
            assertFalse(Files.exists(home.resolve(".closure/assets/pet")));
            SpriteModel model=CompletableFuture.supplyAsync(SpriteModel::local).get(30,TimeUnit.SECONDS);
            assertFalse(model.synthetic());assertEquals("e1008aae230eeb65917593dae7de602d4c8e6204",model.commit());
            assertTrue(SpriteModel.localDirectory().startsWith(home));
            workbench=swing(WorkbenchWindow::startupSmokeWindow);WorkbenchWindow owner=workbench;
            pet=swing(()->{var window=PetWindow.startupSmokeWindow(()->owner);window.setVisible(true);return window;});
            PetWindow character=pet;swing(()->{character.openWorkbenchWindow();return null;});workbench.whenReady().get(20,TimeUnit.SECONDS);
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
            while(!fx(()->{var node=((JFXPanel)owner.getContentPane()).getScene().getRoot().lookup("#workbench-mascot");return node instanceof javafx.scene.image.ImageView image && image.getImage()!=null;})){
                assertTrue(System.nanoTime()<deadline,"Bundled model reaches the workbench dock");Thread.sleep(20);
            }
            fx(()->{
                WorkbenchAssets assets=WorkbenchAssets.local();
                for(String name:List.of("new-session","folder-open","folder-closed","brand","refresh","more","settings-bat"))assertTrue(assets.path(name).isPresent(),name);
                var mascot=new WorkbenchMascot();assertTrue(mascot.isVisible());assertNotNull(mascot.getImage());
                var view=((JFXPanel)owner.getContentPane()).getScene().getRoot();view.applyCss();view.layout();
                Path output=Path.of("target/bundled-resources");Files.createDirectories(output);
                javax.imageio.ImageIO.write(SwingFXUtils.fromFXImage(view.snapshot(null,null),null),"png",output.resolve("workbench.png").toFile());
                return null;
            });
            Path original=SpriteModel.localDirectory();assertSame(model,SpriteModel.local());
            assertEquals(original,BundledAssets.directory("pet").orElseThrow());
            Path explicit=home.resolve("my-own-model");System.setProperty("closure.petAssetsDirectory",explicit.toString());
            assertEquals(explicit,SpriteModel.localDirectory());assertThrows(IllegalArgumentException.class,SpriteModel::local);
            System.out.println("CLOSURE_BUNDLED_RESOURCES_NATIVE_PASS isolatedHome=true realModel=true themeSeven=true mascot=true cacheReuse=true explicitOverride=true noImporters=true");
        } finally {
            PetWindow character=pet;WorkbenchWindow owner=workbench;
            swing(()->{if(character!=null)character.dispose();if(owner!=null)owner.dispose();return null;});
            for(String key:keys)if(before.get(key)==null)System.clearProperty(key);else System.setProperty(key,before.get(key));
        }
    }
}
