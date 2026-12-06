package com.smartresident.ui.components;

import com.smartresident.ui.theme.Icons;
import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;
import java.util.Locale;
import java.util.function.IntConsumer;

/**
 * Thanh phân trang: "Hiển thị 1–5 / 1,208 cư dân" bên trái, [‹ 1 2 3 ›] bên phải.
 * Trang đánh số từ 1. {@code update(page, pageSize, total)} vẽ lại; bấm số trang gọi {@code onPage(page)}.
 */
public class PaginationBar extends JPanel {
    private final JLabel info = Theme.label("", Theme.FONT_BODY, Theme.TEXT_SECONDARY);
    private final JPanel pages = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
    private IntConsumer onPage = p -> {};
    private String unit = "";
    private int page = 1, pageSize = 20, total = 0;

    public PaginationBar() {
        super(new BorderLayout());
        setOpaque(false);
        pages.setOpaque(false);
        add(info, BorderLayout.WEST);
        add(pages, BorderLayout.EAST);
        setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 0));
        update(1, pageSize, 0);
    }

    public PaginationBar(IntConsumer onPage) { this(); onPage(onPage); }

    public PaginationBar onPage(IntConsumer c) { this.onPage = c == null ? p -> {} : c; return this; }

    /** Đơn vị hiển thị sau tổng số, ví dụ "cư dân", "thẻ", "tài khoản". */
    public PaginationBar unit(String unit) { this.unit = unit == null ? "" : unit; update(page, pageSize, total); return this; }

    public int page() { return page; }
    public int pageSize() { return pageSize; }

    public void update(int page, int pageSize, int total) {
        this.pageSize = Math.max(1, pageSize);
        this.total = Math.max(0, total);
        int pageCount = pageCount();
        this.page = Math.max(1, Math.min(page, Math.max(1, pageCount)));
        int from = total == 0 ? 0 : (this.page - 1) * this.pageSize + 1;
        int to = Math.min(total, this.page * this.pageSize);
        info.setText(total == 0 ? "Không có dữ liệu" : String.format(Locale.US, "Hiển thị %d–%d / %,d%s", from, to, total, unit.isEmpty() ? "" : " " + unit));
        rebuild(pageCount);
    }

    private int pageCount() { return (total + pageSize - 1) / pageSize; }

    private void rebuild(int pageCount) {
        pages.removeAll();
        if (pageCount > 1) {
            pages.add(nav("angle-left", page - 1, page > 1, "Trang trước"));
            int start = Math.max(1, Math.min(page - 2, pageCount - 4));
            int end = Math.min(pageCount, start + 4);
            if (start > 1) { pages.add(num(1)); if (start > 2) pages.add(dots()); }
            for (int p = start; p <= end; p++) pages.add(num(p));
            if (end < pageCount) { if (end < pageCount - 1) pages.add(dots()); pages.add(num(pageCount)); }
            pages.add(nav("angle-right", page + 1, page < pageCount, "Trang sau"));
        }
        pages.revalidate();
        pages.repaint();
    }

    private JComponent dots() {
        JLabel l = Theme.label("…", Theme.FONT_BODY, Theme.TEXT_SECONDARY);
        l.setBorder(BorderFactory.createEmptyBorder(0, 2, 0, 2));
        return l;
    }

    private JButton num(int p) {
        boolean cur = p == page;
        JButton b = box(String.valueOf(p), cur);
        b.addActionListener(e -> { if (!cur) go(p); });
        return b;
    }

    private JButton nav(String icon, int target, boolean enabled, String tip) {
        JButton b = box(null, false);
        b.setIcon(Icons.get(icon, 12, enabled ? Theme.TEXT : Theme.TEXT_DISABLED));
        b.setToolTipText(tip);
        b.setEnabled(enabled);
        b.addActionListener(e -> go(target));
        return b;
    }

    private void go(int p) {
        update(p, pageSize, total);
        onPage.accept(this.page);
    }

    private JButton box(String text, boolean active) {
        JButton b = new JButton(text);
        b.setFont(Theme.FONT_BODY.deriveFont(Font.PLAIN, 13f));
        b.setPreferredSize(new Dimension(text != null && text.length() > 2 ? 48 : 40, 36));
        b.setFocusable(false);
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        String fg = Theme.hex(active ? Color.WHITE : Theme.TEXT);
        b.putClientProperty("FlatLaf.style", "background:" + Theme.hex(active ? Theme.PRIMARY : Theme.SURFACE)
                + ";foreground:" + fg + ";borderColor:" + Theme.hex(active ? Theme.PRIMARY : Theme.BORDER)
                + ";hoverBackground:" + Theme.hex(active ? Theme.PRIMARY_HOVER : Theme.HOVER_BG)
                + ";pressedBackground:" + Theme.hex(active ? Theme.PRIMARY_PRESSED : Theme.BORDER)
                + ";hoverBorderColor:" + Theme.hex(active ? Theme.PRIMARY_HOVER : Theme.hex("#CBD5E1"))
                + ";disabledBackground:" + Theme.hex(Theme.SURFACE) + ";disabledText:" + Theme.hex(Theme.TEXT_DISABLED)
                + ";arc:" + Theme.ARC + ";margin:0,0,0,0;focusWidth:0");
        return b;
    }
}
