package com.smartresident.ui.screens;

import com.smartresident.facility.model.FacilityRow;
import com.smartresident.facility.service.FacilityService;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;

import javax.swing.*;
import java.awt.*;
import java.util.List;
import java.util.UUID;

/** Combo chọn tiện ích (nạp bất đồng bộ từ {@link FacilityService#search}); mục đầu tùy chọn "Tất cả tiện ích". */
final class BookingFacilityCombo extends JComboBox<Object> {
    private final String allLabel;
    private final boolean activeOnly;
    private List<FacilityRow> rows = List.of();
    private boolean updating;

    BookingFacilityCombo(String allLabel, boolean activeOnly) {
        this.allLabel = allLabel;
        this.activeOnly = activeOnly;
        setPreferredSize(new Dimension(240, Theme.CONTROL_HEIGHT));
        setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean s, boolean f) {
                String t;
                if (v instanceof FacilityRow) {
                    FacilityRow r = (FacilityRow) v;
                    t = r.code() + " — " + r.name() + ("ACTIVE".equals(r.status()) ? "" : " (" + PaymentUi.statusText(r.status()) + ")");
                } else t = v == null ? "" : v.toString();
                return super.getListCellRendererComponent(l, t, i, s, f);
            }
        });
        if (allLabel != null) addItem(allLabel);
    }

    List<FacilityRow> rows() { return rows; }

    /** Nạp danh sách (giữ lựa chọn hiện tại nếu còn). {@code done} chạy trên EDT sau khi nạp. */
    void load(Runnable done) {
        UUID keep = selectedId();
        Async.run(() -> new FacilityService().search(null, null, activeOnly ? "ACTIVE" : null, 1, 100).items(), (List<FacilityRow> list) -> {
            rows = list;
            updating = true;
            try {
                removeAllItems();
                if (allLabel != null) addItem(allLabel);
                for (FacilityRow r : list) addItem(r);
                if (keep != null) select(keep);
                else if (allLabel == null && getItemCount() > 0) setSelectedIndex(0);
            } finally { updating = false; }
            if (done != null) done.run();
        }, err -> { if (done != null) done.run(); });
    }

    /** Có đang nạp lại danh sách (bỏ qua sự kiện chọn). */
    boolean isUpdating() { return updating; }

    FacilityRow selectedRow() { Object o = getSelectedItem(); return o instanceof FacilityRow ? (FacilityRow) o : null; }

    UUID selectedId() { FacilityRow r = selectedRow(); return r == null ? null : r.facilityId(); }

    void select(UUID id) {
        for (int i = 0; i < getItemCount(); i++) {
            Object o = getItemAt(i);
            if (o instanceof FacilityRow && ((FacilityRow) o).facilityId().equals(id)) { setSelectedIndex(i); return; }
        }
    }
}
