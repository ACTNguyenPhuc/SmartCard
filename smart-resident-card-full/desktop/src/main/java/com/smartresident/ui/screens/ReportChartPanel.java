package com.smartresident.ui.screens;

import com.smartresident.report.model.ChartSeries;
import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.math.BigDecimal;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Biểu đồ cột / đường tự vẽ bằng Java2D cho {@link ChartSeries} ("BAR" hoặc "LINE"): trục Y với thang "đẹp", lưới ngang nhẹ,
 * nhãn trục X (tự thưa bớt/cắt ngắn), nhãn giá trị trên cột khi ít cột, làm nổi bật + tooltip khi rê chuột.
 * Màu lấy từ {@link Theme} lúc vẽ (đổi theme sáng/tối được). Không dùng thư viện ngoài.
 */
public final class ReportChartPanel extends JComponent {
    private static final Pattern ISO_DATE = Pattern.compile("^(\\d{4})-(\\d{2})-(\\d{2})$");

    private ChartSeries series;
    private int hover = -1;
    // hình học của lần vẽ gần nhất (dùng cho hit-test)
    private double plotX, plotY, plotW, plotH, slot;
    private int count;

    public ReportChartPanel() {
        setOpaque(false);
        setFont(Theme.FONT_SMALL);
        ToolTipManager.sharedInstance().registerComponent(this);
        MouseAdapter ma = new MouseAdapter() {
            @Override public void mouseMoved(MouseEvent e) {
                int i = indexAt(e.getPoint());
                if (i != hover) { hover = i; repaint(); }
            }
            @Override public void mouseExited(MouseEvent e) {
                if (hover != -1) { hover = -1; repaint(); }
            }
        };
        addMouseMotionListener(ma);
        addMouseListener(ma);
    }

    public void setSeries(ChartSeries s) {
        this.series = s;
        this.hover = -1;
        repaint();
    }

    public ChartSeries series() { return series; }

    @Override public Dimension getPreferredSize() { return new Dimension(420, 260); }
    @Override public Dimension getMinimumSize() { return new Dimension(220, 160); }

    // ------------------------------------------------------------------ tương tác

    private int indexAt(Point p) {
        if (series == null || count == 0 || slot <= 0) return -1;
        if (p.x < plotX || p.x > plotX + plotW || p.y < plotY - 12 || p.y > plotY + plotH + 24) return -1;
        int i = (int) ((p.x - plotX) / slot);
        return i >= 0 && i < count ? i : -1;
    }

    @Override public String getToolTipText(MouseEvent e) {
        int i = indexAt(e.getPoint());
        if (i < 0 || series == null) return null;
        String name = series.name() == null || series.name().isBlank() ? "" : series.name() + " — ";
        return name + shortLabel(series.labels().get(i), true) + ": " + fmt(series.values().get(i));
    }

    // ------------------------------------------------------------------ vẽ

