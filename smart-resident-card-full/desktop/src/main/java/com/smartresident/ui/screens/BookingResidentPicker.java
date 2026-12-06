package com.smartresident.ui.screens;

import com.smartresident.resident.model.ResidentLookup;
import com.smartresident.resident.service.ResidentService;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.ui.theme.Icons;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Chọn cư dân: ô tìm (mã / tên / căn hộ, debounce) + combo kết quả, nạp qua {@link ResidentService#lookup} (cần RESIDENT_LOOKUP).
 * Dùng ở dialog tạo booking và tạo ví.
 */
final class BookingResidentPicker extends JPanel {
    private final ResidentService svc = new ResidentService();
    private final JTextField search = new JTextField();
    private final JComboBox<ResidentLookup> combo = new JComboBox<>();
    private final JLabel status = Theme.label(" ", Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
    private final javax.swing.Timer debounce;
    private int seq;
    private Consumer<ResidentLookup> onChange = r -> {};
    private boolean updating;

    BookingResidentPicker() {
        super();
        setOpaque(false);
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        search.putClientProperty("JTextField.placeholderText", "Tìm cư dân: mã, tên, căn hộ…");
        search.putClientProperty("JTextField.leadingIcon", Icons.get("magnifying-glass", 14, Theme.TEXT_DISABLED));
        search.putClientProperty("JTextField.showClearButton", true);
        search.setFont(Theme.FONT_BODY);
        search.setAlignmentX(LEFT_ALIGNMENT);
        search.setMaximumSize(new Dimension(Integer.MAX_VALUE, Theme.CONTROL_HEIGHT));
        search.setPreferredSize(new Dimension(260, Theme.CONTROL_HEIGHT));
        combo.setAlignmentX(LEFT_ALIGNMENT);
        combo.setMaximumSize(new Dimension(Integer.MAX_VALUE, Theme.CONTROL_HEIGHT));
        combo.setPreferredSize(new Dimension(260, Theme.CONTROL_HEIGHT));
        combo.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean s, boolean f) {
                return super.getListCellRendererComponent(l, v instanceof ResidentLookup ? ((ResidentLookup) v).label() : "— Chưa có kết quả —", i, s, f);
            }
        });
        combo.addActionListener(e -> { if (!updating) onChange.accept(selected()); });
        status.setAlignmentX(LEFT_ALIGNMENT);
        status.setBorder(BorderFactory.createEmptyBorder(4, 0, 0, 0));
        add(search);
        add(Box.createVerticalStrut(6));
        add(combo);
        add(status);
        debounce = new javax.swing.Timer(300, e -> load());
        debounce.setRepeats(false);
        search.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { debounce.restart(); }
            @Override public void removeUpdate(DocumentEvent e) { debounce.restart(); }
            @Override public void changedUpdate(DocumentEvent e) { debounce.restart(); }
        });
        if (!Guard.can(Permission.RESIDENT_LOOKUP)) {
            search.setEnabled(false);
            combo.setEnabled(false);
            status.setText("Bạn không có quyền tra cứu cư dân (RESIDENT_LOOKUP).");
        } else {
            load();
        }
    }

    void onChange(Consumer<ResidentLookup> c) { this.onChange = c == null ? r -> {} : c; }

    ResidentLookup selected() {
        Object o = combo.getSelectedItem();
        return o instanceof ResidentLookup ? (ResidentLookup) o : null;
    }

    UUID selectedId() { ResidentLookup r = selected(); return r == null ? null : r.id(); }

    /** Đặt từ khóa tìm (vd mã cư dân) và nạp lại ngay. */
    void searchFor(String q) { search.setText(q == null ? "" : q); debounce.stop(); load(); }

    JComboBox<ResidentLookup> combo() { return combo; }

    private void load() {
        final int my = ++seq;
        final String q = search.getText().trim();
        status.setText("Đang tìm…");
        Async.run(() -> svc.lookup(q, 30), (List<ResidentLookup> list) -> {
            if (my != seq) return;
            ResidentLookup keep = selected();
            updating = true;
            try {
                combo.removeAllItems();
                for (ResidentLookup r : list) combo.addItem(r);
                if (keep != null) for (ResidentLookup r : list) if (r.id().equals(keep.id())) combo.setSelectedItem(r);
            } finally { updating = false; }
            status.setText(list.isEmpty() ? "Không tìm thấy cư dân phù hợp." : list.size() + " cư dân");
            onChange.accept(selected());
        }, err -> { if (my == seq) status.setText(err.getMessage()); });
    }
}
