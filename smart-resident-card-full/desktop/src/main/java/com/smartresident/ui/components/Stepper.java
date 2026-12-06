package com.smartresident.ui.components;

import com.smartresident.ui.theme.Icons;
import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;

/**
 * Wizard theo bước: vòng tròn số (xanh dương = bước hiện tại, xanh lá + dấu check = đã xong, xám = chưa tới).
 * Mặc định dọc (như wizard cấp thẻ trong Figma); {@code new Stepper(false, ...)} cho dạng ngang.
 * Bước đánh số từ 0: {@code setCurrent(i)} — bước &lt; i là đã xong.
 */
public class Stepper extends JComponent {
    private final String[] steps;
    private final boolean vertical;
    private int current;

    public Stepper(String... steps) { this(true, steps); }

    public Stepper(boolean vertical, String... steps) {
        this.steps = steps;
        this.vertical = vertical;
        setFont(Theme.FONT_LABEL);
        setOpaque(false);
    }

    public int current() { return current; }
    public int count() { return steps.length; }

    public void setCurrent(int i) {
        this.current = Math.max(0, Math.min(i, steps.length));
        repaint();
    }

    @Override public Dimension getPreferredSize() {
        FontMetrics fm = getFontMetrics(getFont());
        int maxW = 0;
        for (String s : steps) maxW = Math.max(maxW, fm.stringWidth(s));
        if (vertical) return new Dimension(24 + 12 + maxW + 8, steps.length * 30);
        return new Dimension(steps.length * Math.max(110, maxW + 16), 64);
    }

    @Override protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        int n = steps.length;
        for (int i = 0; i < n; i++) {
            int cx, cy;
            if (vertical) { cx = 12; cy = i * 30 + 15; } else { int cw = getWidth() / n; cx = i * cw + cw / 2; cy = 16; }
            circle(g2, i, cx, cy);
            g2.setFont(i == current ? Theme.font(13, Font.BOLD) : Theme.FONT_LABEL);
            FontMetrics fm = g2.getFontMetrics();
            g2.setColor(i > current ? Theme.TEXT_SECONDARY : Theme.TEXT);
            if (vertical) {
                g2.drawString(steps[i], cx + 12 + 12, cy + (fm.getAscent() - fm.getDescent()) / 2 + 1);
            } else {
                g2.drawString(steps[i], cx - fm.stringWidth(steps[i]) / 2, cy + 12 + 20);
                if (i < n - 1) {
                    int cw = getWidth() / n;
                    g2.setColor(i < current ? Theme.SUCCESS : Theme.BORDER);
                    g2.fillRect(cx + 16, cy - 1, cw - 32, 2);
                }
            }
        }
        g2.dispose();
    }

    private void circle(Graphics2D g2, int i, int cx, int cy) {
        int r = 12;
        Color fill = i < current ? Theme.SUCCESS : i == current ? Theme.PRIMARY : Theme.BORDER;
        g2.setColor(fill);
        g2.fillOval(cx - r, cy - r, 2 * r, 2 * r);
        if (i < current) {
            Icon ic = Icons.get("check", 12, Color.WHITE);
            ic.paintIcon(this, g2, cx - 6, cy - 6);
        } else {
            g2.setFont(Theme.font(11, Font.BOLD));
            FontMetrics fm = g2.getFontMetrics();
            String t = String.valueOf(i + 1);
            g2.setColor(i == current ? Color.WHITE : Theme.TEXT_SECONDARY);
            g2.drawString(t, cx - fm.stringWidth(t) / 2, cy + (fm.getAscent() - fm.getDescent()) / 2);
        }
    }
}
