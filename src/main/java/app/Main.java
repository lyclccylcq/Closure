package app;

import app.ui.PetWindow;
import app.ui.UiFonts;
import app.ui.chat.WorkbenchWindow;
import app.character.animation.sprite.SpriteModel;

import javax.swing.*;
import java.awt.Component;
import java.awt.Container;
import java.awt.Toolkit;
import java.awt.Window;
import java.util.Arrays;

public class Main {
    private static final String STARTUP_SMOKE_MARKER = "CLOSURE_STARTUP_SMOKE_PASS";

    public static void main(String[] args){
        long start = System.nanoTime();
        UiFonts.applySwingDefaults();
        try {
            preparePetModel();
            System.out.println("CLOSURE_MODEL_PREPARED elapsed_ms=" + elapsed(start));
            SwingUtilities.invokeLater(() -> showPet(start));
        } catch (RuntimeException failure) {
            failure.printStackTrace();
            System.exit(1);
        }
    }

    private static long elapsed(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }

    private static void showPet(long start) {
        boolean smoke = Boolean.getBoolean("closure.smokeTest");
        try {
            PetWindow pet = smoke ? PetWindow.startupSmokeWindow() : new PetWindow();
            pet.firstPaint().thenRun(() -> {
                System.out.println("CLOSURE_FIRST_PAINT elapsed_ms=" + elapsed(start));
                if (smoke) verifyStartupSmoke(pet);
            });
            pet.setVisible(true);
        } catch (Throwable failure) {
            failure.printStackTrace();
            System.exit(1);
        }
    }

    static void preparePetModel(){
        // The theme remains bundled even when the pet uses a custom directory.
        String theme=System.getProperty("closure.workbenchThemeDirectory");
        String mascot=System.getProperty("closure.workbenchMascotDirectory", System.getenv("CLOSURE_WORKBENCH_MASCOT_DIRECTORY"));
        if(theme==null || theme.isBlank() || mascot==null || mascot.isBlank())
            app.assets.BundledAssets.directory("theme");
        SpriteModel.local();
    }

    private static boolean hasImage(Component component) {
        if(component instanceof JLabel label && label.getIcon()!=null
                && label.getIcon().getIconWidth()>0 && label.getIcon().getIconHeight()>0){
            return true;
        }
        if(component instanceof Container container){
            for(Component child:container.getComponents()){
                if(hasImage(child)) return true;
            }
        }
        return false;
    }

    private static void verifyStartupSmoke(PetWindow pet){
        SwingUtilities.invokeLater(() -> {
            try{
                String expectedRuntime=System.getProperty("closure.expectedRuntimeDirectory");
                if(expectedRuntime!=null){
                    if(!java.nio.file.Path.of("").toAbsolutePath().normalize().equals(java.nio.file.Path.of(expectedRuntime).toAbsolutePath().normalize()))
                        throw new IllegalStateException("Desktop runtime working directory differs");
                    System.out.println("CLOSURE_RUNTIME_DIRECTORY_PASS");
                }
                pet.validate();
                if(!pet.isShowing() || !pet.isDisplayable() || !hasImage(pet.getContentPane())){
                    throw new IllegalStateException("Closure window/model did not initialize");
                }
                if(Arrays.stream(Window.getWindows()).anyMatch(WorkbenchWindow.class::isInstance)){
                    throw new IllegalStateException("Workbench must only be created from the pet menu");
                }
                Toolkit.getDefaultToolkit().sync();
                System.out.println("CLOSURE_PET_STARTUP_ONLY_PASS");
                System.out.println(STARTUP_SMOKE_MARKER);
                pet.dispose();
                System.exit(0);
            }catch(Throwable failure){
                failure.printStackTrace();
                pet.dispose();
                System.exit(1);
            }
        });
    }
}
