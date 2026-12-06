package com.smartresident.ui.components;

import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleFunction;

/**
 * Biểu đồ cột nhóm tự vẽ (Java2D) cho Dashboard: 1–2 chuỗi, nhãn trục X, số trên đầu cột, vạch lưới mờ,
 * cột "hôm nay" được tô nền; rê chuột hiện tooltip chi tiết. Không phụ thuộc thư viện ngoài.
 */
public class BarChart extends JComponent {
    private List<String> labels = List.of();
    private double[][] values = new double[0][0];   // [chuỗi][điểm]
    private String[] seriesNames = {};
    private Color[] colors = {};
    private int highlight = -1;
    private DoubleFunction<String> format = v -> String.valueOf(Math.round(v));
    private DoubleFunction<String> tipFormat = null;
    private String emptyText = "Chưa có dữ liệu";
    private final List<Rectangle> hit = new ArrayList<>();

    public BarChart() {
        setOpaque(false);
        setPreferredSize(new Dimension(300, 170));
        ToolTipManager.sharedInstance().registerComponent(this);
    }

    public BarChart setSeries(String[] names, Color[] colors) { this.seriesNames = names; this.colors = colors; return this; }

    /** Giá trị trên đầu cột (ngắn gọn) và trong tooltip (đầy đủ; null = dùng như trên đầu cột). */
    public BarChart setFormat(DoubleFunction<String> shortFmt, DoubleFunction<String> fullFmt) {
        this.format = shortFmt;
        this.tipFormat = fullFmt;
        return this;
    }

    public BarChart setEmptyText(String s) { this.emptyText = s; return this; }

    /** @param data data[chuỗi][điểm]; @param highlight chỉ số điểm được tô nền (-1 = không) */
    public void setData(List<String> labels, double[][] data, int highlight) {
        this.labels = labels;
        this.values = data;
        this.highlight = highlight;
        repaint();
    }

    @Override protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        hit.clear();
        int w = getWidth(), h = getHeight();
        int n = labels.size();
        double max = 0;
        for (double[] s : values) for (double v : s) max = Math.max(max, v);
        int top = 20, bottom = 24;
        int chartH = h - top - bottom;
        if (n == 0 || max <= 0 || chartH < 20) {
            g2.setFont(Theme.FONT_BODY);
            g2.setColor(Theme.TEXT_DISABLED);
            FontMetrics fm = g2.getFontMetrics();
            g2.drawString(emptyText, (w - fm.stringWidth(emptyText)) / 2, h / 2);
            if (n > 0) drawLabels(g2, w, h, bottom, n);
            g2.dispose();
            return;
        }
        // vạch lưới
        g2.setStroke(new BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, new float[]{3f, 4f}, 0f));
        g2.setColor(Theme.alpha(Theme.BORDER, 200));
        for (int i = 0; i <= 3; i++) {
            int y = top + chartH - Math.round(chartH * i / 3f);
            g2.drawLine(0, y, w, y);
        }
        g2.setStroke(new BasicStroke(1f));
        double slot = (double) w / n;
        int k = Math.max(1, values.length);
        double group = Math.min(slot * 0.62, 18 * k + 6);
        double barW = (group - (k - 1) * 3) / k;
        g2.setFont(Theme.font(10, Font.PLAIN));
        FontMetrics fm = g2.getFontMetrics();
        for (int i = 0; i < n; i++) {
            double x0 = i * slot;
            if (i == highlight) {
                g2.setColor(Theme.alpha(Theme.PRIMARY, 14));
                g2.fill(new RoundRectangle2D.Double(x0 + 2, top - 14, slot - 4, chartH + 14 + bottom - 4, 10, 10));
            }
            double gx = x0 + (slot - group) / 2;
            for (int s = 0; s < values.length; s++) {
                double v = values[s][i];
                int bh = (int) Math.round(chartH * (v / max));
                if (v > 0) bh = Math.max(bh, 3);
                double bx = gx + s * (barW + 3);
                int by = top + chartH - bh;
                Color c = colors.length > s ? colors[s] : Theme.PRIMARY;
                if (bh > 0) {
                    g2.setColor(c);
                    g2.fill(new RoundRectangle2D.Double(bx, by, barW, bh, 6, 6));
                    if (bh > 6) g2.fillRect((int) bx, by + bh / 2, (int) Math.ceil(barW), bh - bh / 2);   // đáy cột vuông
                }
                if (values.length == 1 && v > 0) {
                    String t = format.apply(v);
                    g2.setColor(Theme.TEXT_SECONDARY);
                    g2.drawString(t, (float) (bx + barW / 2 - fm.stringWidth(t) / 2.0), by - 4);
                }
            }
            hit.add(new Rectangle((int) x0, 0, (int) slot, h));
        }
        drawLabels(g2, w, h, bottom, n);
        g2.dispose();
    }

    private void drawLabels(Graphics2D g2, int w, int h, int bottom, int n) {
        double slot = (double) w / n;
        for (int i = 0; i < n; i++) {
            boolean hl = i == highlight;
            g2.setFont(hl ? Theme.font(11, Font.BOLD) : Theme.font(11, Font.PLAIN));
            g2.setColor(hl ? Theme.PRIMARY : Theme.TEXT_SECONDARY);
            FontMetrics fm = g2.getFontMetrics();
            String t = labels.get(i);
            g2.drawString(t, (float) (i * slot + (slot - fm.stringWidth(t)) / 2), h - 8);
        }
    }

    @Override public String getToolTipText(MouseEvent e) {
        for (int i = 0; i < hit.size(); i++) {
            if (hit.get(i).contains(e.getPoint())) {
                StringBuilder sb = new StringBuilder("<html><b>").append(labels.get(i)).append("</b>");
                for (int s = 0; s < values.length; s++) {
                    DoubleFunction<String> f = tipFormat != null ? tipFormat : format;
                    sb.append("<br>");
                    if (seriesNames.length > s) sb.append(seriesNames[s]).append(": ");
                    sb.append(f.apply(values[s][i]));
                }
                return sb.append("</html>").toString();
            }
        }
        return null;
    }

    /** 1,250,000 -> "1,3tr"; 600,000 -> "600k"; 850 -> "850". */
    public static String compactMoney(double v) {
        if (v >= 1_000_000) {
            double m = v / 1_000_000;
            return (m >= 10 ? String.valueOf(Math.round(m)) : String.format(java.util.Locale.US, "%.1f", m).replace('.', ',')) + "tr";
        }
        if (v >= 1_000) return Math.round(v / 1_000) + "k";
        return String.valueOf(Math.round(v));
    }
}
