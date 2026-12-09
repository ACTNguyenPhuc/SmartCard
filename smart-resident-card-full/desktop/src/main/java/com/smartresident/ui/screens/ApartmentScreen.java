package com.smartresident.ui.screens;

import com.smartresident.db.Page;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.resident.model.ApartmentFilter;
import com.smartresident.resident.model.ApartmentRow;
import com.smartresident.resident.model.Building;
import com.smartresident.resident.service.ApartmentService;
import com.smartresident.resident.service.BuildingService;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.DataTable;
import com.smartresident.ui.components.KpiCard;
import com.smartresident.ui.components.Dialogs;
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
import java.util.List;
import java.util.TreeSet;
import java.util.UUID;

/**
 * UI-04 Căn hộ (FR-04): lọc theo tòa / tầng / trạng thái / mã căn, bảng phân trang, panel chi tiết kèm cư dân liên kết,
 * thêm / sửa căn hộ, chuyển ACTIVE ↔ INACTIVE (có xác nhận). KHÔNG có thao tác xóa.
 */
public class ApartmentScreen extends ScreenPanel {
    private static final int PAGE_SIZE = 10;

    private final ApartmentService apartments = new ApartmentService();
    private final BuildingService buildingService = new BuildingService();
    private final boolean canManage = Guard.can(Permission.APARTMENT_MANAGE);

    private final SearchBar search = new SearchBar("Tìm kiếm", "Mã căn…");
    private final JComboBox<String> buildingCombo, floorCombo, statusCombo;
    private final DataTable table;
    private final PaginationBar pager = new PaginationBar().unit("căn hộ");
    private final StateView state;
    private final ApartmentDetailPanel detail;
    private final JPanel detailHolder = new JPanel(new BorderLayout());

    private List<Building> buildings = List.of();
    private List<ApartmentRow> rows = List.of();
    private int page = 1, total = 0, seq = 0;
    private boolean muteFilter, suppressSelect;
    private UUID selectedId;

    private final KpiCard kpiTotal = new KpiCard("Tổng căn hộ", "—", "building", Theme.PRIMARY);
    private final KpiCard kpiActive = new KpiCard("Đang hoạt động", "—", "circle-check", Theme.SUCCESS);
    private final KpiCard kpiOccupied = new KpiCard("Có cư dân", "—", "users", Theme.hex("#7C3AED"));
    private final KpiCard kpiVacant = new KpiCard("Căn trống", "—", "door-open", Theme.WARNING);

    /** Giá trị số hiển thị dạng chữ nhưng sắp xếp theo số (tầng, diện tích). */
    private record Num(double value, String text) implements Comparable<Num> {
        @Override public int compareTo(Num o) { return Double.compare(value, o.value); }
        @Override public String toString() { return text; }
    }

    public ApartmentScreen() {
        setLayout(new BorderLayout(0, Theme.SP_L));

        buildingCombo = search.addFilter("Tòa", "Tất cả");
        floorCombo = search.addFilter("Tầng", "Tất cả");
        statusCombo = search.addFilter("Trạng thái", "Tất cả", "ACTIVE", "INACTIVE");
        for (JComboBox<String> cb : java.util.List.of(buildingCombo, floorCombo, statusCombo)) cb.setPreferredSize(new Dimension(150, cb.getPreferredSize().height));
        search.onSearch(s -> load(1));
        search.onFilterChange(() -> { if (!muteFilter) load(1); });
        if (canManage) {
            JButton addBuilding = Buttons.secondary("Thêm tòa nhà", "building");
            addBuilding.addActionListener(e -> openAddBuilding());
            search.addTrailing(addBuilding);
            JButton add = Buttons.primary("Thêm căn hộ", "plus");
            add.addActionListener(e -> openAdd());
            search.addTrailing(add);
        }
        JPanel kpis = new JPanel(new GridLayout(1, 4, Theme.SP_L, 0));
        kpis.setOpaque(false);
        kpis.add(kpiTotal);
        kpis.add(kpiActive);
        kpis.add(kpiOccupied);
        kpis.add(kpiVacant);
        JPanel north = new JPanel(new BorderLayout(0, Theme.SP_L));
        north.setOpaque(false);
        north.add(kpis, BorderLayout.NORTH);
        north.add(ResidentUiKit.flushLeft(search, 16), BorderLayout.CENTER);
        add(north, BorderLayout.NORTH);

        table = new DataTable("Tòa", "Tầng", "Mã căn", "Diện tích (m²)", "Trạng thái", "Cư dân liên quan", "Thao tác")
                .statusColumns(4)
                .columnWidths(56, 56, 90, 110, 100, 190, 90)
                .actionColumn(6, r -> canManage ? new String[]{"Xem", "Sửa"} : new String[]{"Xem"}, this::onAction);
        table.table().setPreferredScrollableViewportSize(new Dimension(700, PAGE_SIZE * (Theme.ROW_HEIGHT + 1)));
        table.onSelect(r -> onRowSelected());
        pager.onPage(this::load);

        JLabel note = Theme.label("Căn hộ đã có cư dân, thẻ, booking hoặc lịch sử chỉ được chuyển INACTIVE, không xóa.",
                Theme.FONT_BODY, Theme.TEXT_SECONDARY);
        JPanel south = new JPanel(new BorderLayout(0, Theme.SP_L));
        south.setOpaque(false);
        south.add(pager, BorderLayout.NORTH);
        south.add(note, BorderLayout.SOUTH);
        JPanel inner = new JPanel(new BorderLayout(0, Theme.SP_L));
        inner.setOpaque(false);
        inner.add(table, BorderLayout.CENTER);
        inner.add(south, BorderLayout.SOUTH);
        JPanel tablePanel = new JPanel(new BorderLayout());   // bảng cao đúng theo số hàng, không giãn hết khung
        tablePanel.setOpaque(false);
        tablePanel.add(inner, BorderLayout.NORTH);
        state = new StateView(tablePanel);

        detail = new ApartmentDetailPanel(apartments, canManage, this::openEdit, this::toggleStatus, () -> table.clearSelection());
        detailHolder.setOpaque(false);
        detailHolder.setBorder(BorderFactory.createEmptyBorder(0, Theme.SP_L, 0, 0));
        detailHolder.add(detail, BorderLayout.CENTER);
        detailHolder.setVisible(false);

        JPanel body = new JPanel(new BorderLayout());
        body.setOpaque(false);
        body.add(state, BorderLayout.CENTER);
        body.add(detailHolder, BorderLayout.EAST);
        add(body, BorderLayout.CENTER);
    }

