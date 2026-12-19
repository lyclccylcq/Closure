package app.ui.coach;

import java.awt.*;

/** All coordinates here are desktop coordinates, including negative display origins. */
final class CoachPlacement {
    private static final int GAP = 8;

    private CoachPlacement() {}

    static Rectangle workArea(Window pet) {
        var screen = pet.getGraphicsConfiguration();
        Rectangle anchor = pet.getBounds();
        if (!screen.getBounds().contains(anchor)) {
            // A drag can cross displays before AWT updates the peer's graphics configuration.
            for (var device : GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices()) {
                var candidate = device.getDefaultConfiguration();
                if (overlap(anchor, candidate.getBounds()) > overlap(anchor, screen.getBounds())) screen = candidate;
            }
        }
        return inset(screen.getBounds(), Toolkit.getDefaultToolkit().getScreenInsets(screen));
    }

    static Rectangle inset(Rectangle screen, Insets bars) {
        int width = Math.max(1, screen.width - bars.left - bars.right);
        int height = Math.max(1, screen.height - bars.top - bars.bottom);
        int margin = Math.min(GAP, (Math.min(width, height) - 1) / 2);
        return new Rectangle(screen.x + bars.left + margin, screen.y + bars.top + margin,
                width - 2 * margin, height - 2 * margin);
    }

    static Rectangle beside(Rectangle pet, Rectangle area, Dimension size, boolean invitation) {
        int width = Math.min(size.width, area.width);
        int height = Math.min(size.height, area.height);
        int centerX = pet.x + (pet.width - width) / 2;
        int centerY = pet.y + (pet.height - height) / 2;
        var above = new Point(centerX, pet.y - height - GAP);
        var below = new Point(centerX, pet.y + pet.height + GAP);
        var left = new Point(pet.x - width - GAP, centerY);
        var right = new Point(pet.x + pet.width + GAP, centerY);
        var sides = pet.getCenterX() < area.getCenterX() ? new Point[]{right, left} : new Point[]{left, right};
        var positions = invitation ? new Point[]{above, below, sides[0], sides[1]}
                : new Point[]{sides[0], sides[1], above, below};
        Rectangle best = null;
        for (Point p : positions) {
            int x = Math.max(area.x, Math.min(p.x, area.x + area.width - width));
            int y = Math.max(area.y, Math.min(p.y, area.y + area.height - height));
            var placed = new Rectangle(x, y, width, height);
            if (!placed.intersects(pet)) return placed;
            if (best == null || overlap(placed, pet) < overlap(best, pet)) best = placed;
        }
        return best;
    }

    private static long overlap(Rectangle a, Rectangle b) {
        var shared = a.intersection(b);
        return shared.isEmpty() ? 0 : (long) shared.width * shared.height;
    }
}