    @Override protected void paintComponent(Graphics g0) {
        Graphics2D g = (Graphics2D) g0.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        try {
            int w = getWidth(), h = getHeight();
            g.setFont(getFont());
            FontMetrics fm = g.getFontMetrics();
            count = series == null ? 0 : series.values().size();
            if (count == 0) {
                String m = "Không có dữ liệu để vẽ biểu đồ";
                g.setColor(Theme.TEXT_SECONDARY);
                g.drawString(m, (w - fm.stringWidth(m)) / 2, h / 2);
                return;
            }
            double[] v = new double[count];
            double min = 0, max = 0;
            for (int i = 0; i < count; i++) {
                v[i] = series.values().get(i) == null ? 0 : series.values().get(i).doubleValue();
                min = Math.min(min, v[i]);
                max = Math.max(max, v[i]);
            }
            double[] sc = niceScale(min, max, 4);
            double lo = sc[0], hi = sc[1], step = sc[2];

            int yLabW = 0;
            for (double t = lo; t <= hi + step * 0.001; t += step) yLabW = Math.max(yLabW, fm.stringWidth(tick(t, step)));
            // nhãn trục X: ngày -> thưa bớt theo độ rộng; nhóm chữ (tiện ích, trạng thái...) -> xuống tối đa 2 dòng
            String[] labs = new String[count];
            boolean dateMode = true;
            int maxLab = 0;
            for (int i = 0; i < count; i++) {
                String raw = series.labels().get(i);
                labs[i] = shortLabel(raw, false);
                if (raw == null || !ISO_DATE.matcher(raw).matches()) dateMode = false;
                maxLab = Math.max(maxLab, fm.stringWidth(labs[i]));
            }
            int left = yLabW + 14, right = 10, top = 20, bottom = fm.getHeight() * (dateMode ? 1 : 2) + 14;
            plotX = left;
            plotY = top;
            plotW = Math.max(10, w - left - right);
            plotH = Math.max(10, h - top - bottom);
            slot = plotW / count;

            // lưới ngang + nhãn trục Y
            for (double t = lo; t <= hi + step * 0.001; t += step) {
                double y = yOf(t, lo, hi);
                g.setColor(Math.abs(t) < step * 0.001 ? Theme.hex("#CBD5E1") : Theme.BORDER);
                g.draw(new java.awt.geom.Line2D.Double(plotX, y, plotX + plotW, y));
                String s = tick(t, step);
                g.setColor(Theme.TEXT_SECONDARY);
                g.drawString(s, (float) (plotX - 8 - fm.stringWidth(s)), (float) (y + fm.getAscent() / 2.0 - 1));
            }
            double y0 = yOf(0, lo, hi);

            // làm nổi cột đang rê chuột
            if (hover >= 0 && hover < count) {
                g.setColor(Theme.alpha(Theme.PRIMARY, 14));
                g.fill(new Rectangle2D.Double(plotX + slot * hover, plotY, slot, plotH));
            }

            boolean line = series.type() != null && series.type().equalsIgnoreCase("LINE");
            if (line) paintLine(g, v, lo, hi, y0, fm);
            else paintBars(g, v, lo, hi, y0, fm);

            // vẽ nhãn trục X
            int baseY = (int) (plotY + plotH + fm.getAscent() + 8);
            g.setColor(Theme.TEXT_SECONDARY);
            if (dateMode || slot < 44) {
                int stride = Math.max(1, (int) Math.ceil((maxLab + 10) / slot));
                int avail = (int) Math.max(24, Math.min(maxLab, slot * stride - 8));
                for (int i = 0; i < count; i += stride) {
                    String s = ellipsize(labs[i], fm, avail);
                    double cx = plotX + slot * (i + 0.5);
                    g.drawString(s, (float) (cx - fm.stringWidth(s) / 2.0), baseY);
                }
            } else {
                int avail = (int) (slot - 8);
                for (int i = 0; i < count; i++) {
                    String[] ln = wrap2(labs[i], fm, avail);
                    double cx = plotX + slot * (i + 0.5);
                    for (int k = 0; k < ln.length; k++)
                        g.drawString(ln[k], (float) (cx - fm.stringWidth(ln[k]) / 2.0), baseY + k * fm.getHeight());
                }
            }
        } finally {
            g.dispose();
        }
    }

    private void paintBars(Graphics2D g, double[] v, double lo, double hi, double y0, FontMetrics fm) {
        double bw = Math.min(48, slot * 0.6);
        boolean showValues = count <= 16 && slot >= 30;
        for (int i = 0; i < count; i++) {
            double x = plotX + slot * i + (slot - bw) / 2;
            double y1 = yOf(v[i], lo, hi);
            double topY = Math.min(y0, y1), hgt = Math.max(Math.abs(y0 - y1), v[i] == 0 ? 0 : 1.5);
            if (hgt > 0) {
                Shape oldClip = g.getClip();
                g.clip(new Rectangle2D.Double(x, topY, bw, hgt));
                g.setColor(i == hover ? Theme.PRIMARY_HOVER : Theme.PRIMARY);
                // bo góc phần đầu cột: vẽ hình bo cao hơn rồi cắt theo hộp cột
                double extra = 8;
                if (v[i] >= 0) g.fill(new RoundRectangle2D.Double(x, topY, bw, hgt + extra, 8, 8));
                else g.fill(new RoundRectangle2D.Double(x, topY - extra, bw, hgt + extra, 8, 8));
                g.setClip(oldClip);
            }
            if (showValues) {
                String s = fmt(series.values().get(i));
                g.setColor(Theme.TEXT);
                float ty = v[i] >= 0 ? (float) (topY - 5) : (float) (topY + hgt + fm.getAscent() + 2);
                g.drawString(s, (float) (x + bw / 2 - fm.stringWidth(s) / 2.0), ty);
            }
        }
    }

