package app.ui.coach;

import app.ui.UiFonts;
import javax.swing.*;
import java.awt.*;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;

/** Non-modal invitation content. The only actions are preview, defer and mute. */
final class CoachInvitation extends JPanel {
    private static final Color MINT = new Color(0x88ebdc), LILAC = new Color(0xc3b3ff);
    private final JLabel context = new JLabel();
    private final JLabel question = new JLabel();
    private final JButton review;

    CoachInvitation(Runnable accept, Runnable later, Runnable mute) {
        super(new BorderLayout(0, 12));
        setOpaque(false);
        setBorder(BorderFactory.createEmptyBorder(17, 21, 21, 21));

        var header = new JPanel(new BorderLayout(12, 0));
        header.setOpaque(false);
        context.setFont(UiFonts.preferredSwingFont(Font.BOLD, 12));
        context.setIconTextGap(7);
        header.add(context, BorderLayout.WEST);
        var quiet = CoachWindow.button("mute", "这题先别提醒", false, mute);
        quiet.setFont(UiFonts.preferredSwingFont(Font.PLAIN, 12));
        quiet.setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
        quiet.setForeground(new Color(0xc5c5da));
        quiet.setBackground(new Color(0, 0, 0, 0));
        header.add(quiet, BorderLayout.EAST);
        add(header, BorderLayout.NORTH);

        question.setName("question");
        question.setForeground(new Color(0xf7f6ff));
        question.setFont(UiFonts.preferredSwingFont(Font.BOLD, 17));
        question.setBorder(BorderFactory.createEmptyBorder(0, 0, 4, 0));
        add(question, BorderLayout.CENTER);

        var actions = new JPanel(new GridLayout(1, 2, 10, 0));
        actions.setOpaque(false);
        review = CoachWindow.button("review", "帮我看看", true, accept);
        var defer = CoachWindow.button("later", "我再想想", false, later);
        defer.setBackground(new Color(0x3c3b59));
        for (var button : new JButton[]{review, defer}) {
            button.setFont(UiFonts.preferredSwingFont(button == review ? Font.BOLD : Font.PLAIN, 14));
            button.setBorder(BorderFactory.createEmptyBorder(8, 12, 8, 12));
            actions.add(button);
        }
        add(actions, BorderLayout.SOUTH);
    }

    String prepare(boolean reading) {
        var accent = reading ? MINT : LILAC;
        context.setIcon(new TopicIcon(reading));
        context.setText(reading ? "力扣陪练  ·  读题" : "力扣陪练  ·  看代码");
        context.setForeground(accent);
        review.setBackground(accent);
        question.setText(reading ? "博士，要不要一起理一下题意？" : "博士，要不要一起看看这一步？");
        return question.getText();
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
