package com.smartresident.ui.screens;

import com.smartresident.ui.theme.Icons;
import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;

/**
 * Stepper dọc của wizard cấp thẻ (giống {@code ui.components.Stepper} theo Figma) nhưng mỗi bước có trạng thái riêng:
 * xong (xanh lá + dấu check), đang chạy (xanh dương + vòng), lỗi (đỏ, "!"), đang chọn (xanh dương, số), chưa tới (xám).
 */
class IssueStepper extends JComponent {
    enum Status { PENDING, RUNNING, DONE, ERROR }

    private static final int ROW = 30;

    private final String[] labels;
    private final Status[] status;
    private int current;

    IssueStepper(String... labels) {
        this.labels = labels;
        this.status = new Status[labels.length];
        java.util.Arrays.fill(status, Status.PENDING);
        setFont(Theme.FONT_LABEL);
        setOpaque(false);
    }

    void setCurrent(int i) { current = Math.max(0, Math.min(i, labels.length)); repaint(); }

    void setStatus(int i, Status s) { if (i >= 0 && i < status.length) { status[i] = s; repaint(); } }

    Status status(int i) { return status[i]; }

    @Override public Dimension getPreferredSize() {
        FontMetrics fm = getFontMetrics(Theme.font(13, Font.BOLD));
        int maxW = 0;
        for (String s : labels) maxW = Math.max(maxW, fm.stringWidth(s));
        return new Dimension(24 + 12 + maxW + 8, labels.length * ROW);
    }

    @Override protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        for (int i = 0; i < labels.length; i++) {
            int cx = 12, cy = i * ROW + ROW / 2;
            boolean isCur = i == current;
            Status s = status[i];
            Color fill = s == Status.DONE ? Theme.SUCCESS : s == Status.ERROR ? Theme.DANGER
                    : (s == Status.RUNNING || isCur) ? Theme.PRIMARY : Theme.BORDER;
            g2.setColor(fill);
            g2.fillOval(cx - 12, cy - 12, 24, 24);
            if (s == Status.DONE) {
                Icons.get("check", 12, Color.WHITE).paintIcon(this, g2, cx - 6, cy - 6);
            } else if (s == Status.ERROR) {
                center(g2, "!", cx, cy, Color.WHITE);
            } else if (s == Status.RUNNING) {
                g2.setColor(Color.WHITE);
                g2.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.drawArc(cx - 6, cy - 6, 12, 12, 40, 260);
            } else {
                center(g2, String.valueOf(i + 1), cx, cy, isCur ? Color.WHITE : Theme.TEXT_SECONDARY);
            }
            g2.setFont(isCur ? Theme.font(13, Font.BOLD) : Theme.FONT_LABEL);
            FontMetrics fm = g2.getFontMetrics();
            g2.setColor(s == Status.ERROR ? Theme.DANGER : (i > current && s == Status.PENDING) ? Theme.TEXT_SECONDARY : Theme.TEXT);
            g2.drawString(labels[i], cx + 24, cy + (fm.getAscent() - fm.getDescent()) / 2 + 1);
        }
        g2.dispose();
    }

    private static void center(Graphics2D g2, String t, int cx, int cy, Color c) {
        g2.setFont(Theme.font(11, Font.BOLD));
        FontMetrics fm = g2.getFontMetrics();
        g2.setColor(c);
        g2.drawString(t, cx - fm.stringWidth(t) / 2, cy + (fm.getAscent() - fm.getDescent()) / 2);
    }
}
