package com.smartresident.ui.screens;

import com.smartresident.ui.components.StatusBadge;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Html;

import javax.swing.*;
import java.awt.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/** Tiện ích dựng giao diện dùng chung cho các màn Cư dân / Căn hộ (chỉ trong package ui.screens). */
final class ResidentUiKit {
    private ResidentUiKit() {}

    static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    static String date(LocalDate d) { return d == null ? "—" : DATE.format(d); }

    static String dateTime(LocalDateTime d) { return d == null ? "—" : DATE_TIME.format(d); }

    static boolean blank(String s) { return s == null || s.isBlank(); }

    static String orDash(String s) { return blank(s) ? "—" : s; }

    /** Nhãn tiếng Việt cho mã quan hệ (CHU_HO...) — mã lạ được giữ nguyên. */
    static String relationLabel(String code) {
        if (blank(code)) return "—";
        return switch (code) {
            case "CHU_HO" -> "Chủ hộ";
            case "THANH_VIEN" -> "Thành viên";
            case "NGUOI_THUE" -> "Người thuê";
            case "KHAC" -> "Khác";
            default -> code;
        };
    }

    /** Che bớt giấy tờ định danh khi hiển thị (giữ 3 ký tự đầu và 3 ký tự cuối). */
    static String maskId(String id) {
        if (blank(id)) return "—";
        if (id.length() <= 6) return id;
        return id.substring(0, 3) + "•".repeat(id.length() - 6) + id.substring(id.length() - 3);
    }

    // ---------------------------------------------------------------- khối dựng panel chi tiết

