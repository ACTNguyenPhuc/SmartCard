package com.smartresident.ui.screens;

import com.smartresident.facility.model.Facility;
import com.smartresident.facility.model.FacilityRow;
import com.smartresident.facility.model.FacilitySlot;
import com.smartresident.facility.service.FacilityService;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.DataTable;
import com.smartresident.ui.components.Dialogs;
import com.smartresident.ui.components.Panels;
import com.smartresident.ui.components.StateView;
import com.smartresident.ui.components.Toaster;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Panel chi tiết tiện ích (UI-07): thông tin + đổi trạng thái (có xác nhận) + bảng khung giờ / công suất (thêm / sửa / khóa).
 * Không có thao tác xóa (FR-14): chỉ chuyển ACTIVE / INACTIVE / MAINTENANCE.
 */
final class FacilityDetailPanel extends JPanel {
    private final FacilityService svc;
    private final Runnable onChanged;
    private final boolean canManage = Guard.can(Permission.FACILITY_MANAGE);

    private final JPanel info = new PaymentUi.VPanel();
    private final DataTable slotTable = new DataTable("Áp dụng", "Khung giờ", "Công suất", "Trạng thái", "Thao tác");
    private final StateView slotState;
    private final JButton addSlot = Buttons.secondary("Thêm khung giờ", "plus");
    private final JLabel slotTitle = Panels.section("Khung giờ & công suất");
    private Facility current;
    private List<String> knownTypes = List.of();
    private int seq;

    FacilityDetailPanel(FacilityService svc, Runnable onChanged) {
        super(new BorderLayout(16, 0));
        this.svc = svc;
        this.onChanged = onChanged == null ? () -> {} : onChanged;
        setOpaque(false);
        JPanel card = Panels.card(new BorderLayout(20, 0));
        card.setPreferredSize(new Dimension(100, 232));

        JScrollPane infoScroll = PaymentUi.scroll(info);
        infoScroll.setPreferredSize(new Dimension(380, 100));
        card.add(infoScroll, BorderLayout.WEST);

        JPanel right = new JPanel(new BorderLayout(0, 8));
        right.setOpaque(false);
        JPanel head = new JPanel(new BorderLayout());
        head.setOpaque(false);
        head.add(slotTitle, BorderLayout.WEST);
        addSlot.setVisible(canManage);
        addSlot.addActionListener(e -> editSlot(null));
        JPanel hr = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        hr.setOpaque(false);
        hr.add(addSlot);
        head.add(hr, BorderLayout.EAST);
        right.add(head, BorderLayout.NORTH);
        slotTable.columnWidths(90, 110, 130, 90, 120);
        slotTable.actionColumn(4, row -> slotLabels(row), (row, label) -> onSlotAction((FacilitySlot) row[4], label));
        slotTable.setEmptyText("Chưa có khung giờ — hệ thống sinh khung 1 giờ theo giờ mở cửa");
        slotState = new StateView(slotTable);
        right.add(slotState, BorderLayout.CENTER);
        card.add(right, BorderLayout.CENTER);
        add(card, BorderLayout.CENTER);
        setVisible(false);
    }

    void setKnownTypes(List<String> types) { this.knownTypes = types == null ? List.of() : types; }

    Facility current() { return current; }

    void clear() {
        seq++;
        current = null;
        setVisible(false);
    }

    /** Nạp chi tiết + khung giờ của tiện ích (bất đồng bộ). */
    void show(FacilityRow row) {
        if (row == null) { clear(); return; }
        load(row.facilityId());
    }

    void load(UUID facilityId) {
        final int my = ++seq;
        setVisible(true);
        slotState.showLoading("Đang tải khung giờ…");
        record Data(Facility f, List<FacilitySlot> slots) {}
        Async.run(() -> new Data(svc.get(facilityId), svc.slots(facilityId)), (Data d) -> {
            if (my != seq) return;
            current = d.f();
            renderInfo(d.f());
            renderSlots(d.slots());
        }, err -> {
            if (my != seq) return;
            slotState.showError(err, () -> load(facilityId));
        });
    }

    // ------------------------------------------------------------------ thông tin

    private void renderInfo(Facility f) {
        info.removeAll();
        JPanel title = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        title.setOpaque(false);
        title.setAlignmentX(LEFT_ALIGNMENT);
        title.add(Theme.label(f.name(), Theme.font(16, Font.BOLD), Theme.TEXT));
        title.add(Theme.label(f.code(), Theme.FONT_LABEL, Theme.TEXT_SECONDARY));
        title.add(PaymentUi.badge(f.status()));
        if (!PaymentUi.blank(f.description())) title.setToolTipText(f.description());
        info.add(title);
        JPanel grid = new JPanel(new GridLayout(0, 2, 16, 0));
        grid.setOpaque(false);
        grid.setAlignmentX(LEFT_ALIGNMENT);
        grid.add(cell("Loại", f.type()));
        grid.add(cell("Vị trí", f.location()));
        grid.add(cell("Sức chứa", f.capacity() + " người"));
        grid.add(cell("Khung giờ", f.hours()));
        grid.add(cell("Phí", f.feeText()));
        grid.add(cell("Khách vãng lai", f.allowWalkIn() ? "Cho phép (walk-in)" : "Không (cần booking)"));
        info.add(grid);
        if (canManage) {
            info.add(PaymentUi.gap(10));
            JPanel btns = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
            btns.setOpaque(false);
            btns.setAlignmentX(LEFT_ALIGNMENT);
            JButton edit = Buttons.secondary("Sửa", "pen");
            edit.addActionListener(e -> edit());
            btns.add(edit);
            if (!"ACTIVE".equals(f.status())) btns.add(statusButton("ACTIVE", "Kích hoạt", "circle-check", false));
            if (!"MAINTENANCE".equals(f.status())) btns.add(statusButton("MAINTENANCE", "Bảo trì", "wrench", false));
            if (!"INACTIVE".equals(f.status())) btns.add(statusButton("INACTIVE", "Ngưng hoạt động", "ban", true));
            info.add(btns);
        }
        info.revalidate();
        info.repaint();
    }