    private void paintLine(Graphics2D g, double[] v, double lo, double hi, double y0, FontMetrics fm) {
        double[] xs = new double[count], ys = new double[count];
        for (int i = 0; i < count; i++) {
            xs[i] = plotX + slot * (i + 0.5);
            ys[i] = yOf(v[i], lo, hi);
        }
        if (count > 1) {
            Path2D.Double area = new Path2D.Double();
            area.moveTo(xs[0], y0);
            for (int i = 0; i < count; i++) area.lineTo(xs[i], ys[i]);
            area.lineTo(xs[count - 1], y0);
            area.closePath();
            g.setColor(Theme.alpha(Theme.PRIMARY, 28));
            g.fill(area);
            Path2D.Double path = new Path2D.Double();
            path.moveTo(xs[0], ys[0]);
            for (int i = 1; i < count; i++) path.lineTo(xs[i], ys[i]);
            g.setColor(Theme.PRIMARY);
            g.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.draw(path);
            g.setStroke(new BasicStroke(1f));
        }
        boolean showValues = count <= 16 && slot >= 34;
        for (int i = 0; i < count; i++) {
            double r = i == hover ? 5 : 4;
            g.setColor(Theme.SURFACE);
            g.fill(new java.awt.geom.Ellipse2D.Double(xs[i] - r, ys[i] - r, 2 * r, 2 * r));
            g.setColor(Theme.PRIMARY);
            g.setStroke(new BasicStroke(2f));
            g.draw(new java.awt.geom.Ellipse2D.Double(xs[i] - r, ys[i] - r, 2 * r, 2 * r));
            g.setStroke(new BasicStroke(1f));
            if (showValues) {
                String s = fmt(series.values().get(i));
                g.setColor(Theme.TEXT);
                g.drawString(s, (float) (xs[i] - fm.stringWidth(s) / 2.0), (float) (ys[i] - 9));
            }
        }
    }

    private double yOf(double value, double lo, double hi) {
        return plotY + plotH - (value - lo) / (hi - lo) * plotH;
    }

    // ------------------------------------------------------------------ tiện ích

    /** Thang "đẹp": {lo, hi, step} bao phủ [min,max] (min ≤ 0 ≤ max) với khoảng ~{@code ticks} bước. */
    static double[] niceScale(double min, double max, int ticks) {
        double lo = Math.min(0, min), hi = Math.max(0, max);
        if (hi - lo < 1e-9) hi = lo + 1;
        double step = niceNum((hi - lo) / ticks);
        double nlo = Math.floor(lo / step) * step;
        double nhi = Math.ceil(hi / step) * step;
        if (nhi - nlo < step) nhi = nlo + step;
        return new double[]{nlo, nhi, step};
    }

    private static double niceNum(double range) {
        double exp = Math.floor(Math.log10(range));
        double f = range / Math.pow(10, exp);
        double nf = f <= 1 ? 1 : f <= 2 ? 2 : f <= 2.5 ? 2.5 : f <= 5 ? 5 : 10;
        if (nf == 2.5 && exp < 0) nf = 2;
        return nf * Math.pow(10, exp);
    }

    private static String tick(double t, double step) {
        if (step >= 1 && Math.abs(t - Math.rint(t)) < 1e-9) return String.format(Locale.US, "%,d", (long) Math.rint(t));
        return String.format(Locale.US, step < 0.1 ? "%,.2f" : "%,.1f", t);
    }

    static String fmt(BigDecimal v) {
        if (v == null) return "—";
        BigDecimal s = v.stripTrailingZeros();
        if (s.scale() <= 0) return String.format(Locale.US, "%,d", s.toBigInteger());
        return String.format(Locale.US, "%,.1f", v);
    }

    /** "2026-12-01" -> "01/12" (ngắn) hoặc "01/12/2026" (đầy đủ, cho tooltip); chuỗi khác giữ nguyên. */
    static String shortLabel(String s, boolean full) {
        if (s == null) return "";
        java.util.regex.Matcher m = ISO_DATE.matcher(s);
        if (m.matches()) return full ? m.group(3) + "/" + m.group(2) + "/" + m.group(1) : m.group(3) + "/" + m.group(2);
        return s;
    }

    /** Tách nhãn thành tối đa 2 dòng vừa {@code maxW} (ngắt ở khoảng trắng); dòng cuối cắt "…" nếu vẫn dài. */
    private static String[] wrap2(String s, FontMetrics fm, int maxW) {
        if (fm.stringWidth(s) <= maxW) return new String[]{s};
        int cut = -1;
        for (int i = 1; i < s.length(); i++) {
            if ((s.charAt(i) == ' ' || s.charAt(i) == '_') && fm.stringWidth(s.substring(0, i)) <= maxW) cut = i;
        }
        if (cut < 0) return new String[]{ellipsize(s, fm, maxW)};
        return new String[]{s.substring(0, cut).trim(), ellipsize(s.substring(cut).trim(), fm, maxW)};
    }

    private static String ellipsize(String s, FontMetrics fm, int maxW) {
        if (fm.stringWidth(s) <= maxW) return s;
        String e = "…";
        int n = s.length();
        while (n > 1 && fm.stringWidth(s.substring(0, n) + e) > maxW) n--;
        return s.substring(0, n) + e;
    }
}
