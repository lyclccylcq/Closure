package app.ui.coach;

import app.ui.UiFonts;
import javax.swing.*;
import java.awt.*;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;

/** Shared compact, non-activating questions and hints. Receives labels only, never editor text. */
final class CoachInvitation extends JPanel {
    private static final Color MINT = new Color(0x88ebdc), LILAC = new Color(0xc3b3ff),
            DIM = new Color(0xc5c5da), TEXT = new Color(0xf7f6ff);
    private static final int WIDTH = 320;
    private final Color accent;
    private final JPanel body = new JPanel(new BorderLayout(0, 6));

    static JWindow popup(Window owner, String name) {
        var popup = new JWindow(owner);
        // macOS orders a non-activating popup above ordinary frontmost app windows.
        popup.setType(Window.Type.POPUP);
        popup.setName(name);
        popup.setFocusableWindowState(false);
        popup.setAutoRequestFocus(false);
        popup.setAlwaysOnTop(true);
        if (popup.getGraphicsConfiguration().getDevice()
                .isWindowTranslucencySupported(GraphicsDevice.WindowTranslucency.PERPIXEL_TRANSLUCENT)) {
            popup.setBackground(new Color(0, 0, 0, 0));
            popup.getRootPane().setOpaque(false);
        } else popup.setBackground(new Color(0x151729));
        return popup;
    }

    private CoachInvitation(String title, boolean idea, JButton option) {
        super(new BorderLayout(0, 12));
        setOpaque(false);
        setBorder(BorderFactory.createEmptyBorder(17, 21, 21, 21));
        accent = idea ? MINT : LILAC;
        var header = new JPanel(new BorderLayout(8, 0));
        header.setOpaque(false);
        var context = new JLabel(title, new TopicIcon(idea), SwingConstants.LEFT);
        context.setFont(UiFonts.preferredSwingFont(Font.BOLD, 12));
        context.setForeground(accent);
        context.setIconTextGap(7);
        header.add(context, BorderLayout.CENTER);
        if (option != null) header.add(option, BorderLayout.EAST);
        add(header, BorderLayout.NORTH);
        body.setOpaque(false);
        add(body, BorderLayout.CENTER);
    }

    static CoachInvitation ask(String stage, String question, String slug, String scope, boolean debug,
                               Runnable confirm, Runnable preview, Runnable later, Runnable mute) {
        var panel = new CoachInvitation("力扣陪练  ·  " + stage, !debug, link("mute", "这题先别提醒", mute));
        var heading = label("question", question, TEXT, 17, Font.BOLD);
        panel.body.add(heading, BorderLayout.NORTH);
        panel.body.add(label("scope", scope, DIM, 13, Font.PLAIN), BorderLayout.CENTER);
        var source = new JPanel(new BorderLayout(6, 0));
        source.setOpaque(false);
        var problem = label("problem", slug, DIM, 12, Font.PLAIN);
        problem.setToolTipText(slug);
        problem.setPreferredSize(new Dimension(210, problem.getPreferredSize().height));
        source.add(problem, BorderLayout.CENTER);
        var review = link("review", "查看与修改", preview);
        review.setForeground(panel.accent);
        source.add(review, BorderLayout.EAST);
        panel.body.add(source, BorderLayout.SOUTH);
        panel.actions(CoachWindow.button("coach-send", debug ? "发代码查疏漏" : "确认给思路", true, confirm),
                CoachWindow.button("later", "我再想想", false, later));
        return panel;
    }

    static CoachInvitation waiting(boolean idea, Runnable stop) {
        var panel = new CoachInvitation("力扣陪练  ·  " + (idea ? "找思路" : "查疏漏"), idea, link("stop", "停止", stop));
        var message = label("waiting", "正在看这一步…", TEXT, 16, Font.BOLD);
        message.setPreferredSize(new Dimension(WIDTH, 34));
        panel.body.add(message);
        return panel;
    }

    static CoachInvitation report(String title, String question, boolean code, JButton confirm, Runnable skip) {
        var panel = new CoachInvitation(title, !code, null);
        panel.body.add(label("report-question", question, TEXT, 17, Font.BOLD));
        panel.actions(confirm, CoachWindow.button("report-skip", "这次跳过", false, skip));
        return panel;
    }

