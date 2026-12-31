import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;

/** One ink silhouette for the round chat avatar and the macOS iconset. Run with JDK 21. */
public final class BatIcon {
    private static final Color INK = new Color(0x101114);

    // Negative space in a 460-unit disc. The tail and the web of the wing open up at Dock sizes.
    private static Area mark(boolean compact) {
        var bat = new Path2D.Double();
        bat.moveTo(181, 474);
        bat.curveTo(188, 448, 192, 423, 192, 408);
        if (compact) {
            bat.curveTo(134, 434, 141, 378, 113, 389);
            bat.curveTo(133, 335, 156, 410, 185, 377);
        } else {
            bat.curveTo(165, 421, 145, 416, 139, 393);
            bat.curveTo(135, 380, 129, 374, 123, 381);
            bat.curveTo(119, 385, 116, 379, 121, 374);
            bat.curveTo(145, 352, 151, 418, 192, 384);
        }
        bat.quadTo(190, 370, 184, 357);
        bat.curveTo(106, 350, 65, 282, 73, 206);
        bat.curveTo(78, 138, 95, 83, 126, 64);
        bat.quadTo(121, 108, 134, 118);
        bat.quadTo(165, 102, 197, 105);
        bat.quadTo(207, 60, 239, 48);
        bat.curveTo(253, 162, 268, 122, 294, 190);
        bat.curveTo(315, 251, 293, 310, 246, 341);
        bat.curveTo(280, 378, 286, 413, 269, 474);
        bat.closePath();

        bat.moveTo(compact ? 264 : 272, 369);
        if (compact) {
            bat.quadTo(292, 345, 304, 293);
            bat.curveTo(361, 289, 392, 328, 392, 386);
            bat.quadTo(364, 349, 336, 398);
            bat.quadTo(311, 364, 291, 400);
        } else {
            bat.quadTo(292, 359, 285, 341);
            bat.curveTo(317, 364, 322, 321, 307, 303);
            bat.curveTo(354, 304, 378, 333, 379, 376);
            bat.curveTo(357, 350, 338, 344, 333, 382);
            bat.quadTo(307, 349, 292, 390);
        }
        bat.quadTo(289, 375, compact ? 264 : 272, 369);
        bat.closePath();
        var ink = new Area(new Ellipse2D.Double(6, 6, 448, 448));
        ink.subtract(new Area(bat));
        return ink;
    }

    // Continuous corners with a transparent margin, in a 1024-unit icon grid.
    private static Path2D tile() {
        var p = new Path2D.Double();
        p.moveTo(370, 100);
        p.lineTo(654, 100);
        p.curveTo(860, 100, 924, 164, 924, 370);
        p.lineTo(924, 654);
        p.curveTo(924, 860, 860, 924, 654, 924);
        p.lineTo(370, 924);
        p.curveTo(164, 924, 100, 860, 100, 654);
        p.lineTo(100, 370);
        p.curveTo(100, 164, 164, 100, 370, 100);
        p.closePath();
        return p;
    }

    private static void render(Path path, int size, boolean avatar) throws IOException {
        var image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            if (avatar) {
                g.scale(size / 460.0, size / 460.0);
                g.setColor(Color.WHITE);
                g.fill(new Ellipse2D.Double(0, 0, 460, 460));
                g.translate(10, 10);
                g.scale(440 / 460.0, 440 / 460.0);
            } else {
                g.scale(size / 1024.0, size / 1024.0);
                var tile = tile();
                var grid = g.getTransform();
                for (int i = 1; i <= 16; i++) {
                    g.setTransform(grid);
                    g.translate(512, 526);
                    g.scale(1 + i * .006, 1 + i * .006);
                    g.translate(-512, -512);
                    g.setColor(new Color(0, 0, 0, 6 - i / 3));
                    g.fill(tile);
                }
                g.setTransform(grid);
                g.setColor(Color.WHITE);
                g.fill(tile);
                double diameter = size <= 32 ? 762 : 732;
                g.translate((1024 - diameter) / 2, (1024 - diameter) / 2);
                g.scale(diameter / 460, diameter / 460);
            }
            g.setColor(INK);
            g.fill(mark(size <= 32));
        } finally {
            g.dispose();
        }
        ImageIO.write(image, "png", path.toFile());
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 1) throw new IllegalArgumentException("Usage: java BatIcon.java <output directory>");
        Path out = Path.of(args[0]);
        Path set = Files.createDirectories(out.resolve("Closure.iconset"));
        render(out.resolve("closure-bat.png"), 160, true);
        for (int side : new int[]{16, 32, 128, 256, 512}) {
            String base = "icon_" + side + "x" + side;
            render(set.resolve(base + ".png"), side, false);
            render(set.resolve(base + "@2x.png"), side * 2, false);
        }
    }
}
