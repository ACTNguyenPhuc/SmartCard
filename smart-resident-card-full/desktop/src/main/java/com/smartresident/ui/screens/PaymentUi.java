package com.smartresident.ui.screens;

import com.smartresident.ui.components.DataTable;
import com.smartresident.ui.components.StatusBadge;
import com.smartresident.ui.theme.Icons;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Html;

import javax.swing.*;
import javax.swing.table.TableCellRenderer;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.List;
import java.util.Locale;

/**
 * Tiện ích dựng giao diện dùng chung cho các màn Tiện ích / Booking / Ví (UI-07, UI-08, UI-09): định dạng ngày giờ,
 * nhãn-giá trị, badge trạng thái có tông riêng (BẢO TRÌ, REVERSED), ô nhập ngày/giờ/số tiền. Không chứa nghiệp vụ.
 */
final class PaymentUi {
    private PaymentUi() {}

    static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("dd/MM HH:mm");
    static final DateTimeFormatter DATE_TIME_FULL = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
    static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter DATE_IN = DateTimeFormatter.ofPattern("d/M/uuuu").withResolverStyle(ResolverStyle.STRICT);

    static boolean blank(String s) { return s == null || s.isBlank(); }

    static String orDash(String s) { return blank(s) ? "—" : s; }

    static String date(LocalDate d) { return d == null ? "—" : DATE.format(d); }

    static String dateTime(LocalDateTime t) { return t == null ? "—" : DATE_TIME.format(t); }

    static String dateTimeFull(LocalDateTime t) { return t == null ? "—" : DATE_TIME_FULL.format(t); }

    static String hm(LocalDateTime t) { return t == null ? "—" : HM.format(t); }

    /** "1 giờ 05 phút" / "35 phút". */
    static String duration(long minutes) {
        if (minutes < 60) return minutes + " phút";
        return (minutes / 60) + " giờ " + String.format(Locale.ROOT, "%02d", minutes % 60) + " phút";
    }

    // ------------------------------------------------------------------ nhãn / bố cục

    static JLabel fieldLabel(String text) {
        JLabel l = Theme.label(text, Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        l.setBorder(BorderFactory.createEmptyBorder(10, 0, 2, 0));
        return l;
    }

    /** Giá trị (13). wrap > 0: tự xuống dòng theo bề rộng. */
    static JLabel fieldValue(String text, int wrap) {
        JLabel l = new JLabel(wrap > 0 ? Html.wrap(orDash(text), wrap) : orDash(text));
        l.setFont(Theme.FONT_LABEL);
        l.setForeground(Theme.TEXT);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }

    static JLabel hint(String text, int wrap) {
        JLabel l = new JLabel(wrap > 0 ? Html.wrap(text, wrap) : text);
        l.setFont(Theme.FONT_SMALL);
        l.setForeground(Theme.TEXT_SECONDARY);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }

    static <T extends JComponent> T left(T c) {
        c.setAlignmentX(Component.LEFT_ALIGNMENT);
        return c;
    }

    static Component gap(int h) { return Box.createVerticalStrut(h); }

    /** Nhãn 13 phía trên + control (giống SearchBar của Figma). */
    static JComponent labeled(String label, JComponent c) {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        JLabel l = Theme.label(label, Theme.FONT_LABEL, Theme.TEXT);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        l.setBorder(BorderFactory.createEmptyBorder(0, 0, 6, 0));
        p.add(l);
        c.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(c);
        return p;
    }

    /** Hàng "nhãn ........ giá trị" cho khối xác nhận. */
    static JComponent kv(String label, String value, boolean bold) {
        JPanel p = new JPanel(new BorderLayout(12, 0));
        p.setOpaque(false);
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.setBorder(BorderFactory.createEmptyBorder(4, 0, 4, 0));
        p.add(Theme.label(label, Theme.FONT_BODY, Theme.TEXT_SECONDARY), BorderLayout.WEST);
        JLabel v = Theme.label(orDash(value), bold ? Theme.FONT_LABEL_BOLD : Theme.FONT_LABEL, Theme.TEXT);
        v.setHorizontalAlignment(SwingConstants.RIGHT);
        p.add(v, BorderLayout.CENTER);
        return p;
    }

    static JComponent iconTitle(String icon, String title, Color color) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        p.setOpaque(false);
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(new JLabel(Icons.get(icon, 16, color)));
        p.add(Theme.label(title, Theme.FONT_LABEL_BOLD, Theme.TEXT));
        return p;
    }

