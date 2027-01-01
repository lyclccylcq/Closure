package app.ui;

import java.awt.Point;

/** One pointer gesture in screen coordinates. Only the initial grab offset is component-relative. */
final class PetPointer {
    private static final int CLICK_TOLERANCE = 3;
    private static final int FACING_THRESHOLD = 4;

    record Drag(int x, int y, boolean facingLeft, float motion) {}

    private boolean pressed;
    private boolean primary;
    private boolean dragged;
    private Point grab;
    private Point origin;
    private int facingAnchorX;
    private int lastX;
    private long lastNanos;

    boolean pressed() { return pressed; }
    boolean primaryDown() { return pressed && primary; }

    void press(boolean primary, Point grab, Point screen, long nanos) {
        pressed = true;
        this.primary = primary;
        dragged = false;
        this.grab = new Point(grab);
        origin = new Point(screen);
        facingAnchorX = lastX = screen.x;
        lastNanos = nanos;
    }

    Drag drag(Point screen, long nanos, boolean facingLeft) {
        if (!primaryDown() || (!dragged && nearOrigin(screen))) return null;
        dragged = true;
        double seconds = Math.max(.016, (nanos - lastNanos) / 1_000_000_000.0);
        float motion = (float) ((screen.x - lastX) / (seconds * 600));
        lastX = screen.x;
        lastNanos = nanos;

        int horizontal = screen.x - facingAnchorX;
        if (Math.abs(horizontal) >= FACING_THRESHOLD) {
            facingLeft = horizontal > 0;
            facingAnchorX = screen.x;
        }
        // Sway uses model-local coordinates, even when the displayed frame is mirrored.
        return new Drag(screen.x - grab.x, screen.y - grab.y, facingLeft, facingLeft ? -motion : motion);
    }

    void release() {
        // Swing sends the click after release. Keep its origin and drag history until the next press.
        pressed = false;
    }

    boolean acceptsClick(Point screen) {
        return primary && !dragged && nearOrigin(screen);
    }

    private boolean nearOrigin(Point screen) {
        return Math.abs(screen.x - origin.x) <= CLICK_TOLERANCE
                && Math.abs(screen.y - origin.y) <= CLICK_TOLERANCE;
    }
}
