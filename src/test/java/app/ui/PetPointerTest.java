package app.ui;

import org.junit.jupiter.api.Test;

import java.awt.Point;

import static org.junit.jupiter.api.Assertions.*;

class PetPointerTest {
    private final PetPointer pointer = new PetPointer();

    @Test
    void movementInsideClickToleranceDoesNotStartADrag() {
        pointer.press(true, new Point(7, 12), new Point(-30, 100), 0);
        assertTrue(pointer.primaryDown());
        assertNull(pointer.drag(new Point(-27, 97), 20_000_000, false));
        pointer.release();
        assertFalse(pointer.pressed());
        assertFalse(pointer.primaryDown());
        assertTrue(pointer.acceptsClick(new Point(-27, 97)));
        assertFalse(pointer.acceptsClick(new Point(-30, 96)));
    }

    @Test
    void dragKeepsTheGrabOffsetAndRequiresFourPixelsToChangeFacingAgain() {
        pointer.press(true, new Point(7, 12), new Point(-30, 100), 0);
        var first = pointer.drag(new Point(-26, 100), 1_000_000, false);
        assertEquals(-33, first.x());
        assertEquals(88, first.y());
        assertTrue(first.facingLeft());
        assertEquals(-4 / 9.6f, first.motion(), 0.00001f);

        var slightReverse = pointer.drag(new Point(-29, 102), 21_000_000, true);
        assertTrue(slightReverse.facingLeft());
        assertEquals(0.25f, slightReverse.motion(), 0.00001f);
        var back = pointer.drag(new Point(-30, 100), 41_000_000, true);
        assertFalse(back.facingLeft());
        assertTrue(back.motion() < 0);
        pointer.release();
        assertFalse(pointer.acceptsClick(new Point(-30, 100)), "Returning to the origin still counts as dragging");
        assertNull(pointer.drag(new Point(20, 10), 60_000_000, false));
    }

    @Test
    void menuAndSubsequentTapDoNotInheritThePreviousGesture() {
        pointer.press(true, new Point(), new Point(), 0);
        assertNotNull(pointer.drag(new Point(0, 4), 1, true));
        pointer.release();
        pointer.press(false, new Point(), new Point(), 2);
        assertTrue(pointer.pressed());
        assertFalse(pointer.primaryDown());
        assertNull(pointer.drag(new Point(22, 22), 3, true));
        pointer.release();
        assertFalse(pointer.acceptsClick(new Point()));
        pointer.press(true, new Point(), new Point(), 4);
        pointer.release();
        assertTrue(pointer.acceptsClick(new Point()));
    }
}