    @Override public String title() { return "Căn hộ"; }

    @Override public void onShow() {
        loadFilterOptions();
        loadStats();
        load(page);
    }

    private record Stats(int total, int active, int occupied, int vacant) {}

    private void loadStats() {
        Async.run(() -> {
            List<ApartmentRow> all = apartments.search(ApartmentFilter.none(), 1, 200).items();
            int active = 0, occ = 0, vac = 0;
            for (ApartmentRow r : all) {
                if ("ACTIVE".equals(r.status())) active++;
                if (r.residentCount() > 0) occ++; else if ("ACTIVE".equals(r.status())) vac++;
            }
            return new Stats(all.size(), active, occ, vac);
        }, st -> {
            kpiTotal.setValue(String.valueOf(st.total()));
            kpiActive.setValue(String.valueOf(st.active()));
            kpiOccupied.setValue(String.valueOf(st.occupied()));
            kpiVacant.setValue(String.valueOf(st.vacant()));
        }, e -> { /* KPI chỉ mang tính tham khảo */ });
    }

    // ------------------------------------------------------------------ nạp dữ liệu

    private record FilterOptions(List<Building> buildings, List<Integer> floors) {}

    private void loadFilterOptions() {
        Async.run(() -> {
            List<Building> bs = buildingService.listBuildings();
            TreeSet<Integer> floors = new TreeSet<>();
            for (ApartmentRow r : apartments.search(ApartmentFilter.none(), 1, 200).items()) floors.add(r.floor());
            return new FilterOptions(bs, new ArrayList<>(floors));
        }, o -> {
            buildings = o.buildings();
            muteFilter = true;
            try {
                String selB = (String) buildingCombo.getSelectedItem();
                buildingCombo.removeAllItems();
                buildingCombo.addItem("Tất cả");
                for (Building b : o.buildings()) buildingCombo.addItem(b.label());
                if (selB != null) buildingCombo.setSelectedItem(selB);
                String selF = (String) floorCombo.getSelectedItem();
                floorCombo.removeAllItems();
                floorCombo.addItem("Tất cả");
                for (Integer f : o.floors()) floorCombo.addItem(String.valueOf(f));
                if (selF != null) floorCombo.setSelectedItem(selF);
            } finally {
                muteFilter = false;
            }
        }, e -> { /* lỗi nạp tùy chọn lọc không chặn màn hình */ });
    }

    private ApartmentFilter currentFilter() {
        UUID bid = null;
        int bi = buildingCombo.getSelectedIndex() - 1;
        if (bi >= 0 && bi < buildings.size()) bid = buildings.get(bi).id();
        Integer floor = null;
        if (floorCombo.getSelectedIndex() > 0) {
            try { floor = Integer.valueOf((String) floorCombo.getSelectedItem()); } catch (NumberFormatException ignored) { /* bỏ lọc */ }
        }
        String st = statusCombo.getSelectedIndex() <= 0 ? null : (String) statusCombo.getSelectedItem();
        String kw = search.text();
        return new ApartmentFilter(kw.isEmpty() ? null : kw, bid, floor, st);
    }

