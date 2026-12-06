package com.smartresident.ui.screens;

import com.smartresident.db.Page;
import com.smartresident.facility.model.FacilityRow;
import com.smartresident.facility.service.FacilityService;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.DataTable;
import com.smartresident.ui.components.PaginationBar;
import com.smartresident.ui.components.SearchBar;
import com.smartresident.ui.components.StateView;
import com.smartresident.ui.components.Toaster;
import com.smartresident.ui.shell.ScreenPanel;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * UI-07 Tiện ích (FR-14). Quyền xem: FACILITY_VIEW; thêm/sửa/đổi trạng thái/khung giờ: FACILITY_MANAGE (nút ẩn nếu thiếu).
 * Danh mục + tìm kiếm/lọc loại & trạng thái + phân trang; bấm một hàng (hoặc "Xem") để mở panel chi tiết với khung giờ / công suất.
 * Không có nút xóa: tiện ích đã có lịch sử chỉ được chuyển INACTIVE.
 */
public class FacilityScreen extends ScreenPanel {
    private static final int PAGE_SIZE = 5;
    private static final String ALL = "Tất cả";

    private final FacilityService svc = new FacilityService();
    private final boolean canManage = Guard.can(Permission.FACILITY_MANAGE);

    private final SearchBar bar = new SearchBar("Tìm kiếm", "Mã, tên tiện ích…");
    private final JComboBox<String> typeFilter;
    private final JComboBox<String> statusFilter;
    private final DataTable table = new DataTable("Mã", "Tên tiện ích", "Loại", "Vị trí", "Sức chứa", "Khung giờ", "Phí", "Trạng thái", "Thao tác");
    private final PaginationBar pager = new PaginationBar().unit("tiện ích");
    private final StateView state;
    private final FacilityDetailPanel detail;
    private final Map<String, FacilityRow> byCode = new HashMap<>();
    private int seq;
    private UUID selectedId;
    private boolean autoSelect = true;

    public FacilityScreen() {
        setLayout(new BorderLayout(0, 16));
        typeFilter = bar.addFilter("Loại", ALL);
        statusFilter = bar.addFilter("Trạng thái", ALL, "ACTIVE", "MAINTENANCE", "INACTIVE");
        bar.onSearch(s -> reload(1)).onFilterChange(() -> reload(1));
        if (canManage) {
            JButton add = Buttons.primary("Thêm tiện ích", "plus");
            add.addActionListener(e -> openForm(null));
            bar.addTrailing(add);
        }
        add(bar, BorderLayout.NORTH);

        detail = new FacilityDetailPanel(svc, () -> reload(pager.page()));
        table.columnWidths(60, 140, 80, 120, 70, 90, 100, 100, 90);
        table.actionColumn(8, row -> canManage ? new String[]{"Xem", "Sửa"} : new String[]{"Xem"}, (row, label) -> {
            FacilityRow fr = (FacilityRow) row[8];
            if ("Sửa".equals(label)) { select(fr); openForm(fr); }
            else { select(fr); detail.show(fr); }
        });
        table.onSelect(row -> {
            if (row == null) return;
            FacilityRow fr = (FacilityRow) row[8];
            if (fr.facilityId().equals(selectedId) && detail.isVisible()) return;
            selectedId = fr.facilityId();
            detail.show(fr);
        });
        table.setEmptyText("Không có tiện ích");

        JPanel tablePart = new JPanel(new BorderLayout(0, 8));
        tablePart.setOpaque(false);
        tablePart.add(table, BorderLayout.CENTER);
        JPanel south = new JPanel(new BorderLayout(0, 4));
        south.setOpaque(false);
        pager.onPage(this::reload);
        south.add(pager, BorderLayout.NORTH);
        south.add(PaymentUi.hint("Tiện ích có lịch sử chỉ được chuyển INACTIVE. Sức chứa là số nguyên dương; giờ kết thúc phải lớn hơn giờ bắt đầu.", 0), BorderLayout.SOUTH);
        tablePart.add(south, BorderLayout.SOUTH);
        state = new StateView(tablePart);

        table.setPreferredSize(new Dimension(100, Theme.ROW_HEIGHT * 6 + 6));
        JPanel center = new JPanel(new BorderLayout(0, 12));
        center.setOpaque(false);
        center.add(state, BorderLayout.NORTH);
        center.add(detail, BorderLayout.CENTER);
        add(center, BorderLayout.CENTER);
    }

    @Override public String title() { return "Tiện ích"; }

    @Override public void onShow() {
        Async.run(svc::types, types -> {
            for (String t : types) {
                boolean has = false;
                for (int i = 0; i < typeFilter.getItemCount(); i++) if (t.equals(typeFilter.getItemAt(i))) has = true;
                if (!has) typeFilter.addItem(t);
            }
            detail.setKnownTypes(types);
        }, err -> { /* bộ lọc loại là phụ: lỗi nạp danh sách loại sẽ hiện ở bảng chính */ });
        reload(pager.page());
    }

