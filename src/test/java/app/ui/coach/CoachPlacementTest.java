package app.ui.coach;

import java.awt.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoachPlacementTest {
    @Test void bothWindowsFitAtTheEdgesOfOffsetDisplaysWithoutCoveringThePet() {
        for (var screen : new Rectangle[]{new Rectangle(0, 0, 1470, 956),
                new Rectangle(-1680, -260, 1680, 1050), new Rectangle(1470, 60, 1280, 768)}) {
            var bars = new Insets(33, 62, 80, 20);
            var area = CoachPlacement.inset(screen, bars);
            assertEquals(new Rectangle(screen.x + 70, screen.y + 41,
                    screen.width - 98, screen.height - 129), area);
            for (int x : new int[]{screen.x - 95, screen.x, screen.x + screen.width - 100}) {
                for (int y : new int[]{screen.y, screen.y + 302, screen.y + screen.height - 100}) {
                    var pet = new Rectangle(x, y, 200, 200);
                    for (boolean invitation : new boolean[]{false, true}) {
                        var size = invitation ? new Dimension(310, 148) : new Dimension(574, 704);
                        var result = CoachPlacement.beside(pet, area, size, invitation);
                        assertTrue(area.contains(result), result::toString);
                        assertFalse(result.intersects(pet));
                        assertEquals(size.width, result.width);
                        assertEquals(Math.min(size.height, area.height), result.height);
                    }
                }
            }
        }
    }

    @Test void preferTheSideForThePanelAndTheSpaceAboveForSpeech() {
        var area = new Rectangle(0, 0, 1500, 930);
        var pet = new Rectangle(1100, 480, 200, 200);
        var panel = CoachPlacement.beside(pet, area, new Dimension(574, 704), false);
        var bubble = CoachPlacement.beside(pet, area, new Dimension(320, 160), true);
        assertTrue(panel.getMaxX() < pet.getMinX());
        assertTrue(bubble.getMaxY() < pet.getMinY());
        assertEquals(pet.getCenterX(), bubble.getCenterX());
    }

    @Test void anOversizedPreviewShrinksToTheAvailableSpace() {
        var area = new Rectangle(-480, -315, 470, 305);
        assertEquals(area, CoachPlacement.beside(new Rectangle(-130, -150, 200, 200), area,
                new Dimension(574, 704), false));
    }
}
