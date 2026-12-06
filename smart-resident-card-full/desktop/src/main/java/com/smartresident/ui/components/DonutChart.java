package com.smartresident.ui.components;

import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;
import java.awt.geom.Arc2D;
import java.util.ArrayList;
import java.util.List;

/** Biểu đồ vành khuyên tự vẽ + chú giải (nhãn, số lượng, %) bên phải; tổng ở giữa vành. */
public class DonutChart extends JComponent {
    public record Slice(String label, long value, Color color) {}

    private final List<Slice> slices = new ArrayList<>();
    private String centerCaption = "Tổng";

    public DonutChart() {
        setOpaque(false);
        setPreferredSize(new Dimension(280, 170));
    }

    public void setData(List<Slice> data, String centerCaption) {
        slices.clear();
        slices.addAll(data);
        this.centerCaption = centerCaption;
        repaint();
    }

    @Override protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        int w = getWidth(), h = getHeight();
        long total = 0;
        for (Slice s : slices) total += s.value();
        int d = Math.min(h - 8, Math.max(80, (int) (w * 0.44)));
        int x = 4, y = (h - d) / 2;
        float thick = Math.max(12f, d * 0.17f);
        Arc2D.Double arc = new Arc2D.Double(x + thick / 2, y + thick / 2, d - thick, d - thick, 90, 0, Arc2D.OPEN);
        // vòng nền
        g2.setStroke(new BasicStroke(thick, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND));
        g2.setColor(Theme.alpha(Theme.BORDER, 160));
        arc.setAngleExtent(360);
        g2.draw(arc);
        if (total > 0) {
            double start = 90;
            for (Slice s : slices) {
                double ext = -360.0 * s.value() / total;
                if (s.value() <= 0) continue;
                arc.setAngleStart(start);
                arc.setAngleExtent(slices.size() == 1 ? ext : ext + (ext < -3 ? 1.2 : 0));   // khe hở nhỏ giữa các cung
                g2.setColor(s.color());
                g2.draw(arc);
                start += ext;
            }
        }
        // số tổng ở giữa
        String big = String.valueOf(total);
        g2.setFont(Theme.font(24, Font.BOLD));
        FontMetrics fm = g2.getFontMetrics();
        g2.setColor(Theme.TEXT);
        g2.drawString(big, x + (d - fm.stringWidth(big)) / 2, y + d / 2 + 4);
        g2.setFont(Theme.FONT_SMALL);
        fm = g2.getFontMetrics();
        g2.setColor(Theme.TEXT_SECONDARY);
        g2.drawString(centerCaption, x + (d - fm.stringWidth(centerCaption)) / 2, y + d / 2 + 20);

        // chú giải
        int lx = x + d + 18;
        int rows = Math.max(1, slices.size());
        int rowH = 24;
        int ly = Math.max(6, (h - rows * rowH) / 2);
        for (Slice s : slices) {
            g2.setColor(s.color());
            g2.fillOval(lx, ly + 7, 10, 10);
            g2.setFont(Theme.FONT_BODY);
            g2.setColor(Theme.TEXT);
            String val = String.valueOf(s.value());
            Font valFont = Theme.font(12, Font.BOLD);
            int valW = g2.getFontMetrics(valFont).stringWidth(val);
            // nhãn cắt bớt (…) để không đè lên số
            String name = s.label();
            FontMetrics nm = g2.getFontMetrics();
            int room = w - 4 - valW - 10 - (lx + 18);
            while (name.length() > 1 && nm.stringWidth(name) > room) name = name.substring(0, name.length() - 1);
            if (!name.equals(s.label())) name = name.trim() + "…";
            g2.drawString(name, lx + 18, ly + 16);
            g2.setFont(valFont);
            g2.setColor(Theme.TEXT);
            g2.drawString(val, w - valW - 4, ly + 16);
            ly += rowH;
        }
        g2.dispose();
    }
}
