package com.smartresident.ui.screens;

import com.smartresident.db.Page;
import com.smartresident.error.AppException;
import com.smartresident.cards.service.CardIssueService;
import com.smartresident.cards.service.IssueSession;
import com.smartresident.ui.components.Dialogs;
import com.smartresident.error.ErrorCode;
import com.smartresident.resident.model.Building;
import com.smartresident.resident.model.ResidentDetail;
import com.smartresident.resident.model.ResidentFilter;
import com.smartresident.resident.model.ResidentRow;
import com.smartresident.resident.service.ApartmentService;
import com.smartresident.resident.service.BuildingService;
import com.smartresident.resident.service.ResidentService;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.DataTable;
import com.smartresident.ui.components.KpiCard;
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
import java.util.UUID;

/**
 * UI-03 Cư dân (FR-03): tìm kiếm / lọc, bảng phân trang, panel chi tiết bên phải, form thêm/sửa, đổi trạng thái.
 * Mọi truy vấn chạy qua {@link Async}; nút hiển thị theo quyền (Guard.can), quyền thật kiểm ở service.
 */
public class ResidentScreen extends ScreenPanel {
    private static final int PAGE_SIZE = 10;

    private final ResidentService residents = new ResidentService();
    private final ApartmentService apartments = new ApartmentService();
    private final BuildingService buildingService = new BuildingService();
    private final boolean canCreate = Guard.can(Permission.RESIDENT_CREATE);
    private final boolean canUpdate = Guard.can(Permission.RESIDENT_UPDATE);
    private final boolean canIssue = Guard.can(Permission.CARD_ISSUE);
    private final CardIssueService issueService = new CardIssueService();

    private final SearchBar search = new SearchBar("Tìm kiếm", "Mã, tên, điện thoại, căn hộ…");
    private final JComboBox<String> statusCombo, cardCombo;
    private final JComboBox<String> buildingCombo;
    private final DataTable table;
    private final PaginationBar pager = new PaginationBar().unit("cư dân");
    private final StateView state;
    private final ResidentDetailPanel detail;
    private final JPanel detailHolder = new JPanel(new BorderLayout());

    /** Bộ lọc trạng thái thẻ: nhãn hiển thị song song với giá trị gửi xuống ResidentFilter. */
    private static final String[] CARD_FILTER_LABELS = {"Tất cả", "ACTIVE", "PENDING", "BLOCKED", "PREPARING", "REVOKED", "PERSONALIZATION_FAILED", "Chưa có thẻ"};
    private static final String[] CARD_FILTER_VALUES = {null, "ACTIVE", "PENDING", "BLOCKED", "PREPARING", "REVOKED", "PERSONALIZATION_FAILED", ResidentFilter.NO_CARD};

    private List<Building> buildings = List.of();
    private List<ResidentRow> rows = List.of();
    private int page = 1, total = 0, seq = 0;
    private boolean muteFilter, suppressSelect;
    private UUID selectedId;

    /** Dải KPI tổng quan phía trên (bấm thẻ để lọc nhanh). */
    private final KpiCard kpiTotal = new KpiCard("Tổng cư dân", "—", "users", Theme.PRIMARY);
    private final KpiCard kpiActive = new KpiCard("Đang hoạt động", "—", "user-check", Theme.SUCCESS);
    private final KpiCard kpiCard = new KpiCard("Thẻ đang hoạt động", "—", "id-card", Theme.hex("#7C3AED"));
    private final KpiCard kpiNoCard = new KpiCard("Chưa có thẻ", "—", "triangle-exclamation", Theme.WARNING);

