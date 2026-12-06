package com.smartresident.ui.components;

import com.smartresident.ui.theme.Icons;
import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

/**
 * Chọn ngày bằng lịch cho một {@link JTextField} có sẵn: thêm nút lịch ở cuối ô, bấm vào mở lịch tháng
 * (tuần bắt đầu thứ Hai). Vẫn gõ tay được. Chọn ngày xong ô được ghi lại theo định dạng dd/MM/yyyy
 * (hoặc dd/MM/yyyy HH:mm khi {@code withTime}: giữ nguyên phần giờ đang có) và bắn ActionEvent của ô
 * để màn hình nạp lại dữ liệu như khi nhấn Enter.
 * <pre>DatePicker.attach(textField, false);</pre>
 */
public final class DatePicker {
    private DatePicker() {}

    private static final DateTimeFormatter OUT = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter IN = DateTimeFormatter.ofPattern("d/M/yyyy");
    private static final String[] MONTHS = {"", "Tháng 1", "Tháng 2", "Tháng 3", "Tháng 4", "Tháng 5", "Tháng 6", "Tháng 7",
            "Tháng 8", "Tháng 9", "Tháng 10", "Tháng 11", "Tháng 12"};
    private static final String[] DOW = {"T2", "T3", "T4", "T5", "T6", "T7", "CN"};

    /** Gắn nút lịch vào ô. {@code withTime}: ô là "dd/MM/yyyy HH:mm" (chỉ đổi phần ngày). */
    public static void attach(JTextField field, boolean withTime) {
        JButton btn = new JButton(Icons.get("regular-calendar", 14, Theme.TEXT_SECONDARY));
        btn.setToolTipText("Chọn ngày từ lịch");
        btn.setFocusable(false);
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        btn.putClientProperty("JButton.buttonType", "toolBarButton");
        btn.addActionListener(e -> open(field, btn, withTime));
        field.putClientProperty("JTextField.trailingComponent", btn);
        field.putClientProperty("JTextField.trailingIcon", null);
    }

    /** Ngày đang gõ trong ô (đọc phần ngày đầu tiên); null nếu trống/sai. */
    static LocalDate readDate(String text) {
        if (text == null) return null;
        String t = text.trim();
        if (t.isEmpty()) return null;
        int sp = t.indexOf(' ');
        if (sp > 0) t = t.substring(0, sp);
        try { return LocalDate.parse(t, IN); } catch (DateTimeParseException e) { return null; }
    }

    private static LocalTime readTime(String text) {
        if (text == null) return null;
        String t = text.trim();
        int sp = t.indexOf(' ');
        if (sp < 0) return null;
        try { return LocalTime.parse(t.substring(sp + 1).trim(), DateTimeFormatter.ofPattern("H:mm")); } catch (DateTimeParseException e) { return null; }
    }

    private static void open(JTextField field, JComponent anchor, boolean withTime) {
        LocalDate current = readDate(field.getText());
        JPopupMenu pop = new JPopupMenu();
        pop.setBorder(BorderFactory.createLineBorder(Theme.BORDER));
        CalendarPanel cal = new CalendarPanel(current, d -> {
            pop.setVisible(false);
            if (d == null) {
                field.setText("");
            } else if (withTime) {
                LocalTime t = readTime(field.getText());
                if (t == null) t = LocalTime.now().withSecond(0).withNano(0);
                field.setText(OUT.format(d) + " " + String.format("%02d:%02d", t.getHour(), t.getMinute()));
            } else {
                field.setText(OUT.format(d));
            }
            field.putClientProperty("JComponent.outline", null);
            field.requestFocusInWindow();
            field.postActionEvent();
        });
        pop.add(cal);
        pop.show(field, 0, field.getHeight() + 2);
    }

    // ------------------------------------------------------------------ lịch tháng

    static final class CalendarPanel extends JPanel {
        private YearMonth shown;
        private final LocalDate selected;
        private final java.util.function.Consumer<LocalDate> onPick;
        private final JLabel title = Theme.label("", Theme.font(13, Font.BOLD), Theme.TEXT);
        private final JPanel grid = new JPanel(new GridLayout(7, 7, 2, 2));