    private boolean filtered() {
        return !search.text().isEmpty() || buildingCombo.getSelectedIndex() > 0 || floorCombo.getSelectedIndex() > 0
                || statusCombo.getSelectedIndex() > 0;
    }

    private void load(int pg) {
        final int my = ++seq;
        final ApartmentFilter f = currentFilter();
        if (state.state() != StateView.State.CONTENT || rows.isEmpty()) state.showLoading();
        Async.run(() -> apartments.search(f, pg, PAGE_SIZE), p -> {
            if (my != seq) return;
            apply(p);
        }, (AppException e) -> {
            if (my != seq) return;
            rows = List.of();
            hideDetail();
            state.showError(e, () -> load(page));
        });
    }

    private static String area(ApartmentRow r) {
        return r.areaM2() == null ? null : r.areaM2().stripTrailingZeros().toPlainString();
    }

    private void apply(Page<ApartmentRow> p) {
        if (p.items().isEmpty() && p.total() > 0 && p.page() > 1) {
            load(p.totalPages());
            return;
        }
        page = p.page();
        total = p.total();
        rows = p.items();
        if (rows.isEmpty()) {
            showEmptyState();
            return;
        }
        List<Object[]> data = new ArrayList<>();
        for (ApartmentRow r : rows) {
            data.add(new Object[]{r.buildingCode(), new Num(r.floor(), String.valueOf(r.floor())), r.code(),
                    r.areaM2() == null ? null : new Num(r.areaM2().doubleValue(), area(r)),
                    r.status(), ResidentUiKit.blank(r.residentSummary()) ? null : r.residentSummary(), ""});
        }
        table.table().setPreferredScrollableViewportSize(new Dimension(700, data.size() * (Theme.ROW_HEIGHT + 1)));
        suppressSelect = true;
        try {
            table.setRows(data);
            ResidentTableStyle.apply(table.table(), ResidentTableStyle.Kind.CHIP, null, ResidentTableStyle.Kind.CODE);
        } finally {
            suppressSelect = false;
        }
        pager.update(page, PAGE_SIZE, total);
        state.showContent();
        int idx = -1;
        for (int i = 0; i < rows.size(); i++) if (rows.get(i).id().equals(selectedId)) { idx = i; break; }
        if (idx >= 0) {
            int view = table.table().convertRowIndexToView(idx);
            suppressSelect = true;
            try { table.table().setRowSelectionInterval(view, view); } finally { suppressSelect = false; }
            showDetail(selectedId);
        } else {
            hideDetail();
        }
    }

    private void openAddBuilding() {
        BuildingFormDialog dlg = new BuildingFormDialog(this, buildingService);
        if (dlg.showDialog() && dlg.saved() != null) {
            Toaster.success(this, "Đã thêm tòa " + dlg.saved().label());
            loadFilterOptions();
            loadStats();
        }
    }

    private void showEmptyState() {
        hideDetail();
        if (filtered()) {
            state.showEmpty("magnifying-glass", "Không tìm thấy căn hộ phù hợp với từ khóa / bộ lọc.", null, null);
        } else {
            state.showEmpty("building", "Chưa có căn hộ nào trong hệ thống.", canManage ? "Thêm căn hộ" : null, canManage ? this::openAdd : null);
        }
    }

    // ------------------------------------------------------------------ chọn hàng / chi tiết

    private void onRowSelected() {
        if (suppressSelect) return;
        int mi = table.selectedModelRow();
        if (mi < 0 || mi >= rows.size()) hideDetail();
        else showDetail(rows.get(mi).id());
    }

    private void showDetail(UUID id) {
        selectedId = id;
        detailHolder.setVisible(true);
        detail.load(id);
        revalidate();
    }

    private void hideDetail() {
        selectedId = null;
        detailHolder.setVisible(false);
        revalidate();
        repaint();
    }

    private void onAction(Object[] row, String action) {
        ApartmentRow r = byKey((String) row[0], (String) row[2]);
        if (r == null) return;
        if ("Sửa".equals(action)) {
            openEdit(r);
        } else {
            int view = table.table().convertRowIndexToView(rows.indexOf(r));
            if (view >= 0) table.table().setRowSelectionInterval(view, view);
            if (!r.id().equals(selectedId) || !detailHolder.isVisible()) showDetail(r.id());
        }
    }

    private ApartmentRow byKey(String buildingCode, String code) {
        for (ApartmentRow r : rows) if (r.buildingCode().equals(buildingCode) && r.code().equals(code)) return r;
        return null;
    }

    // ------------------------------------------------------------------ thêm / sửa / đổi trạng thái