    /** Panel BoxLayout dọc, bám bề rộng viewport khi đặt trong JScrollPane. */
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

    static boolean copy(String text) {
        try {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
            return true;
        } catch (HeadlessException | IllegalStateException | SecurityException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ badge

    /** Nhãn hiển thị của mã trạng thái (MAINTENANCE -> "BẢO TRÌ"). */
    static String statusText(String status) {
        return "MAINTENANCE".equals(status) ? "BẢO TRÌ" : status;
    }

    /** Tông badge: như StatusBadge nhưng BẢO TRÌ / REVERSED / SUSPENDED / PENDING dùng vàng. */
    static Theme.Tone tone(String status) {
        if (status == null) return Theme.Tone.NEUTRAL;
        switch (status.toUpperCase(Locale.ROOT)) {
            case "MAINTENANCE": case "BẢO TRÌ": case "REVERSED": case "SUSPENDED": case "OVERRIDE": case "LỆCH": case "ĐANG DÙNG":
                return Theme.Tone.WARNING;
            case "NO_SHOW": case "CLOSED_WALLET":
                return Theme.Tone.NEUTRAL;
            default:
                return StatusBadge.toneOf(status);
        }
    }

    static StatusBadge badge(String status) { return new StatusBadge(statusText(status), tone(status)); }

    /** Đặt dữ liệu rồi cài renderer badge (tông riêng) cho các cột trạng thái — DataTable.setRows reset renderer nên gọi hàm này thay thế. */
    static void setRows(DataTable t, List<Object[]> rows, int... badgeCols) {
        t.setRows(rows);
        for (int c : badgeCols) t.table().getColumnModel().getColumn(c).setCellRenderer(new BadgeRenderer());
    }

    private static final class BadgeRenderer implements TableCellRenderer {
        private final JPanel panel = new JPanel(new GridBagLayout());

        @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean foc, int row, int col) {
            panel.removeAll();
            panel.setOpaque(true);
            panel.setBackground(sel ? Theme.TABLE_SELECTION : row % 2 == 1 ? Theme.TABLE_ZEBRA : Theme.SURFACE);
            panel.setBorder(BorderFactory.createEmptyBorder(0, 12, 0, 12));
            GridBagConstraints gc = new GridBagConstraints();
            gc.anchor = GridBagConstraints.WEST;
            gc.weightx = 1;
            String s = v == null ? "" : v.toString();
            if (s.isBlank() || s.equals("—")) panel.add(Theme.label("—", Theme.FONT_BODY, Theme.TEXT_SECONDARY), gc);
            else panel.add(badge(s), gc);
            return panel;
        }
    }

    // ------------------------------------------------------------------ nhập liệu

    /** Ô nhập ngày dd/MM/yyyy (trống = null). */
    static final class DateField extends JTextField {
        private Runnable onCommit = () -> {};

        DateField() {
            putClientProperty("JTextField.placeholderText", "dd/mm/yyyy");
            com.smartresident.ui.components.DatePicker.attach(this, false);   // nút lịch chọn ngày
            putClientProperty("JTextField.showClearButton", true);
            setFont(Theme.FONT_BODY);
            setPreferredSize(new Dimension(150, Theme.CONTROL_HEIGHT));
            addActionListener(e -> commit());
            addFocusListener(new java.awt.event.FocusAdapter() {
                @Override public void focusLost(java.awt.event.FocusEvent e) { commit(); }
            });
        }

        DateField onCommit(Runnable r) { this.onCommit = r == null ? () -> {} : r; return this; }

        private String last = "";

        private void commit() {
            String now = getText().trim();
            boolean valid = isValidInput();
            putClientProperty("JComponent.outline", valid ? null : "error");
            if (!now.equals(last)) { last = now; onCommit.run(); }
        }

        /** Trống hoặc đúng định dạng. */
        boolean isValidInput() {
            String s = getText().trim();
            if (s.isEmpty()) return true;
            try { LocalDate.parse(s, DATE_IN); return true; } catch (DateTimeParseException e) { return false; }
        }

        /** Ngày đã nhập (null nếu trống/không hợp lệ). */
        LocalDate value() {
            String s = getText().trim();
            if (s.isEmpty()) return null;
            try { return LocalDate.parse(s, DATE_IN); } catch (DateTimeParseException e) { return null; }
        }

        void setValue(LocalDate d) {
            setText(d == null ? "" : DATE.format(d));
            last = getText().trim();
            putClientProperty("JComponent.outline", null);
        }
    }

    /** Combo giờ HH:mm (có thể gõ). */
    static JComboBox<String> timeCombo(LocalTime first, LocalTime last, int stepMinutes) {
        JComboBox<String> cb = new JComboBox<>();
        for (LocalTime t = first; !t.isAfter(last); t = t.plusMinutes(stepMinutes)) {
            cb.addItem(HM.format(t));
            if (t.plusMinutes(stepMinutes).isBefore(t)) break;   // qua nửa đêm
        }
        if (endsAtMidnight(last)) cb.addItem("24:00");
        cb.setEditable(true);
        cb.setPreferredSize(new Dimension(110, Theme.CONTROL_HEIGHT));
        return cb;
    }

    static void refillTimeCombo(JComboBox<String> cb, LocalTime first, LocalTime last, int stepMinutes) {
        Object sel = cb.getEditor().getItem();
        cb.removeAllItems();
        for (LocalTime t = first; !t.isAfter(last); t = t.plusMinutes(stepMinutes)) {
            cb.addItem(HM.format(t));
            if (t.plusMinutes(stepMinutes).isBefore(t)) break;
        }
        if (endsAtMidnight(last)) cb.addItem("24:00");
        if (sel != null) cb.setSelectedItem(sel);
    }

    /** Giới hạn trên là cuối ngày (23:59 hoặc 24:00) -> combo có thêm mục "24:00". */
    private static boolean endsAtMidnight(LocalTime last) {
        return last != null && (com.smartresident.facility.model.DayTime.isEnd(last) || last.equals(LocalTime.of(23, 59)));
    }

    /** "6:00"/"06:00"/"24:00" -> LocalTime (24:00 = {@link com.smartresident.facility.model.DayTime#END}); null nếu sai. */
    static LocalTime parseTime(Object o) {
        return com.smartresident.facility.model.DayTime.parse(o);
    }

    /**
     * Số tiền từ chuỗi người dùng gõ ("500,000", "500.000 ₫", "1 200 000"). Chấp nhận chữ số và dấu phân cách nhóm;
     * VND không có phần lẻ. Trả null nếu không hợp lệ.
     */
    static BigDecimal parseAmount(String raw, String currency) {
        if (raw == null) return null;
        String s = raw.replace("₫", "").replace("đ", "").replace("VND", "").trim();
        if (s.isEmpty()) return null;
        for (char ch : s.toCharArray()) {
            if (!(Character.isDigit(ch) || ch == ',' || ch == '.' || ch == ' ' || ch == ' ')) return null;
        }
        boolean zero = com.smartresident.wallet.model.Money.exponent(currency) == 0;
        String digits;
        if (zero) digits = s.replaceAll("[,.  ]", "");
        else digits = s.replace(",", "").replace(" ", "").replace(" ", "");
        if (digits.isEmpty()) return null;
        try { return new BigDecimal(digits); } catch (NumberFormatException e) { return null; }
    }
}