        CalendarPanel(LocalDate selected, java.util.function.Consumer<LocalDate> onPick) {
            super(new BorderLayout(0, 8));
            this.selected = selected;
            this.onPick = onPick;
            this.shown = YearMonth.from(selected != null ? selected : LocalDate.now());
            setBackground(Theme.SURFACE);
            setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

            JPanel head = new JPanel(new BorderLayout());
            head.setOpaque(false);
            JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 0));
            left.setOpaque(false);
            left.add(nav("angles-left", "Năm trước", -12));
            left.add(nav("angle-left", "Tháng trước", -1));
            JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 0));
            right.setOpaque(false);
            right.add(nav("angle-right", "Tháng sau", 1));
            right.add(nav("angles-right", "Năm sau", 12));
            title.setHorizontalAlignment(SwingConstants.CENTER);
            head.add(left, BorderLayout.WEST);
            head.add(title, BorderLayout.CENTER);
            head.add(right, BorderLayout.EAST);
            add(head, BorderLayout.NORTH);

            grid.setOpaque(false);
            add(grid, BorderLayout.CENTER);

            JPanel foot = new JPanel(new FlowLayout(FlowLayout.CENTER, 8, 0));
            foot.setOpaque(false);
            JButton today = Buttons.text("Hôm nay");
            today.addActionListener(e -> onPick.accept(LocalDate.now()));
            JButton clear = Buttons.text("Xóa");
            clear.addActionListener(e -> onPick.accept(null));
            foot.add(today);
            foot.add(clear);
            add(foot, BorderLayout.SOUTH);
            rebuild();
        }

        private JButton nav(String icon, String tip, int months) {
            JButton b = Buttons.icon(icon, tip);
            b.setIcon(Icons.get(icon, 12, Theme.TEXT_SECONDARY));
            b.setFocusable(false);
            b.addActionListener(e -> { shown = shown.plusMonths(months); rebuild(); });
            return b;
        }

        private void rebuild() {
            title.setText(MONTHS[shown.getMonthValue()] + ", " + shown.getYear());
            grid.removeAll();
            for (String d : DOW) {
                JLabel l = Theme.label(d, Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
                l.setHorizontalAlignment(SwingConstants.CENTER);
                grid.add(l);
            }
            LocalDate first = shown.atDay(1);
            LocalDate start = first.minusDays(first.getDayOfWeek().getValue() - DayOfWeek.MONDAY.getValue());
            LocalDate today = LocalDate.now();
            for (int i = 0; i < 42; i++) {
                LocalDate d = start.plusDays(i);
                grid.add(new DayCell(d, YearMonth.from(d).equals(shown), d.equals(today), d.equals(selected)));
            }
            grid.revalidate();
            grid.repaint();
        }

        private final class DayCell extends JComponent {
            private final LocalDate date;
            private final boolean inMonth, isToday, isSelected;
            private boolean hover;

            DayCell(LocalDate date, boolean inMonth, boolean isToday, boolean isSelected) {
                this.date = date;
                this.inMonth = inMonth;
                this.isToday = isToday;
                this.isSelected = isSelected;
                setPreferredSize(new Dimension(34, 30));
                setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                addMouseListener(new MouseAdapter() {
                    @Override public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                    @Override public void mouseExited(MouseEvent e) { hover = false; repaint(); }
                    @Override public void mouseClicked(MouseEvent e) { onPick.accept(DayCell.this.date); }
                });
            }

            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                RoundRectangle2D box = new RoundRectangle2D.Float(1, 1, getWidth() - 2, getHeight() - 2, 8, 8);
                Color fg = inMonth ? Theme.TEXT : Theme.TEXT_DISABLED;
                if (isSelected) {
                    g2.setColor(Theme.PRIMARY);
                    g2.fill(box);
                    fg = Color.WHITE;
                } else if (hover) {
                    g2.setColor(Theme.HOVER_BG);
                    g2.fill(box);
                }
                if (isToday && !isSelected) {
                    g2.setColor(Theme.PRIMARY);
                    g2.setStroke(new BasicStroke(1.4f));
                    g2.draw(box);
                    fg = Theme.PRIMARY;
                }
                g2.setColor(fg);
                g2.setFont(isToday || isSelected ? Theme.font(12, Font.BOLD) : Theme.FONT_BODY);
                String s = String.valueOf(date.getDayOfMonth());
                FontMetrics fm = g2.getFontMetrics();
                g2.drawString(s, (getWidth() - fm.stringWidth(s)) / 2, (getHeight() + fm.getAscent() - fm.getDescent()) / 2);
                g2.dispose();
            }
        }
    }
}