    static CoachInvitation hint(String title, String text, boolean more, Runnable next, Runnable close) {
        var panel = new CoachInvitation(title, true, null);
        var message = new JTextArea(text);
        message.setName("coach-text");
        message.setLineWrap(true);
        message.setEditable(false);
        message.setFocusable(false);
        message.setOpaque(false);
        message.setForeground(TEXT);
        message.setFont(UiFonts.preferredSwingFont(Font.PLAIN, 16));
        message.setBorder(BorderFactory.createEmptyBorder(2, 0, 4, 0));
        message.setSize(WIDTH, Short.MAX_VALUE);
        message.setPreferredSize(new Dimension(WIDTH, Math.max(52, message.getPreferredSize().height)));
        panel.body.add(message);
        var step = CoachWindow.button("coach-next", "再提示一步", true, next);
        var done = CoachWindow.button("done", "知道了", !more, close);
        panel.actions(more ? step : done, more ? done : null);
        return panel;
    }

    private static JLabel label(String name, String text, Color color, int size, int style) {
        var label = new JLabel(text);
        label.setName(name);
        label.setForeground(color);
        label.setFont(UiFonts.preferredSwingFont(style, size));
        return label;
    }

    private static JButton link(String name, String title, Runnable action) {
        var link = CoachWindow.button(name, title, false, action);
        link.setFont(UiFonts.preferredSwingFont(Font.PLAIN, 12));
        link.setBorder(BorderFactory.createEmptyBorder(4, 5, 4, 5));
        link.setForeground(DIM);
        link.setBackground(new Color(0, 0, 0, 0));
        return link;
    }

    private void actions(JButton primary, JButton secondary) {
        var row = new JPanel(new GridLayout(1, 0, 10, 0));
        row.setOpaque(false);
        primary.setBackground(accent);
        for (var button : new JButton[]{primary, secondary}) {
            if (button == null) continue;
            button.setFont(UiFonts.preferredSwingFont(button == primary ? Font.BOLD : Font.PLAIN, 14));
            button.setBorder(BorderFactory.createEmptyBorder(8, 12, 8, 12));
            row.add(button);
        }
        row.setPreferredSize(new Dimension(WIDTH, row.getPreferredSize().height));
        add(row, BorderLayout.SOUTH);
    }

    @Override protected void paintComponent(Graphics graphics) {
        var g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int w = getWidth(), h = getHeight();
            var panel = new RoundRectangle2D.Float(3.5f, 3.5f, w - 7, h - 8, 30, 30);
            g.setColor(new Color(0, 0, 0, 35));
            g.fillRoundRect(2, 5, w - 4, h - 5, 32, 32);
            g.setPaint(new GradientPaint(0, 0, new Color(0x34304f), w, h, new Color(0x17192b)));
            g.fill(panel);
            g.setColor(new Color(0x655f85));
            g.draw(panel);
        } finally { g.dispose(); }
    }

    private record TopicIcon(boolean reading) implements Icon {
        public int getIconWidth() { return 18; }
        public int getIconHeight() { return 18; }
        public void paintIcon(Component c, Graphics graphics, int x, int y) {
            var g = (Graphics2D) graphics.create();
            try {
                g.translate(x, y);
                g.setColor(c.getForeground());
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                if (reading) {
                    var book = new Path2D.Float();
                    book.moveTo(2, 3.5);
                    book.quadTo(6, 3, 9, 5);
                    book.quadTo(12, 3, 16, 3.5);
                    book.lineTo(16, 14);
                    book.quadTo(12, 13, 9, 15);
                    book.quadTo(6, 13, 2, 14);
                    book.closePath();
                    g.draw(book);
                    g.drawLine(9, 5, 9, 15);
                } else {
                    g.drawLine(5, 5, 1, 9);
                    g.drawLine(1, 9, 5, 13);
                    g.drawLine(13, 5, 17, 9);
                    g.drawLine(17, 9, 13, 13);
                    g.drawLine(11, 3, 7, 15);
                }
            } finally { g.dispose(); }
        }
    }
}
