package com.smartresident.ui.components;

import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;
import java.awt.geom.RoundRectangle2D;

/** Khung dựng sẵn: card (nền surface, viền 1px, bo 6, padding 16), tiêu đề section... */
public final class Panels {
    private Panels() {}

    /** Card trống, BorderLayout, padding 16. */
    public static JPanel card() { return card(new BorderLayout()); }

    public static JPanel card(LayoutManager lm) { return new CardPanel(lm, Theme.SP_L); }

    public static JPanel card(LayoutManager lm, int padding) { return new CardPanel(lm, padding); }

    /** Card có tiêu đề section (16 đậm) ở trên; thêm nội dung vào CENTER của panel trả về. */
    public static JPanel card(String title) {
        JPanel p = card();
        p.add(section(title), BorderLayout.NORTH);
        ((JComponent) p.getComponent(0)).setBorder(BorderFactory.createEmptyBorder(0, 0, Theme.SP_M, 0));
        return p;
    }

    /** Nhãn tiêu đề section cỡ 16 đậm. */
    public static JLabel section(String text) {
        return Theme.label(text, Theme.FONT_SECTION, Theme.TEXT);
    }

    /** Panel trong suốt, dùng làm thân màn hình. */
    public static JPanel transparent(LayoutManager lm) {
        JPanel p = new JPanel(lm);
        p.setOpaque(false);
        return p;
    }

    public static Component vgap(int h) { return Box.createVerticalStrut(h); }
    public static Component hgap(int w) { return Box.createHorizontalStrut(w); }

    static final class CardPanel extends JPanel {
        CardPanel(LayoutManager lm, int padding) {
            super(lm);
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder(padding + 1, padding + 1, padding + 1, padding + 1));
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            g2.setColor(Theme.SURFACE);
            g2.fill(new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), Theme.ARC * 2, Theme.ARC * 2));
            g2.setColor(Theme.BORDER);
            g2.draw(new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1, getHeight() - 1, Theme.ARC * 2, Theme.ARC * 2));
            g2.dispose();
            super.paintComponent(g);
        }
    }
}
