package com.smartresident.ui.screens;

import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;
import java.awt.geom.RoundRectangle2D;
import java.util.Arrays;

/**
 * Khung nổi bật hiển thị bí mật MỘT lần (PUK, tài khoản + mật khẩu tạm của cư dân...): mỗi dòng là một cặp "nhãn → giá trị".
 * Vẽ trực tiếp từ char[] (drawChars) để không tạo {@code String} chứa bí mật; {@link #wipe()} xóa mảng và vẽ lại thành "đã xóa".
 * KHÔNG dùng để hiện PIN mặc định như một bí mật: PIN mặc định là hằng số công khai.
 */
class IssueSecretBox extends JComponent {
    private static final int ROW_H = 46, PAD = 14;

    private final String[] captions;
    private char[][] values;
    /** true: giá trị là chuỗi văn bản (tên đăng nhập) chứ không phải bí mật - vẫn vẽ bằng drawChars, không bị wipe thành "đã xóa". */
    private final boolean[] plain;

    /** @param plain null = mọi dòng đều là bí mật; ngược lại dòng i true thì giữ nguyên sau wipe (vd tên đăng nhập) */
    IssueSecretBox(String[] captions, char[][] values, boolean[] plain) {
        this.captions = captions.clone();
        this.values = new char[values.length][];
        for (int i = 0; i < values.length; i++) this.values[i] = values[i] == null ? new char[0] : values[i].clone();
        this.plain = plain == null ? new boolean[captions.length] : plain.clone();
        setOpaque(false);
        setPreferredSize(new Dimension(520, PAD * 2 + ROW_H * captions.length));
    }

    private boolean wiped;

    boolean isWiped() { return wiped; }

    /** Bản sao giá trị dòng i để xuất file; người gọi phải tự xóa mảng sau khi dùng. Null nếu dòng đó đã bị xóa. */
    char[] copyOf(int i) { return values[i] == null ? null : values[i].clone(); }

    /** Xóa mọi dòng bí mật (dòng "plain" như tên đăng nhập được giữ lại). */
    void wipe() {
        for (int i = 0; i < values.length; i++) {
            if (plain[i]) continue;
            if (values[i] != null) Arrays.fill(values[i], '\0');
            values[i] = null;
        }
        wiped = true;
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
        int split = Math.min(190, w / 3);
        for (int i = 0; i < captions.length; i++) {
            int y0 = PAD + i * ROW_H;
            if (i > 0) {
                g2.setColor(Theme.hex("#FDE68A"));
                g2.fillRect(PAD, y0, w - PAD * 2, 1);
            }
            g2.setFont(Theme.FONT_LABEL);
            g2.setColor(Theme.TEXT_SECONDARY);
            g2.drawString(captions[i], PAD, y0 + ROW_H / 2 + 5);
            char[] v = values[i];
            if (v == null) {
                g2.setFont(Theme.FONT_LABEL);
                g2.setColor(Theme.TEXT_DISABLED);
                g2.drawString("— đã xóa khỏi màn hình —", PAD + split, y0 + ROW_H / 2 + 5);
                continue;
            }
            g2.setFont(new Font(Font.MONOSPACED, Font.BOLD, v.length > 16 ? 18 : 22));
            g2.setColor(Theme.TEXT);
            FontMetrics fm = g2.getFontMetrics();
            int x = PAD + split;
            char[] one = new char[1];   // vẽ từng ký tự, không tạo String
            for (char c : v) {
                one[0] = c;
                g2.drawChars(one, 0, 1, x, y0 + ROW_H / 2 + 7);
                x += fm.charWidth(c) + 3;
            }
            one[0] = '\u0000';
        }
        g2.dispose();
    }
}