    private void openAdd() {
        Async.run(this, buildingService::listActiveBuildings, bl -> {
            ApartmentFormDialog dlg = new ApartmentFormDialog(this, apartments, bl, null);
            if (dlg.showDialog() && dlg.saved() != null) afterSaved(dlg.saved(), true);
        });
    }

    private void openEdit(ApartmentRow row) {
        Async.run(this, buildingService::listActiveBuildings, bl -> {
            ApartmentFormDialog dlg = new ApartmentFormDialog(this, apartments, bl, row);
            if (dlg.showDialog() && dlg.saved() != null) afterSaved(dlg.saved(), false);
        });
    }

    private void afterSaved(ApartmentRow row, boolean created) {
        Toaster.success(this, (created ? "Đã thêm căn hộ " : "Đã cập nhật căn hộ ") + row.code() + " (tòa " + row.buildingCode() + ")");
        selectedId = row.id();
        loadFilterOptions();   // tầng mới có thể xuất hiện
        load(page);
    }

    private void toggleStatus(ApartmentRow row) {
        boolean toInactive = "ACTIVE".equals(row.status());
        String target = toInactive ? "INACTIVE" : "ACTIVE";
        String msg;
        if (toInactive) {
            msg = "Chuyển căn hộ " + row.code() + " (tòa " + row.buildingCode() + ") sang INACTIVE?"
                    + (row.residentCount() > 0 ? "\nCăn hộ đang có " + row.residentCount() + " cư dân liên kết; dữ liệu cư dân/thẻ không bị xóa."
                    : "")
                    + "\nCăn hộ INACTIVE không thể gán thêm cư dân mới. Hệ thống không cho phép xóa căn hộ.";
        } else {
            msg = "Kích hoạt lại căn hộ " + row.code() + " (tòa " + row.buildingCode() + ")?";
        }
        if (!Dialogs.confirm(this, toInactive ? "Chuyển căn hộ sang INACTIVE" : "Kích hoạt lại căn hộ", msg, toInactive,
                toInactive ? "Chuyển INACTIVE" : "Kích hoạt", "Hủy")) return;
        Async.run(this, () -> apartments.setStatus(row.id(), target), r -> {
            Toaster.success(this, "Đã chuyển căn hộ " + r.code() + " sang " + r.status());
            selectedId = r.id();
            load(page);
        });
    }

    // ------------------------------------------------------------------ hỗ trợ chụp ảnh (DemoMain: --screens Apartment#biến-thể)

    /**
     * Biến thể ảnh chụp: detail, empty, error, loading, add-dialog, edit-dialog, dup-error, confirm-inactive.
     * Trả cửa sổ (dialog đã prepare()) hoặc null (chỉ đổi trạng thái màn hình). Gọi trên EDT (đọc dữ liệu đồng bộ, chỉ cho ảnh minh họa).
     */
    public Object shotVariant(String variant) {
        switch (variant) {
            case "detail": {
                if (table.rowCount() > 0) {
                    state.showContent();
                    table.table().setRowSelectionInterval(0, 0);
                }
                return null;
            }
            case "empty": hideDetail(); showEmptyState(); return null;
            case "loading": hideDetail(); state.showLoading(); return null;
            case "error":
                hideDetail();
                state.showError(new AppException(ErrorCode.DB_CONNECTION_ERROR), () -> load(page));
                return null;
            case "add-dialog":
                return new ApartmentFormDialog(this, apartments, buildingService.listActiveBuildings(), null).prepare();
            case "dup-error": {
                ApartmentFormDialog d = new ApartmentFormDialog(this, apartments, buildingService.listActiveBuildings(), null);
                d.prepare();
                d.demoDuplicate(1, "A-1205", "12", "78.5", "Mã căn A-1205 đã tồn tại trong tòa A. Vui lòng nhập mã khác.");
                return d;
            }
            case "edit-dialog": {
                if (rows.isEmpty()) return null;
                return new ApartmentFormDialog(this, apartments, buildingService.listActiveBuildings(), rows.get(0)).prepare();
            }
            case "confirm-inactive": {
                if (rows.isEmpty()) return null;
                ApartmentRow r = rows.get(0);
                return Dialogs.confirmDialog(this, "Chuyển căn hộ sang INACTIVE",
                        "Chuyển căn hộ " + r.code() + " (tòa " + r.buildingCode() + ") sang INACTIVE?"
                                + (r.residentCount() > 0 ? "\nCăn hộ đang có " + r.residentCount() + " cư dân liên kết; dữ liệu cư dân/thẻ không bị xóa." : "")
                                + "\nCăn hộ INACTIVE không thể gán thêm cư dân mới. Hệ thống không cho phép xóa căn hộ.",
                        true, "Chuyển INACTIVE", "Hủy").prepare();
            }
            default: return null;
        }
    }
}
