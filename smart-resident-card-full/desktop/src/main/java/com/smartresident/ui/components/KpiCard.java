package com.smartresident.ui.components;

import com.smartresident.ui.theme.Icons;
import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;
import java.awt.geom.RoundRectangle2D;

/**
 * Thẻ KPI: nhãn nhỏ xám + giá trị lớn đậm (Dashboard UI-02). Bản đầy đủ có thêm icon trong ô màu nhạt (theo màu nhấn),
 * dải màu mảnh ở mép trái và dòng ghi chú nhỏ bên dưới giá trị (vd "▲ 2 so với hôm qua").
 */
public class KpiCard extends JPanel {
    private final JLabel label = Theme.label("", Theme.FONT_BODY, Theme.TEXT_SECONDARY);
    private final JLabel value = Theme.label("", Theme.FONT_KPI.deriveFont(24f), Theme.TEXT);
    private final JLabel hint = Theme.label(" ", Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
    private final Color accent;
    private final boolean withIcon;

    public KpiCard(String label, String value) { this(label, value, null, null); }

    /** @param icon tên icon Font Awesome (null = thẻ đơn giản không icon); @param accent màu nhấn (null = PRIMARY) */
    public KpiCard(String label, String value, String icon, Color accent) {
        super(new BorderLayout(icon == null ? 0 : 14, 0));
        this.accent = accent == null ? Theme.PRIMARY : accent;
        this.withIcon = icon != null;
        setOpaque(false);
        JPanel text = new JPanel();
        text.setOpaque(false);
        text.setLayout(new BoxLayout(text, BoxLayout.Y_AXIS));
        this.label.setAlignmentX(LEFT_ALIGNMENT);
        this.value.setAlignmentX(LEFT_ALIGNMENT);
        this.hint.setAlignmentX(LEFT_ALIGNMENT);
        text.add(this.label);
        text.add(Box.createVerticalStrut(icon == null ? 6 : 2));
        text.add(this.value);
        if (icon != null) {
            text.add(Box.createVerticalStrut(2));
            this.hint.setVisible(false);   // chỉ hiện khi có ghi chú
            text.add(this.hint);
        }
        add(text, BorderLayout.CENTER);
        if (icon != null) {
            setBorder(BorderFactory.createEmptyBorder(16, 20, 16, 14));
            add(new IconBadge(icon), BorderLayout.WEST);
        } else {
            setBorder(BorderFactory.createEmptyBorder(17, 17, 17, 17));
        }
        setLabel(label);
        setValue(value);
    }

    public void setLabel(String s) { label.setText(s); }
    public void setValue(String s) { value.setText(s); }
    public String getValue() { return value.getText(); }

    /** Dòng ghi chú dưới giá trị; {@code color} null = màu phụ mặc định. */
    public void setHint(String text, Color color) {
        hint.setText(text == null || text.isBlank() ? " " : text);
        hint.setVisible(text != null && !text.isBlank());
        hint.setForeground(color == null ? Theme.TEXT_SECONDARY : color);
    }

    @Override public Dimension getMinimumSize() { return new Dimension(120, 86); }

    @Override protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        RoundRectangle2D box = new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), Theme.ARC * 2, Theme.ARC * 2);
        g2.setColor(Theme.SURFACE);
        g2.fill(box);
        if (withIcon) {
            Shape old = g2.getClip();
            g2.clip(box);
            g2.setColor(accent);
            g2.fillRect(0, 0, 4, getHeight());   // dải màu mép trái
            g2.setClip(old);
        }
        g2.setColor(Theme.BORDER);
        g2.draw(new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1, getHeight() - 1, Theme.ARC * 2, Theme.ARC * 2));
        g2.dispose();
        super.paintComponent(g);
    }

    /** Ô vuông bo tròn màu nhạt chứa icon màu nhấn. */
    private final class IconBadge extends JComponent {
        private final String icon;

        IconBadge(String icon) {
            this.icon = icon;
            setPreferredSize(new Dimension(44, 44));
        }

        @Override public Dimension getMaximumSize() { return getPreferredSize(); }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int y = (getHeight() - 44) / 2;
            g2.setColor(Theme.alpha(accent, 30));
            g2.fill(new RoundRectangle2D.Float(0, y, 44, 44, 14, 14));
            Icons.get(icon, 18, accent).paintIcon(this, g2, 13, y + 13);
            g2.dispose();
        }
    }
}
