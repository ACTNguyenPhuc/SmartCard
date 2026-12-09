package com.smartresident.ui.components;

import com.smartresident.ui.theme.Icons;
import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Thanh tìm kiếm + bộ lọc dạng hàng ngang (nhãn nhỏ phía trên mỗi ô như Figma).
 * Ô tìm có icon kính lúp, debounce 300ms. Combo lọc: tùy chọn đầu tiên ("Tất cả") = không lọc.
 * Có thể {@link #addTrailing(JComponent)} để đặt nút (vd "+ Thêm cư dân") sát phải.
 */
public class SearchBar extends JPanel {
    private final JTextField field = new JTextField();
    private final javax.swing.Timer debounce;
    private final JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
    private final JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
    private final List<JComboBox<String>> filters = new ArrayList<>();
    private Consumer<String> onSearch = s -> {};
    private Runnable onFilter = () -> {};

    public SearchBar(String label, String placeholder) {
        super(new BorderLayout());
        setOpaque(false);
        left.setOpaque(false);
        right.setOpaque(false);
        field.putClientProperty("JTextField.placeholderText", placeholder);
        field.putClientProperty("JTextField.leadingIcon", Icons.get("magnifying-glass", 14, Theme.TEXT_DISABLED));
        field.putClientProperty("JTextField.showClearButton", true);
        field.setFont(Theme.FONT_BODY);
        field.setPreferredSize(new Dimension(260, Theme.CONTROL_HEIGHT));
        debounce = new javax.swing.Timer(300, e -> onSearch.accept(text()));
        debounce.setRepeats(false);
        field.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { debounce.restart(); }
            @Override public void removeUpdate(DocumentEvent e) { debounce.restart(); }
            @Override public void changedUpdate(DocumentEvent e) { debounce.restart(); }
        });
        field.addActionListener(e -> { debounce.stop(); onSearch.accept(text()); });
        left.add(labeled(label, field));
        add(left, BorderLayout.WEST);
        JPanel rightWrap = new JPanel(new BorderLayout());   // nút phụ căn theo đáy ô nhập
        rightWrap.setOpaque(false);
        rightWrap.add(right, BorderLayout.SOUTH);
        add(rightWrap, BorderLayout.EAST);
    }

    public SearchBar(String placeholder) { this(null, placeholder); }

    /** Gọi (đã debounce) khi nội dung ô tìm thay đổi, hoặc ngay khi nhấn Enter. */
    public SearchBar onSearch(Consumer<String> c) { this.onSearch = c == null ? s -> {} : c; return this; }

    /** Gọi khi bất kỳ combo lọc nào đổi giá trị. */
    public SearchBar onFilterChange(Runnable r) { this.onFilter = r == null ? () -> {} : r; return this; }

    public String text() { return field.getText().trim(); }
    public JTextField field() { return field; }

    /** Thêm combo lọc; options[0] nên là "Tất cả". */
    public JComboBox<String> addFilter(String label, String... options) {
        JComboBox<String> cb = new JComboBox<>(options);
        cb.setPreferredSize(new Dimension(190, Theme.CONTROL_HEIGHT));
        cb.addActionListener(e -> onFilter.run());
        filters.add(cb);
        left.add(labeled(label, cb));
        left.revalidate();
        return cb;
    }

    /** Giá trị lọc của combo thứ i; null nếu đang chọn mục đầu ("Tất cả"). */
    public String filterValue(int i) {
        JComboBox<String> cb = filters.get(i);
        return cb.getSelectedIndex() <= 0 ? null : (String) cb.getSelectedItem();
    }

    /** Đặt nút/thành phần sát phải (căn đáy với ô nhập). */
    public void addTrailing(JComponent c) { right.add(c); }

    public void reset() { field.setText(""); for (JComboBox<String> cb : filters) cb.setSelectedIndex(0); }

    private JComponent labeled(String label, JComponent c) {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 16));   // khoảng cách giữa các ô, không đệm trái
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        if (label != null) {
            JLabel l = Theme.label(label, Theme.FONT_LABEL, Theme.TEXT);
            l.setAlignmentX(Component.LEFT_ALIGNMENT);
            l.setBorder(BorderFactory.createEmptyBorder(0, 0, 6, 0));
            p.add(l);
        }
        ((JComponent) c).setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(c);
        return p;
    }
}
