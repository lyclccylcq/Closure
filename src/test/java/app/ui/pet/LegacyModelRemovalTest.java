package app.ui.pet;

import app.character.animation.AnimationType;
import app.character.animation.sprite.SpriteAnimationPlayer;
import app.character.animation.sprite.SpriteFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class LegacyModelRemovalTest {
    @TempDir Path directory;

    @Test void oldArtAndRuntimeClassesAreAbsent() {
        for (String resource : new String[]{"/animations/closure/open/frame_001.png",
                "/animations/closure/source/closure.webm", "/animations/closure/spine/build_char_4228_closur.skel",
                "/animations/closure/spine/build_char_4228_closur.png"}) assertNull(getClass().getResource(resource));
        for (String name : new String[]{"app.character.animation.spine.SpineAnimationPlayer",
                "app.character.animation.FrameAnimationPlayer", "app.character.SpineEvaluation", "app.ui.pet.PetAction",
                "com.badlogic.gdx.Gdx", "com.esotericsoftware.spine.Skeleton"})
            assertThrows(ClassNotFoundException.class, () -> Class.forName(name), name);
    }

    @Test void missingNewArtShowsAnImportPromptAndNeverStartsOldFrames() throws Exception {
        String previous = System.getProperty("closure.petAssetsDirectory");
        System.setProperty("closure.petAssetsDirectory", directory.resolve("missing").toString());
        try {
            SwingUtilities.invokeAndWait(() -> {
                var panel = new PetAnimationPanel(220, 220, null);
                try {
                    assertEquals("unavailable", panel.rendererName()); assertFalse(panel.supportsWalking());
                    assertTrue(((JLabel) panel.getComponent(0)).getText().contains("导入新版"));
                    panel.play(AnimationType.IDLE); assertFalse(panel.animationPlayer().isPlaying());
                } finally { panel.dispose(); }
            });
        } finally { restore("closure.petAssetsDirectory", previous); }
    }

    @Test void legacyModePropertyCannotBringBackTheOldRenderer() throws Exception {
        String previous = System.getProperty("closure.petAssetsDirectory"), mode = System.getProperty("closure.animation");
        System.setProperty("closure.petAssetsDirectory", SpriteFixtures.create(directory).toString());
        System.setProperty("closure.animation", "spine");
        final PetAnimationPanel[] panel = new PetAnimationPanel[1];
        try {
            SwingUtilities.invokeAndWait(() -> {
                panel[0] = new PetAnimationPanel(220, 220, null);
                assertEquals("sprite", panel[0].rendererName()); panel[0].dispose();
            });
            assertTrue(((SpriteAnimationPlayer) panel[0].animationPlayer()).awaitClosed(1500));
        } finally { restore("closure.petAssetsDirectory", previous); restore("closure.animation", mode); }
    }

    private static void restore(String name, String value) {
        if (value == null) System.clearProperty(name); else System.setProperty(name, value);
    }
}
