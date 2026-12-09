package com.smartresident.ui.screens;

import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import javax.swing.table.TableCellRenderer;
import javax.swing.table.TableColumnModel;
import java.awt.*;
import java.awt.geom.Ellipse2D;
import java.awt.geom.RoundRectangle2D;

/**
 * Renderer riêng cho bảng Cư dân: mã cư dân chữ phụ đậm, họ tên kèm avatar chữ cái đầu (màu theo tên),
 * căn hộ dạng chip. Gọi {@link #apply(JTable)} sau mỗi lần DataTable.setRows (vì setRows gán lại renderer mặc định).
 */
final class ResidentTableStyle {
    private ResidentTableStyle() {}

    /** Kiểu hiển thị của một cột. */
    enum Kind { CODE, NAME, CHIP }

    private static final Color[] AVATAR = {
            Theme.hex("#2563EB"), Theme.hex("#7C3AED"), Theme.hex("#DB2777"), Theme.hex("#EA580C"),
            Theme.hex("#059669"), Theme.hex("#0891B2"), Theme.hex("#4F46E5"), Theme.hex("#CA8A04")};

    /** Bố cục bảng Cư dân: mã đậm, họ tên kèm avatar, căn hộ dạng chip. */
    static void apply(JTable t) { apply(t, Kind.CODE, Kind.NAME, null, Kind.CHIP); }

    /** Gán kiểu theo chỉ số cột model (null = giữ renderer mặc định của DataTable). Gọi lại sau mỗi lần setRows. */
    static void apply(JTable t, Kind... kinds) {
        TableColumnModel cm = t.getColumnModel();
        for (int i = 0; i < cm.getColumnCount(); i++) {
            int mi = cm.getColumn(i).getModelIndex();
            if (mi < kinds.length && kinds[mi] != null) cm.getColumn(i).setCellRenderer(new Cell(kinds[mi]));
        }
    }

    private static final class Cell extends JComponent implements TableCellRenderer {
        private final Kind kind;
        private String text = "";

        Cell(Kind kind) { this.kind = kind; }

        @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean foc, int row, int col) {
            text = v == null ? "" : v.toString();
            setBackground(sel ? Theme.TABLE_SELECTION : (row % 2 == 1 ? Theme.TABLE_ZEBRA : Theme.SURFACE));
            setToolTipText(text.isEmpty() ? null : text);
            return this;
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2.setColor(getBackground());
            g2.fillRect(0, 0, getWidth(), getHeight());
            int h = getHeight();
            if (text.isEmpty()) {
                g2.setFont(Theme.FONT_BODY);
                g2.setColor(Theme.TEXT_SECONDARY);
                FontMetrics fm = g2.getFontMetrics();
                g2.drawString("—", 12, (h - fm.getHeight()) / 2 + fm.getAscent());
            } else if (kind == Kind.NAME) {
                int d = 26, x = 12, y = (h - d) / 2;
                Color c = AVATAR[Math.floorMod(text.hashCode(), AVATAR.length)];
                g2.setColor(Theme.alpha(c, 36));
                g2.fill(new Ellipse2D.Float(x, y, d, d));
                g2.setColor(c);
                g2.setFont(Theme.font(11, Font.BOLD));
                FontMetrics fm = g2.getFontMetrics();
                String ini = initials(text);
                g2.drawString(ini, x + (d - fm.stringWidth(ini)) / 2f, y + (d - fm.getHeight()) / 2f + fm.getAscent());
                g2.setFont(Theme.font(12, Font.BOLD));
                g2.setColor(Theme.TEXT);
                fm = g2.getFontMetrics();
                g2.drawString(clip(text, fm, getWidth() - x - d - 22), x + d + 10, (h - fm.getHeight()) / 2 + fm.getAscent());
            } else if (kind == Kind.CHIP) {
                g2.setFont(Theme.font(11, Font.BOLD));
                FontMetrics fm = g2.getFontMetrics();
                int w = fm.stringWidth(text) + 16, ch = 22, y = (h - ch) / 2;
                g2.setColor(Theme.TABLE_HEADER_BG);
                g2.fill(new RoundRectangle2D.Float(12, y, w, ch, 8, 8));
                g2.setColor(Theme.BORDER);
                g2.draw(new RoundRectangle2D.Float(12.5f, y + .5f, w - 1, ch - 1, 8, 8));
                g2.setColor(Theme.TEXT);
                g2.drawString(text, 20, y + (ch - fm.getHeight()) / 2 + fm.getAscent());
            } else {
                g2.setFont(Theme.font(12, Font.BOLD));
                g2.setColor(Theme.TEXT_SECONDARY);
                FontMetrics fm = g2.getFontMetrics();
                g2.drawString(text, 12, (h - fm.getHeight()) / 2 + fm.getAscent());
            }
            g2.dispose();
        }

        private static String initials(String name) {
            String[] p = name.trim().split("\\s+");
            if (p.length == 1) return p[0].substring(0, 1).toUpperCase();
            return (p[p.length - 2].substring(0, 1) + p[p.length - 1].substring(0, 1)).toUpperCase();
        }

        private static String clip(String s, FontMetrics fm, int max) {
            if (fm.stringWidth(s) <= max) return s;
            while (s.length() > 1 && fm.stringWidth(s + "…") > max) s = s.substring(0, s.length() - 1);
            return s + "…";
        }
    }
}