    private JComponent cell(String label, String value) {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.add(PaymentUi.fieldLabel(label));
        p.add(PaymentUi.fieldValue(value, 0));
        return p;
    }

    private JButton statusButton(String to, String text, String icon, boolean danger) {
        JButton b = danger ? Buttons.danger(text, icon) : Buttons.secondary(text, icon);
        b.addActionListener(e -> changeStatus(to, text));
        return b;
    }

    private void edit() {
        if (current == null) return;
        FacilityFormDialog d = new FacilityFormDialog(this, svc, current, knownTypes);
        if (d.showDialog()) {
            Toaster.success(this, "Đã cập nhật tiện ích " + current.code());
            onChanged.run();
            load(current.facilityId());
        }
    }

    private void changeStatus(String to, String label) {
        if (current == null) return;
        Facility f = current;
        String msg;
        switch (to) {
            case "MAINTENANCE" -> msg = "Chuyển " + f.name() + " (" + f.code() + ") sang BẢO TRÌ? Tiện ích sẽ không nhận booking/check-in mới; "
                    + "các booking tương lai đang có được giữ nguyên để xử lý thủ công.";
            case "INACTIVE" -> msg = "Ngưng hoạt động " + f.name() + " (" + f.code() + ")? Tiện ích không bị xóa (có lịch sử) nhưng không nhận booking/check-in mới.";
            default -> msg = "Kích hoạt lại " + f.name() + " (" + f.code() + ")?";
        }
        if (!Dialogs.confirm(this, "Chuyển trạng thái: " + label, msg, "INACTIVE".equals(to), "Xác nhận", "Hủy")) return;
        Async.run(this, () -> svc.setStatus(f.facilityId(), to), nf -> {
            Toaster.success(this, "Đã chuyển " + f.code() + " sang " + PaymentUi.statusText(nf.status()));
            onChanged.run();
            load(f.facilityId());
        });
    }

    // ------------------------------------------------------------------ khung giờ

    private String[] slotLabels(Object[] row) {
        if (!canManage || !(row[4] instanceof FacilitySlot)) return new String[0];
        FacilitySlot s = (FacilitySlot) row[4];
        return new String[]{"Sửa", "ACTIVE".equals(s.status()) ? "Khóa" : "Mở"};
    }

    private void renderSlots(List<FacilitySlot> slots) {
        List<Object[]> rows = new ArrayList<>();
        for (FacilitySlot s : slots) {
            rows.add(new Object[]{s.dayLabel(), s.label(), s.capacity() == null ? "Theo sức chứa (" + (current == null ? "" : current.capacity()) + ")"
                    : s.capacity() + " người", s.status(), s});
        }
        PaymentUi.setRows(slotTable, rows, 3);
        slotTitle.setText("Khung giờ & công suất (" + slots.size() + ")");
        slotState.showContent();
    }

    private void onSlotAction(FacilitySlot s, String label) {
        if (current == null) return;
        if ("Sửa".equals(label)) { editSlot(s); return; }
        boolean lock = "Khóa".equals(label);
        if (lock && !Dialogs.confirm(this, "Khóa khung giờ", "Khóa khung giờ " + s.dayLabel() + " " + s.label()
                + "? Khung bị khóa không nhận booking mới.", true, "Khóa", "Hủy")) return;
        Async.run(this, () -> svc.setSlotStatus(s.slotId(), lock ? "INACTIVE" : "ACTIVE"), r -> {
            Toaster.success(this, (lock ? "Đã khóa" : "Đã mở lại") + " khung giờ " + s.label());
            load(current.facilityId());
        });
    }

    private void editSlot(FacilitySlot s) {
        if (current == null) return;
        FacilitySlotDialog d = new FacilitySlotDialog(this, svc, current, s);
        if (d.showDialog()) {
            Toaster.success(this, s == null ? "Đã thêm khung giờ" : "Đã cập nhật khung giờ");
            load(current.facilityId());
        }
    }

    /** Dùng cho kiểm tra tự động. */
    void forEachSlotRow(Consumer<Object[]> c) {
        for (int i = 0; i < slotTable.rowCount(); i++) c.accept(slotTable.rowAt(i));
    }
}
