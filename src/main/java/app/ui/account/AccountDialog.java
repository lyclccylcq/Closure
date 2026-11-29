package app.ui.account;

import app.ui.UiFonts;
import javax.swing.*;
import javax.swing.border.*;
import java.awt.*;

abstract class AccountDialog extends JDialog {
    static final Color BACKGROUND = new Color(0x1b1831), PANEL = new Color(0x29213e),
            TEXT = new Color(0xe6dafa), ACCENT = new Color(0xc1b1ff), BORDER = new Color(0x594775);
    final JPanel body = new JPanel();
    final JLabel status = new JLabel(" ");

    AccountDialog(String title) {
        super((Frame) null, title, false);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE); setAlwaysOnTop(true);
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS)); body.setBackground(BACKGROUND);
        body.setBorder(new EmptyBorder(20, 22, 20, 22));
        setContentPane(body); status.setForeground(ACCENT); status.setName("account-status");
        setResizable(false);
    }
    JLabel label(String text) { JLabel label = new JLabel(text); label.setForeground(TEXT); return label; }
    void addRow(JComponent item) { item.setAlignmentX(Component.LEFT_ALIGNMENT); body.add(item); body.add(Box.createVerticalStrut(12)); }
    void field(JTextField field, String name) {
        field.setName(name); field.setBackground(PANEL); field.setForeground(TEXT); field.setCaretColor(ACCENT);
        field.setBorder(new CompoundBorder(new LineBorder(BORDER, 1, true), new EmptyBorder(8, 10, 8, 10)));
        field.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40)); field.setColumns(31);
    }
    JButton button(String text, String name) {
        JButton button = new JButton(text); button.setName(name); button.setForeground(TEXT); button.setBackground(PANEL);
        button.setOpaque(true); button.setFocusPainted(false);
        button.setBorder(new CompoundBorder(new LineBorder(BORDER, 1, true), new EmptyBorder(7, 12, 7, 12)));
        return button;
    }
    JPanel actions(JComponent... controls) {
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0)); row.setOpaque(false);
        for (JComponent control : controls) row.add(control); return row;
    }
    void finishLayout(Component near) {
        applyFont(body); pack(); setLocationRelativeTo(near);
    }
    private void applyFont(Container container) {
        for (Component child : container.getComponents()) {
            child.setFont(UiFonts.preferredSwingFont(Font.PLAIN, 13));
            if (child instanceof Container nested) applyFont(nested);
        }
    }
}