    /** Panel BoxLayout dọc, bám chiều rộng viewport khi đặt trong JScrollPane. */
    static final class VPanel extends JPanel implements Scrollable {
        VPanel() {
            setOpaque(false);
            setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        }
        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle r, int o, int d) { return 16; }
        @Override public int getScrollableBlockIncrement(Rectangle r, int o, int d) { return o == SwingConstants.VERTICAL ? r.height - 32 : r.width; }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }

    static JScrollPane scroll(JComponent view) {
        JScrollPane sp = new JScrollPane(view, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        sp.setBorder(BorderFactory.createEmptyBorder());
        sp.setOpaque(false);
        sp.getViewport().setOpaque(false);
        sp.getVerticalScrollBar().setUnitIncrement(16);
        return sp;
    }

    static <T extends JComponent> T left(T c) {
        c.setAlignmentX(Component.LEFT_ALIGNMENT);
        return c;
    }

    static Component gap(int h) { return Box.createVerticalStrut(h); }

    /** Tiêu đề nhóm trong panel chi tiết. */
    static JComponent section(String title) {
        JLabel l = Theme.label(title, Theme.FONT_LABEL_BOLD, Theme.TEXT);
        l.setBorder(BorderFactory.createEmptyBorder(0, 0, 8, 0));
        return left(l);
    }

    /** Đường kẻ mảnh ngăn các nhóm. */
    static JComponent divider() {
        JPanel p = new JPanel();
        p.setBackground(Theme.BORDER);
        p.setPreferredSize(new Dimension(10, 1));
        p.setMaximumSize(new Dimension(Integer.MAX_VALUE, 1));
        return left(p);
    }

    /** Hàng "nhãn: giá trị" (nhãn xám 12, giá trị đen 12, tự xuống dòng). */
    static JComponent kv(String label, String value) {
        JLabel v = new JLabel(Html.wrap(orDash(value), 190));
        v.setFont(Theme.FONT_BODY);
        v.setForeground(Theme.TEXT);
        v.setVerticalAlignment(SwingConstants.TOP);
        return kvRow(label, v);
    }

    static JComponent kvBadge(String label, String status) {
        JPanel holder = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        holder.setOpaque(false);
        if (blank(status)) holder.add(Theme.label("—", Theme.FONT_BODY, Theme.TEXT_SECONDARY));
        else holder.add(StatusBadge.of(status));
        return kvRow(label, holder);
    }

    private static JComponent kvRow(String label, JComponent value) {
        JPanel p = new JPanel(new BorderLayout(8, 0));
        p.setOpaque(false);
        JLabel l = Theme.label(label, Theme.FONT_BODY, Theme.TEXT_SECONDARY);
        l.setVerticalAlignment(SwingConstants.TOP);
        l.setPreferredSize(new Dimension(88, 22));
        l.setBorder(BorderFactory.createEmptyBorder(2, 0, 0, 0));
        value.setBorder(BorderFactory.createEmptyBorder(2, 0, 0, 0));
        p.add(l, BorderLayout.WEST);
        p.add(value, BorderLayout.CENTER);
        p.setMaximumSize(new Dimension(Integer.MAX_VALUE, p.getPreferredSize().height));
        return left(p);
    }

    /**
     * SearchBar của nền tảng có khoảng đệm 16px ở mép trái (FlowLayout hgap) khiến ô tìm lệch so với bảng.
     * Bọc lại và dịch sang trái {@code dx} px để căn lề với bảng (lỗi ở component dùng chung, làm vòng ở đây).
     */
    static JComponent flushLeft(JComponent c, int dx) {
        if (dx == 0 || true) return c;   // SearchBar đã sửa gốc (hgap 0): không cần bù nữa
        JPanel w = new JPanel(new LayoutManager() {
            @Override public void addLayoutComponent(String name, Component comp) {}
            @Override public void removeLayoutComponent(Component comp) {}
            @Override public Dimension preferredLayoutSize(Container p) {
                Dimension d = c.getPreferredSize();
                return new Dimension(Math.max(0, d.width - dx), d.height);
            }
            @Override public Dimension minimumLayoutSize(Container p) { return new Dimension(0, c.getMinimumSize().height); }
            @Override public void layoutContainer(Container p) { c.setBounds(-dx, 0, p.getWidth() + dx, p.getHeight()); }
        });
        w.setOpaque(false);
        w.add(c);
        return w;
    }

    /** Lưới form có chiều rộng cố định (tránh JTextField giãn theo nội dung gõ vào làm dialog rộng ra). */
    static JPanel formGrid(int width) {
        JPanel p = new JPanel(new GridBagLayout()) {
            @Override public Dimension getPreferredSize() { return new Dimension(width, super.getPreferredSize().height); }
            @Override public Dimension getMinimumSize() { return new Dimension(width, super.getMinimumSize().height); }
        };
        p.setOpaque(false);
        return p;
    }

    /** Ngắt văn bản thành nhiều dòng (dấu xuống dòng) sao cho mỗi dòng không rộng quá maxPx theo FontMetrics. */
    static String softWrap(String text, FontMetrics fm, int maxPx) {
        if (text == null) return "";
        StringBuilder out = new StringBuilder();
        for (String para : text.split("\n", -1)) {
            if (out.length() > 0) out.append('\n');
            StringBuilder line = new StringBuilder();
            for (String w : para.split(" ")) {
                String trial = line.length() == 0 ? w : line + " " + w;
                if (line.length() > 0 && fm.stringWidth(trial) > maxPx) {
                    out.append(line).append('\n');
                    line = new StringBuilder(w);
                } else {
                    line = new StringBuilder(trial);
                }
            }
            out.append(line);
        }
        return out.toString();
    }

    /** Sau khi hiện lỗi cạnh trường / banner: tính lại kích thước dialog (FormDialog cố định chiều cao lúc dựng). */
    static void repack(JDialog d, int minWidth) {
        if (!d.isDisplayable()) return;
        Container cp = d.getContentPane();
        if (!(cp instanceof JComponent)) { d.pack(); return; }
        JComponent c = (JComponent) cp;
        c.setPreferredSize(null);
        Dimension p = c.getPreferredSize();
        c.setPreferredSize(new Dimension(minWidth, p.height));
        c.invalidate();   // setPreferredSize không tự invalidate: nếu thiếu, pack() dùng kích thước cũ trong cache
        d.pack();
    }

    static void repackLater(JDialog d, int minWidth) {
        SwingUtilities.invokeLater(() -> repack(d, minWidth));
    }
}