    public ResidentScreen() {
        setLayout(new BorderLayout(0, Theme.SP_L));

        // --- hàng tìm kiếm + lọc + nút thêm ---
        statusCombo = search.addFilter("Trạng thái", "Tất cả", "ACTIVE", "INACTIVE", "SUSPENDED");
        cardCombo = search.addFilter("Thẻ", CARD_FILTER_LABELS);
        buildingCombo = search.addFilter("Tòa", "Tất cả");
        for (JComboBox<String> cb : java.util.List.of(statusCombo, cardCombo)) cb.setPreferredSize(new Dimension(170, cb.getPreferredSize().height));
        search.onSearch(s -> load(1));
        search.onFilterChange(() -> { if (!muteFilter) load(1); });
        if (canCreate) {
            JButton add = Buttons.primary("Thêm cư dân", "plus");
            add.addActionListener(e -> openAdd());
            search.addTrailing(add);
        }
        JPanel kpis = new JPanel(new GridLayout(1, 4, Theme.SP_L, 0));
        kpis.setOpaque(false);
        kpis.add(kpiClickable(kpiTotal, () -> resetFilters(0, 0)));
        kpis.add(kpiClickable(kpiActive, () -> resetFilters(1, 0)));
        kpis.add(kpiClickable(kpiCard, () -> resetFilters(0, 1)));
        kpis.add(kpiClickable(kpiNoCard, () -> resetFilters(0, CARD_FILTER_LABELS.length - 1)));
        JPanel north = new JPanel(new BorderLayout(0, Theme.SP_L));
        north.setOpaque(false);
        north.add(kpis, BorderLayout.NORTH);
        north.add(ResidentUiKit.flushLeft(search, 16), BorderLayout.CENTER);
        add(north, BorderLayout.NORTH);

        // --- bảng + phân trang ---
        table = new DataTable("Mã cư dân", "Họ tên", "Điện thoại", "Căn hộ", "Thẻ", "Trạng thái", "Thao tác")
                .statusColumns(4, 5)
                .columnWidths(90, 210, 118, 86, 100, 100, 140)
                .actionColumn(6, this::actionsFor, this::onAction);
        table.table().setPreferredScrollableViewportSize(new Dimension(700, PAGE_SIZE * (Theme.ROW_HEIGHT + 1)));
        table.onSelect(r -> onRowSelected());
        pager.onPage(this::load);
        JPanel inner = new JPanel(new BorderLayout(0, Theme.SP_L));
        inner.setOpaque(false);
        inner.add(table, BorderLayout.CENTER);
        inner.add(pager, BorderLayout.SOUTH);
        JPanel tablePanel = new JPanel(new BorderLayout());   // bảng cao đúng theo số hàng, không giãn hết khung
        tablePanel.setOpaque(false);
        tablePanel.add(inner, BorderLayout.NORTH);
        state = new StateView(tablePanel);

        // --- panel chi tiết ---
        detail = new ResidentDetailPanel(residents, canUpdate, canIssue, this::openEdit, this::openStatus,
                d -> issueCard(d.resident().id(), d.resident().fullName(), d.resident().code()), () -> table.clearSelection());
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

    @Override public String title() { return "Cư dân"; }

    @Override public void onShow() {
        loadBuildings();
        loadStats();
        load(page);
    }

    // ------------------------------------------------------------------ KPI

    private record Stats(int total, int active, int card, int noCard) {}

    private void loadStats() {
        Async.run(() -> new Stats(
                countOf(new ResidentFilter(null, null, null, null, null)),
                countOf(new ResidentFilter(null, "ACTIVE", null, null, null)),
                countOf(new ResidentFilter(null, null, null, null, "ACTIVE")),
                countOf(new ResidentFilter(null, "ACTIVE", null, null, ResidentFilter.NO_CARD))), st -> {
            kpiTotal.setValue(String.valueOf(st.total()));
            kpiActive.setValue(String.valueOf(st.active()));
            kpiCard.setValue(String.valueOf(st.card()));
            kpiNoCard.setValue(String.valueOf(st.noCard()));
        }, e -> { /* KPI chỉ mang tính tham khảo */ });
    }

    private int countOf(ResidentFilter f) { return residents.search(f, 1, 1).total(); }

    private JComponent kpiClickable(KpiCard c, Runnable onClick) {
        c.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        c.setToolTipText("Bấm để lọc nhanh");
        c.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent e) { onClick.run(); }
        });
        return c;
    }

    /** Đặt nhanh bộ lọc trạng thái / thẻ (chỉ số combo), xóa các lọc khác rồi nạp trang 1. */
    private void resetFilters(int statusIdx, int cardIdx) {
        muteFilter = true;
        try {
            statusCombo.setSelectedIndex(statusIdx);
            cardCombo.setSelectedIndex(cardIdx);
            buildingCombo.setSelectedIndex(0);
        } finally {
            muteFilter = false;
        }
        load(1);
    }

    // ------------------------------------------------------------------ nạp dữ liệu

    private void loadBuildings() {
        Async.run(buildingService::listBuildings, list -> {
            String sel = (String) buildingCombo.getSelectedItem();
            buildings = list;
            muteFilter = true;
            try {
                buildingCombo.removeAllItems();
                buildingCombo.addItem("Tất cả");
                for (Building b : list) buildingCombo.addItem(b.label());
                if (sel != null) buildingCombo.setSelectedItem(sel);
            } finally {
                muteFilter = false;
            }
        }, e -> { /* lỗi nạp danh mục tòa không chặn màn hình; lỗi thật hiện ở bảng */ });
    }

    private ResidentFilter currentFilter() {
        UUID bid = null;
        int bi = buildingCombo.getSelectedIndex() - 1;
        if (bi >= 0 && bi < buildings.size()) bid = buildings.get(bi).id();
        String st = statusCombo.getSelectedIndex() <= 0 ? null : (String) statusCombo.getSelectedItem();
        String kw = search.text();
        int ci = cardCombo.getSelectedIndex();
        String cs = ci <= 0 ? null : CARD_FILTER_VALUES[ci];
        return new ResidentFilter(kw.isEmpty() ? null : kw, st, bid, null, cs);
    }

    private boolean filtered() {
        return !search.text().isEmpty() || statusCombo.getSelectedIndex() > 0 || cardCombo.getSelectedIndex() > 0 || buildingCombo.getSelectedIndex() > 0;
    }

    /** Nạp trang {@code pg} theo bộ lọc hiện tại. Lần đầu / sau lỗi / khi đang trống: hiện Loading; còn lại giữ bảng cũ tới khi có dữ liệu mới. */
    private void load(int pg) {
        final int my = ++seq;
        final ResidentFilter f = currentFilter();
        if (state.state() != StateView.State.CONTENT || rows.isEmpty()) state.showLoading();
        Async.run(() -> residents.search(f, pg, PAGE_SIZE), p -> {
            if (my != seq) return;
            apply(p);
        }, (AppException e) -> {
            if (my != seq) return;
            rows = List.of();
            hideDetail();
            state.showError(e, () -> load(page));
        });
    }

    private void apply(Page<ResidentRow> p) {
        if (p.items().isEmpty() && p.total() > 0 && p.page() > 1) {   // trang cuối bị rút ngắn sau khi đổi dữ liệu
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
        for (ResidentRow r : rows) {
            data.add(new Object[]{r.code(), r.fullName(), r.phone(), r.apartmentCode(), r.cardStatus(), r.status(), ""});
        }
        table.table().setPreferredScrollableViewportSize(new Dimension(700, data.size() * (Theme.ROW_HEIGHT + 1)));
        suppressSelect = true;
        try {
            table.setRows(data);
            ResidentTableStyle.apply(table.table());
        } finally {
            suppressSelect = false;
        }
        pager.update(page, PAGE_SIZE, total);
        state.showContent();
        // giữ chọn hàng (nếu cư dân vẫn nằm trong trang) và làm mới chi tiết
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

    private void showEmptyState() {
        hideDetail();
        if (filtered()) {
            state.showEmpty("magnifying-glass", "Không tìm thấy cư dân phù hợp với từ khóa / bộ lọc.", null, null);
        } else {
            state.showEmpty("users", "Chưa có cư dân nào trong hệ thống.", canCreate ? "Thêm cư dân" : null, canCreate ? this::openAdd : null);
        }
    }

    // ------------------------------------------------------------------ chọn hàng / chi tiết

    private void onRowSelected() {
        if (suppressSelect) return;
        int mi = table.selectedModelRow();
        if (mi < 0 || mi >= rows.size()) {
            hideDetail();
        } else {
            showDetail(rows.get(mi).id());
        }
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

    /** Thao tác trên từng hàng; cư dân ACTIVE chưa có thẻ sống có thêm "Cấp thẻ". */
    private String[] actionsFor(Object[] row) {
        List<String> a = new ArrayList<>(List.of("Xem"));
        if (canUpdate) a.add("Sửa");
        if (canIssue && "ACTIVE".equals(row[5]) && !hasLiveCard((String) row[4])) a.add("Cấp thẻ");
        return a.toArray(new String[0]);
    }

    private static boolean hasLiveCard(String cardStatus) {
        return cardStatus != null && !"REVOKED".equals(cardStatus) && !"PERSONALIZATION_FAILED".equals(cardStatus);
    }

    /** Mở wizard cấp thẻ với cư dân đã chọn sẵn (bỏ bước chọn cư dân); xong thì làm mới danh sách + chi tiết. */
    private void issueCard(UUID residentId, String name, String code) {
        Async.run(() -> issueService.begin(residentId), (IssueSession s) -> {
            new CardIssueWizardDialog(this, issueService, s, name + " (" + code + ")")
                    .onSuccess(r -> Toaster.success(this, "Đã cấp thẻ " + r.cardNumber() + " cho " + r.residentName() + "."))
                    .showWizard();
            selectedId = residentId;
            loadStats();
            load(page);
        }, (AppException e) -> Dialogs.error(this, e));
    }

    private void onAction(Object[] row, String action) {
        ResidentRow r = byCode((String) row[0]);
        if (r == null) return;
        if ("Cấp thẻ".equals(action)) {
            issueCard(r.id(), r.fullName(), r.code());
        } else if ("Sửa".equals(action)) {
            openEdit(r.id());
        } else {
            int mi = rows.indexOf(r);
            int view = table.table().convertRowIndexToView(mi);
            if (view >= 0) table.table().setRowSelectionInterval(view, view);
            if (!r.id().equals(selectedId) || !detailHolder.isVisible()) showDetail(r.id());
        }
    }

    private ResidentRow byCode(String code) {
        for (ResidentRow r : rows) if (r.code().equals(code)) return r;
        return null;
    }

    // ------------------------------------------------------------------ thêm / sửa / đổi trạng thái

    private record FormData(List<Building> buildings, ResidentDetail detail) {}

    private void openAdd() {
        Async.run(this, () -> new FormData(buildingService.listActiveBuildings(), null), d -> {
            ResidentFormDialog dlg = new ResidentFormDialog(this, residents, apartments, d.buildings(), null);
            if (dlg.showDialog() && dlg.saved() != null) afterSaved(dlg.saved(), true, dlg);
        });
    }

    private void openEdit(ResidentDetail current) { openEdit(current.resident().id()); }

    private void openEdit(UUID id) {
        Async.run(this, () -> new FormData(buildingService.listActiveBuildings(), residents.get(id)), d -> {
            ResidentFormDialog dlg = new ResidentFormDialog(this, residents, apartments, d.buildings(), d.detail());
            if (dlg.showDialog() && dlg.saved() != null) afterSaved(dlg.saved(), false, dlg);
        });
    }

    private void afterSaved(ResidentRow row, boolean created, ResidentFormDialog dlg) {
        afterSaved(row, created);
        // sửa hồ sơ: nếu thẻ của cư dân đang ở đầu đọc thì mời cập nhật thông tin (mã hóa AES) trên thẻ
        Runnable infoOffer = () -> {
            if (!created && canUpdate) InfoCardSync.offerAfterSave(this, row.id(), row.fullName(), () -> showDetail(row.id()));
        };
        if (dlg.photoNote() != null) {
            Toaster.warn(this, dlg.photoNote());
            infoOffer.run();
        } else if (dlg.photoChanged() && canUpdate && dlg.photoAdded()) {
            // ảnh vừa lưu/đổi: mời ghi ảnh lên thẻ luôn, rồi tới thông tin
            PhotoCardSync.offerAfterSave(this, row.id(), row.fullName(), () -> {
                showDetail(row.id());
                infoOffer.run();
            });
        } else {
            infoOffer.run();
        }
    }

    private void afterSaved(ResidentRow row, boolean created) {
        Toaster.success(this, (created ? "Đã thêm cư dân " : "Đã cập nhật cư dân ") + row.code() + " — " + row.fullName());
        selectedId = row.id();
        // thêm mới: không có bộ lọc thì nhảy tới trang cuối (mã tăng dần) để thấy ngay hàng mới
        int target = created && !filtered() ? Math.max(1, (total + 1 + PAGE_SIZE - 1) / PAGE_SIZE) : page;
        loadStats();
        load(target);
    }

    private void openStatus(ResidentDetail current) {
        ResidentStatusDialog dlg = new ResidentStatusDialog(this, residents, current);
        if (dlg.showDialog() && dlg.saved() != null) {
            ResidentRow r = dlg.saved();
            Toaster.success(this, "Đã chuyển " + r.code() + " sang trạng thái " + r.status());
            selectedId = r.id();
            loadStats();
            load(page);
        }
    }

    // ------------------------------------------------------------------ hỗ trợ chụp ảnh (DemoMain: --screens Resident#biến-thể)

    /**
     * Biến thể ảnh chụp: detail, empty, error, loading, add-dialog, edit-dialog, dup-error, status-dialog, status-card-warning.
     * Trả cửa sổ (dialog đã prepare()) hoặc null (chỉ đổi trạng thái màn hình). Gọi trên EDT; dữ liệu dialog đọc đồng bộ (chỉ cho ảnh minh họa).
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
            case "no-card": {   // lọc "Chưa có thẻ" + mở chi tiết hàng đầu (xem nút Cấp thẻ)
                ResidentFilter nf = new ResidentFilter(null, "ACTIVE", null, null, ResidentFilter.NO_CARD);
                List<ResidentRow> nc = residents.search(nf, 1, 1).items();
                if (!nc.isEmpty()) {
                    detailHolder.setVisible(true);
                    detail.load(nc.get(0).id());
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
                return new ResidentFormDialog(this, residents, apartments, buildingService.listActiveBuildings(), null).prepare();
            case "dup-error": {
                ResidentFormDialog d = new ResidentFormDialog(this, residents, apartments, buildingService.listActiveBuildings(), null);
                d.prepare();
                d.demoDuplicate("CD-0001", "Nguyễn Thị Lan", "0912 345 678", "lan@mail.com",
                        "Mã cư dân CD-0001 đã tồn tại. Vui lòng nhập mã khác.");
                return d;
            }
            case "edit-dialog": {
                if (rows.isEmpty()) return null;
                return new ResidentFormDialog(this, residents, apartments, buildingService.listActiveBuildings(),
                        residents.get(rows.get(0).id())).prepare();
            }
            case "status-dialog":
            case "status-card-warning": {
                ResidentRow target = null;
                for (ResidentRow r : rows) if ("ACTIVE".equals(r.cardStatus()) && "ACTIVE".equals(r.status())) { target = r; break; }
                if (target == null && !rows.isEmpty()) target = rows.get(0);
                if (target == null) return null;
                ResidentStatusDialog d = new ResidentStatusDialog(this, residents, residents.get(target.id()));
                d.prepare();
                d.preselect("INACTIVE", "Cư dân chuyển đi nơi khác");
                return d;
            }
            default: return null;
        }
    }
}
