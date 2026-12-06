package com.smartresident.ui.components;

import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;

/** Thẻ KPI: nhãn nhỏ xám + giá trị lớn đậm (Dashboard UI-02). */
public class KpiCard extends JPanel {
    private final JLabel label = Theme.label("", Theme.FONT_BODY, Theme.TEXT_SECONDARY);
    private final JLabel value = Theme.label("", Theme.FONT_KPI.deriveFont(22f), Theme.TEXT);

    public KpiCard(String label, String value) {
        super(new BorderLayout(0, 6));
        setOpaque(false);
        setBorder(BorderFactory.createEmptyBorder(17, 17, 17, 17));
        add(this.label, BorderLayout.NORTH);
        add(this.value, BorderLayout.CENTER);
        setLabel(label);
        setValue(value);
    }

    public void setLabel(String s) { label.setText(s); }
    public void setValue(String s) { value.setText(s); }
    public String getValue() { return value.getText(); }

    @Override public Dimension getMinimumSize() { return new Dimension(120, 86); }

    @Override protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setColor(Theme.SURFACE);
        g2.fillRoundRect(0, 0, getWidth(), getHeight(), Theme.ARC * 2, Theme.ARC * 2);
        g2.setColor(Theme.BORDER);
        g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, Theme.ARC * 2, Theme.ARC * 2);
        g2.dispose();
        super.paintComponent(g);
    }
}