    private void select(FacilityRow fr) {
        for (int i = 0; i < table.rowCount(); i++) {
            Object[] r = table.rowAt(i);
            if (((FacilityRow) r[8]).facilityId().equals(fr.facilityId())) {
                int v = table.table().convertRowIndexToView(i);
                table.table().setRowSelectionInterval(v, v);
                return;
            }
        }
    }

    private void reload(int page) {
        final int my = ++seq;
        state.showLoading("Đang tải danh mục tiện ích…");
        final String kw = bar.text();
        final String type = bar.filterValue(0);
        final String status = bar.filterValue(1);
        Async.run(() -> svc.search(kw, type, status, page, PAGE_SIZE), (Page<FacilityRow> p) -> {
            if (my != seq) return;
            byCode.clear();
            List<Object[]> rows = new ArrayList<>();
            for (FacilityRow r : p.items()) {
                byCode.put(r.code(), r);
                rows.add(new Object[]{r.code(), r.name(), r.type(), r.location(), String.valueOf(r.capacity()), r.hours(), r.feeText(),
                        r.status(), r});
            }
            pager.update(p.page(), p.pageSize(), p.total());
            if (p.total() == 0) {
                detail.clear();
                selectedId = null;
                boolean filtered = !kw.isEmpty() || type != null || status != null;
                if (filtered) state.showEmpty("magnifying-glass", "Không tìm thấy tiện ích phù hợp với bộ lọc.", null, null);
                else state.showEmpty("spa", "Chưa có tiện ích nào.", canManage ? "Thêm tiện ích" : null, canManage ? () -> openForm(null) : null);
                return;
            }
            PaymentUi.setRows(table, rows, 7);
            state.showContent();
            restoreSelection(p.items());
        }, err -> {
            if (my != seq) return;
            state.showError(err, () -> reload(page));
        });
    }

    private void restoreSelection(List<FacilityRow> items) {
        FacilityRow target = null;
        for (FacilityRow r : items) if (r.facilityId().equals(selectedId)) target = r;
        if (target == null && autoSelect && !items.isEmpty()) target = items.get(0);
        if (target == null) { detail.clear(); selectedId = null; return; }
        autoSelect = false;
        FacilityRow t = target;
        selectedId = null;   // buộc onSelect nạp lại chi tiết
        select(t);
    }

    private void openForm(FacilityRow row) {
        if (!canManage) return;
        if (row == null) {
            FacilityFormDialog d = new FacilityFormDialog(this, svc, null, typesOf());
            if (d.showDialog()) {
                Toaster.success(this, "Đã thêm tiện ích " + (d.result() == null ? "" : d.result().code()));
                if (d.result() != null) selectedId = d.result().facilityId();
                onShow();
            }
            return;
        }
        Async.run(this, () -> svc.get(row.facilityId()), f -> {
            FacilityFormDialog d = new FacilityFormDialog(this, svc, f, typesOf());
            if (d.showDialog()) {
                Toaster.success(this, "Đã cập nhật tiện ích " + f.code());
                selectedId = null;
                reload(pager.page());
            }
        });
    }

    private List<String> typesOf() {
        List<String> t = new ArrayList<>();
        for (int i = 1; i < typeFilter.getItemCount(); i++) t.add(typeFilter.getItemAt(i));
        return t;
    }

    // ------------------------------------------------------------------ hỗ trợ chụp ảnh / kiểm thử

    /** Biến thể chụp ảnh: "add-dialog", "add-dialog-errors", "edit-dialog", "slot-dialog". Trả cửa sổ đã dựng hoặc null. */
    public Object shotVariant(String variant) {
        switch (variant) {
            case "add-dialog": return new FacilityFormDialog(this, svc, null, typesOf()).prepare();
            case "add-dialog-errors": {
                FacilityFormDialog d = new FacilityFormDialog(this, svc, null, typesOf());
                d.prepare();
                d.previewErrors();
                d.showError("Vui lòng kiểm tra lại các trường được đánh dấu.");
                return d;
            }
            case "edit-dialog": {
                FacilityRow r = byCode.get("TI-03");
                if (r == null) return null;
                com.smartresident.facility.model.Facility f = svc.get(r.facilityId());
                return new FacilityFormDialog(this, svc, f, typesOf()).prepare();
            }
            case "slot-dialog": {
                FacilityRow r = byCode.get("TI-03");
                if (r == null) return null;
                return new FacilitySlotDialog(this, svc, svc.get(r.facilityId()), null).prepare();
            }
            case "maintenance": {
                FacilityRow r = byCode.get("TI-04");
                if (r != null) { selectedId = null; select(r); }
                return null;
            }
            default: return null;
        }
    }
}
