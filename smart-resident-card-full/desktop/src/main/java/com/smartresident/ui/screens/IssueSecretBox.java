package com.smartresident.ui.screens;

import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;
import java.awt.geom.RoundRectangle2D;
import java.util.Arrays;

/**
 * Khung nổi bật hiển thị PIN ban đầu + PUK MỘT lần (bước 5 wizard). Vẽ trực tiếp từ char[] (drawChars) để không tạo
 * {@code String} chứa bí mật; {@link #wipe()} xóa mảng và vẽ lại thành trống.
 */
class IssueSecretBox extends JComponent {
    private char[] pin, puk;

    IssueSecretBox(char[] pin, char[] puk) {
        this.pin = pin == null ? new char[0] : pin.clone();
        this.puk = puk == null ? new char[0] : puk.clone();
        setOpaque(false);
        setPreferredSize(new Dimension(520, 104));
    }

    boolean isWiped() { return pin == null; }

    /** Bản sao PIN/PUK để xuất file; người gọi phải tự xóa mảng (Arrays.fill) sau khi dùng. Null nếu đã {@link #wipe()}. */
    char[] pinCopy() { return pin == null ? null : pin.clone(); }

    char[] pukCopy() { return puk == null ? null : puk.clone(); }

    void wipe() {
        if (pin != null) Arrays.fill(pin, '\0');
        if (puk != null) Arrays.fill(puk, '\0');
        pin = null;
        puk = null;
        repaint();
    }

    @Override protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        int w = getWidth(), h = getHeight();
        g2.setColor(Theme.isDark() ? Theme.WARNING_BG : Theme.hex("#FFFBEB"));
        g2.fill(new RoundRectangle2D.Float(0, 0, w, h, Theme.ARC * 2, Theme.ARC * 2));
        g2.setColor(Theme.WARNING);
        g2.setStroke(new BasicStroke(2f));
        g2.draw(new RoundRectangle2D.Float(1, 1, w - 2, h - 2, Theme.ARC * 2, Theme.ARC * 2));
        int half = w / 2;
        g2.setColor(Theme.hex("#FDE68A"));
        g2.fillRect(half, 14, 1, h - 28);
        column(g2, "PIN ban đầu", pin, 0, half);
        column(g2, "PUK (mã mở khóa)", puk, half, w - half);
        g2.dispose();
    }

    private void column(Graphics2D g2, String caption, char[] secret, int x0, int width) {
        g2.setFont(Theme.FONT_SMALL);
        g2.setColor(Theme.TEXT_SECONDARY);
        FontMetrics cm = g2.getFontMetrics();
        g2.drawString(caption, x0 + (width - cm.stringWidth(caption)) / 2, 30);
        Font f = new Font(Font.MONOSPACED, Font.BOLD, 28);
        g2.setFont(f);
        g2.setColor(Theme.TEXT);
        FontMetrics fm = g2.getFontMetrics();
        int gap = 6;
        if (secret == null) {
            String s = "— đã xóa —";
            g2.setFont(Theme.FONT_LABEL);
            g2.setColor(Theme.TEXT_DISABLED);
            g2.drawString(s, x0 + (width - g2.getFontMetrics().stringWidth(s)) / 2, 72);
            return;
        }
        int total = 0;
        for (char c : secret) total += fm.charWidth(c) + gap;
        total -= gap;
        int x = x0 + (width - total) / 2;
        char[] one = new char[1];   // vẽ từng ký tự, không tạo String
        for (char c : secret) {
            one[0] = c;
            g2.drawChars(one, 0, 1, x, 74);
            x += fm.charWidth(c) + gap;
        }
        one[0] = '\u0000';
    }
}
