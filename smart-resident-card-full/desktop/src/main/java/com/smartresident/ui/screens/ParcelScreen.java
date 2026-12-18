package com.smartresident.ui.screens;

import com.smartresident.db.Page;
import com.smartresident.error.AppException;
import com.smartresident.parcel.model.HandoverRecord;
import com.smartresident.parcel.model.ParcelAuthorization;
import com.smartresident.parcel.model.ParcelDetail;
import com.smartresident.parcel.model.ParcelFilter;
import com.smartresident.parcel.model.ParcelRow;
import com.smartresident.parcel.model.ReceiveResult;
import com.smartresident.parcel.service.ParcelPhotoService;
import com.smartresident.parcel.service.ParcelService;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.DataTable;
import com.smartresident.ui.components.KpiCard;
import com.smartresident.ui.components.Dialogs;
import com.smartresident.ui.components.PaginationBar;
import com.smartresident.ui.components.Panels;
import com.smartresident.ui.components.SearchBar;
import com.smartresident.ui.components.StateView;
import com.smartresident.ui.components.StatusBadge;
import com.smartresident.ui.components.Toaster;
import com.smartresident.ui.shell.ScreenPanel;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;
import com.smartresident.ui.util.Html;

import javax.swing.*;
import java.awt.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * UI-10 Bưu phẩm (FR-21, FR-22). Trái: tìm kiếm + lọc trạng thái + bảng + phân trang. Phải: tab "Tiếp nhận" (PARCEL_CREATE) và
 * "Chi tiết" (thông tin, lịch sử bàn giao SUCCESS/REJECTED/UNDONE, ủy quyền). Thao tác theo quyền: bàn giao/ủy quyền
 * (PARCEL_HANDOVER), xử lý NEEDS_REVIEW (PARCEL_CREATE), hoàn tác (PARCEL_UNDO). Quyền thật nằm ở service; UI chỉ ẩn nút.
 */
public class ParcelScreen extends ScreenPanel {
    static final int PAGE_SIZE = 10;
    private static final DateTimeFormatter SHORT = DateTimeFormatter.ofPattern("dd/MM HH:mm");
    private static final DateTimeFormatter FULL = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
    private static final String ALL = "Tất cả", PENDING = "Chờ xử lý";

    private final ParcelService svc = new ParcelService();
    private final ParcelPhotoService photoSvc = new ParcelPhotoService();

    private final SearchBar search = new SearchBar("Tìm kiếm", "Mã vận đơn, người nhận, căn hộ…");
    private final JComboBox<String> statusFilter;
    private final DataTable table = new DataTable("Mã BP", "Mã vận đơn", "Đơn vị", "Người nhận", "Căn hộ", "Nhận lúc", "Trạng thái", "Thao tác");
    private final StateView state = new StateView(table);
    private final KpiCard kpiTotal = new KpiCard("Tổng bưu phẩm", "—", "box", Theme.PRIMARY);
    private final KpiCard kpiReceived = new KpiCard("Chờ bàn giao", "—", "box-open", Theme.WARNING);
    private final KpiCard kpiReview = new KpiCard("Cần xử lý", "—", "triangle-exclamation", Theme.DANGER);
    private final KpiCard kpiDelivered = new KpiCard("Đã bàn giao", "—", "circle-check", Theme.SUCCESS);
    private final PaginationBar pager = new PaginationBar().unit("bưu phẩm");
    private final JTabbedPane tabs = new JTabbedPane();
    private ParcelReceivePanel receivePanel;
    private final ParcelScrollPanel detailBody = new ParcelScrollPanel();
    private final StateView detailState;
    private final JPanel detailHost = new JPanel(new BorderLayout());

    private final Map<String, ParcelRow> byCode = new HashMap<>();
    private List<ParcelRow> rows = List.of();
    private int page = 1;
    private int loadSeq, detailSeq;
    private boolean suppressSelect;
    private UUID selectedId;
    private boolean busy;

    public ParcelScreen() {
        setLayout(new BorderLayout(0, Theme.SP_L));

        statusFilter = search.addFilter("Trạng thái", ALL, PENDING, "RECEIVED", "NEEDS_REVIEW", "DELIVERED", "RETURNED");
        statusFilter.setPreferredSize(new Dimension(200, Theme.CONTROL_HEIGHT));
        search.onSearch(q -> { page = 1; reload(); });
        search.onFilterChange(() -> { page = 1; reload(); });
        JPanel kpis = new JPanel(new GridLayout(1, 4, Theme.SP_L, 0));
        kpis.setOpaque(false);
        kpis.add(clickable(kpiTotal, ALL));
        kpis.add(clickable(kpiReceived, "RECEIVED"));
        kpis.add(clickable(kpiReview, "NEEDS_REVIEW"));
        kpis.add(clickable(kpiDelivered, "DELIVERED"));
        JPanel north = new JPanel(new BorderLayout(0, Theme.SP_L));
        north.setOpaque(false);
        north.add(kpis, BorderLayout.NORTH);
        north.add(search, BorderLayout.CENTER);
        add(north, BorderLayout.NORTH);

        // ---- bảng ----
        table.statusColumns(6).columnWidths(80, 118, 70, 160, 76, 88, 132, 80)
                .actionColumn(7, this::actionsFor, this::onAction);
        table.setEmptyText("Không có bưu phẩm");
        minWidths(table, 74, 100, 60, 130, 64, 84, 130, 74);
        table.onSelect(this::onRowSelected);
        JPanel left = new JPanel(new BorderLayout(0, Theme.SP_L));
        left.setOpaque(false);
        left.add(state, BorderLayout.CENTER);
        pager.onPage(p -> { page = p; reload(); });
        left.add(pager, BorderLayout.SOUTH);
        add(left, BorderLayout.CENTER);

        // ---- bên phải: tiếp nhận + chi tiết ----
        JPanel right = Panels.card(new BorderLayout(), Theme.SP_M);
        right.setPreferredSize(new Dimension(340, 10));
        tabs.setOpaque(false);
        if (Guard.can(Permission.PARCEL_CREATE)) {
            receivePanel = new ParcelReceivePanel(svc, this::onReceived);
            tabs.addTab("Tiếp nhận", wrapTab(receivePanel));
        }
        detailState = new StateView(detailBody.wrap());
        detailHost.setOpaque(false);
        detailHost.add(detailState);
        tabs.addTab("Chi tiết", wrapTab(detailHost));
        right.add(tabs, BorderLayout.CENTER);
        add(right, BorderLayout.EAST);
        showDetailPlaceholder();
        state.showLoading();
    }

    /** Chiều rộng tối thiểu từng cột (không để badge/ngày bị cắt khi cửa sổ hẹp). */
    static void minWidths(DataTable t, int... w) {
        for (int i = 0; i < w.length && i < t.table().getColumnCount(); i++) t.table().getColumnModel().getColumn(i).setMinWidth(w[i]);
    }

    private static JComponent wrapTab(JComponent c) {
        JPanel p = new JPanel(new BorderLayout());
        p.setOpaque(false);
        p.setBorder(BorderFactory.createEmptyBorder(12, 4, 0, 4));
        p.add(c, BorderLayout.CENTER);
        return p;
    }

    @Override public String title() { return "Bưu phẩm"; }

    @Override public void onShow() { reload(); }

    // ================================================================== định dạng

    static String fmt(LocalDateTime t) { return t == null ? "—" : SHORT.format(t); }

    static String fmtFull(LocalDateTime t) { return t == null ? "—" : FULL.format(t); }

    /** dd/MM/yyyy HH:mm hoặc dd/MM/yyyy (đầu ngày). */
    static LocalDateTime parseDateTime(String s) throws DateTimeParseException {
        String t = s == null ? "" : s.trim();
        if (t.length() <= 10) return LocalDate.parse(t, DateTimeFormatter.ofPattern("dd/MM/yyyy")).atStartOfDay();
        return LocalDateTime.parse(t, FULL);
    }

    // ================================================================== nạp danh sách

    private record Stats(int total, int received, int review, int delivered) {}

    private int count(String status) { return svc.search(new ParcelFilter(status, null, null, null), 1, 1).total(); }

    private void loadStats() {
        Async.run(() -> new Stats(count(null), count("RECEIVED"), count("NEEDS_REVIEW"), count("DELIVERED")), st -> {
            kpiTotal.setValue(String.valueOf(st.total()));
            kpiReceived.setValue(String.valueOf(st.received()));
            kpiReview.setValue(String.valueOf(st.review()));
            kpiDelivered.setValue(String.valueOf(st.delivered()));
        }, e -> { /* KPI chỉ mang tính tham khảo */ });
    }

    /** Thẻ KPI bấm được: đặt bộ lọc trạng thái tương ứng. */
    private JComponent clickable(KpiCard c, String status) {
        c.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        c.setToolTipText("Bấm để lọc nhanh");
        c.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent e) { statusFilter.setSelectedItem(status); }
        });
        return c;
    }

    private void reload() {
        loadStats();
        final int my = ++loadSeq;
        state.showLoading("Đang tải danh sách bưu phẩm…");
        final int pg = page;
        final String kw = search.text();
        final String sel = String.valueOf(statusFilter.getSelectedItem());
        final boolean pendingMode = PENDING.equals(sel) && kw.isEmpty();
        final String status = ALL.equals(sel) || PENDING.equals(sel) ? null : sel;
        Async.run(() -> pendingMode ? svc.pending(pg, PAGE_SIZE)
                        : svc.search(new ParcelFilter(status, kw.isEmpty() ? null : kw, null, null), pg, PAGE_SIZE),
                p -> { if (my == loadSeq) showPage(p, kw.isEmpty() && status == null); },
                e -> { if (my == loadSeq) state.showError(e, this::reload); });
    }

    private void showPage(Page<ParcelRow> p, boolean unfiltered) {
        rows = p.items();
        byCode.clear();
        for (ParcelRow r : rows) byCode.put(r.parcelCode(), r);
        if (p.total() == 0) {
            pager.update(1, PAGE_SIZE, 0);
            if (unfiltered && Guard.can(Permission.PARCEL_CREATE)) {
                state.showEmpty("box", "Chưa có bưu phẩm nào.", "Tiếp nhận bưu phẩm", () -> tabs.setSelectedIndex(0));
            } else {
                state.showEmpty("box", unfiltered ? "Chưa có bưu phẩm nào." : "Không tìm thấy bưu phẩm phù hợp với bộ lọc.", null, null);
            }
            return;
        }
        suppressSelect = true;
        try {
            table.setRows(toRows(rows));
            ResidentTableStyle.apply(table.table(), ResidentTableStyle.Kind.CODE, null, ResidentTableStyle.Kind.CHIP,
                    ResidentTableStyle.Kind.NAME, ResidentTableStyle.Kind.CHIP);
            int sel = -1;
            for (int i = 0; i < rows.size(); i++) if (rows.get(i).parcelId().equals(selectedId)) sel = i;
            if (sel >= 0) table.table().setRowSelectionInterval(table.table().convertRowIndexToView(sel), table.table().convertRowIndexToView(sel));
        } finally { suppressSelect = false; }
        pager.update(p.page(), p.pageSize(), p.total());
        state.showContent();
        if (selectedId != null) loadDetail(selectedId, false);
    }

    private static List<Object[]> toRows(List<ParcelRow> src) {
        java.util.ArrayList<Object[]> out = new java.util.ArrayList<>();
        for (ParcelRow r : src) {
            out.add(new Object[]{r.parcelCode(), r.trackingCode(), r.courier(), r.recipientName(),
                    r.apartmentCode() == null ? null : r.apartmentCode(), fmt(r.receivedAt()), r.status(), null});
        }
        return out;
    }

    private String[] actionsFor(Object[] row) {
        ParcelRow p = byCode.get(String.valueOf(row[0]));
        if (p == null) return new String[0];
        switch (p.status()) {
            case "RECEIVED": return Guard.can(Permission.PARCEL_HANDOVER) ? new String[]{"Bàn giao"} : new String[]{"Xem"};
            case "NEEDS_REVIEW": return Guard.can(Permission.PARCEL_CREATE) ? new String[]{"Xử lý"} : new String[]{"Xem"};
            default: return new String[]{"Xem"};
        }
    }

    private void onAction(Object[] row, String action) {
        ParcelRow p = byCode.get(String.valueOf(row[0]));
        if (p == null) return;
        switch (action) {
            case "Bàn giao": openHandover(p); break;
            case "Xử lý": openResolve(p); break;
            default: showDetailTab(); break;
        }
    }

    private void onRowSelected(Object[] row) {
        if (suppressSelect) return;
        if (row == null) { selectedId = null; showDetailPlaceholder(); return; }
        ParcelRow p = byCode.get(String.valueOf(row[0]));
        if (p == null) return;
        selectedId = p.parcelId();
        showDetailTab();
        loadDetail(p.parcelId(), true);
    }

    private void showDetailTab() { tabs.setSelectedIndex(tabs.getTabCount() - 1); }

    // ================================================================== chi tiết

    private void showDetailPlaceholder() {
        detailState.showEmpty("box", "Chọn một bưu phẩm trong danh sách để xem chi tiết.", null, null);
    }

    private void loadDetail(UUID id, boolean spinner) {
        final int my = ++detailSeq;
        if (spinner) detailState.showLoading("Đang tải chi tiết…");
        Async.run(() -> svc.detail(id), d -> { if (my == detailSeq) renderDetail(d); },
                e -> { if (my == detailSeq) detailState.showError(e, () -> loadDetail(id, true)); });
    }

    private void renderDetail(ParcelDetail d) {
        ParcelRow p = d.parcel();
        detailBody.removeAll();
        JPanel head = new JPanel(new BorderLayout(8, 0));
        head.setOpaque(false);
        head.add(Theme.label(p.parcelCode(), Theme.FONT_SECTION, Theme.TEXT), BorderLayout.WEST);
        JPanel bw = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        bw.setOpaque(false);
        bw.add(StatusBadge.of(p.status()));
        head.add(bw, BorderLayout.EAST);
        put(detailBody, head, 4);
        put(detailBody, Theme.label(p.trackingCode() + (p.courier() == null ? "" : " • " + p.courier()), Theme.FONT_BODY, Theme.TEXT_SECONDARY), 12);

        put(detailBody, photoSection(p), 10);

        String who = p.residentName() != null ? p.residentName() + " (" + p.residentCode() + ")" : p.recipientName();
        put(detailBody, kv("Cư dân nhận", who == null ? "Chưa xác định" : who), 8);
        put(detailBody, kv("Căn hộ", p.apartmentCode() == null ? "—" : p.apartmentCode()
                + (p.buildingCode() == null ? "" : " • " + p.buildingCode())), 8);
        put(detailBody, kv("Nhận lúc", fmtFull(p.receivedAt()) + (p.receivedByName() == null ? "" : " • " + p.receivedByName())), 8);
        if (p.deliveredAt() != null) put(detailBody, kv("Bàn giao lúc", fmtFull(p.deliveredAt())), 8);
        if (p.note() != null && !p.note().isBlank()) put(detailBody, kv("Ghi chú", p.note()), 8);

        // nút hành động theo trạng thái + quyền
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        actions.setOpaque(false);
        if ("RECEIVED".equals(p.status()) && Guard.can(Permission.PARCEL_HANDOVER)) {
            JButton b = Buttons.primary("Bàn giao", "handshake");
            b.addActionListener(e -> openHandover(p));
            actions.add(b);
            if (p.residentId() != null) {
                JButton a = Buttons.secondary("Ủy quyền", "user-plus");
                a.addActionListener(e -> openAuthorization(p));
                actions.add(a);
            }
        }
        if ("NEEDS_REVIEW".equals(p.status()) && Guard.can(Permission.PARCEL_CREATE)) {
            JButton b = Buttons.primary("Xử lý", "user-check");
            b.addActionListener(e -> openResolve(p));
            actions.add(b);
        }
        if ("DELIVERED".equals(p.status()) && Guard.can(Permission.PARCEL_UNDO)) {
            JButton b = Buttons.danger("Hoàn tác bàn giao", "rotate-left");
            b.addActionListener(e -> openUndo(p));
            actions.add(b);
        }
        if (actions.getComponentCount() > 0) put(detailBody, actions, 16);

        // lịch sử bàn giao
        put(detailBody, sectionTitle("Lịch sử bàn giao (" + d.handovers().size() + ")"), 16);
        if (d.handovers().isEmpty()) {
            put(detailBody, Theme.label("Chưa có lần bàn giao nào.", Theme.FONT_BODY, Theme.TEXT_SECONDARY), 6);
        }
        for (HandoverRecord h : d.handovers()) put(detailBody, handoverEntry(h), 8);

        // ủy quyền
        put(detailBody, sectionTitle("Ủy quyền nhận (" + d.authorizations().size() + ")"), 16);
        if (d.authorizations().isEmpty()) {
            put(detailBody, Theme.label("Không có ủy quyền.", Theme.FONT_BODY, Theme.TEXT_SECONDARY), 6);
        }
        for (ParcelAuthorization a : d.authorizations()) put(detailBody, authorizationEntry(a, p), 8);

        detailBody.add(Box.createVerticalGlue());
        detailBody.revalidate();
        detailBody.repaint();
        detailState.showContent();
    }

    /** Ảnh bưu phẩm: xem (bấm để phóng to) và, nếu có quyền tiếp nhận, thêm / đổi / xóa. */
    private JComponent photoSection(ParcelRow p) {
        ParcelPhotoView view = new ParcelPhotoView(280, 150);
        JButton choose = Buttons.secondary("Thêm ảnh", "upload");
        JButton remove = Buttons.text("Xóa ảnh", "trash");
        remove.setVisible(false);
        Runnable[] busy = {null};
        Async.run(() -> photoSvc.get(p.parcelId()), ph -> {
            if (ph == null) return;
            view.setImage(ParcelPhotoView.decode(ph.data()));
            choose.setText("Đổi ảnh");
            remove.setVisible(Guard.can(Permission.PARCEL_CREATE));
        }, e -> { /* không có ảnh / lỗi tải ảnh không chặn chi tiết */ });
        choose.addActionListener(ev -> {
            byte[] b;
            try { b = ParcelPhotoView.chooseFile(this); } catch (AppException ex) { Dialogs.error(this, ex); return; }
            if (b == null) return;
            choose.setEnabled(false);
            Async.run(() -> photoSvc.save(p.parcelId(), b), ph -> {
                choose.setEnabled(true);
                view.setImage(ParcelPhotoView.decode(ph.data()));
                choose.setText("Đổi ảnh");
                remove.setVisible(true);
                Toaster.success(this, "Đã lưu ảnh bưu phẩm " + p.parcelCode());
            }, ex -> { choose.setEnabled(true); Dialogs.error(this, ex); });
        });
        remove.addActionListener(ev -> {
            if (!Dialogs.confirm(this, "Xóa ảnh bưu phẩm", "Xóa ảnh của " + p.parcelCode() + "?", true, "Xóa", "Hủy")) return;
            Async.runVoid(() -> photoSvc.remove(p.parcelId()), () -> {
                view.setImage(null);
                choose.setText("Thêm ảnh");
                remove.setVisible(false);
            }, ex -> Dialogs.error(this, ex));
        });
        JPanel box = new JPanel();
        box.setOpaque(false);
        box.setLayout(new BoxLayout(box, BoxLayout.Y_AXIS));
        view.setAlignmentX(Component.LEFT_ALIGNMENT);
        box.add(view);
        if (Guard.can(Permission.PARCEL_CREATE)) {
            JPanel btns = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
            btns.setOpaque(false);
            btns.setAlignmentX(Component.LEFT_ALIGNMENT);
            btns.add(choose);
            btns.add(remove);
            box.add(Box.createVerticalStrut(8));
            box.add(btns);
        }
        return box;
    }

    private static void put(JPanel box, JComponent c, int gapBefore) {
        if (gapBefore > 0 && box.getComponentCount() > 0) box.add(Box.createVerticalStrut(gapBefore));
        c.setAlignmentX(Component.LEFT_ALIGNMENT);
        box.add(c);
    }

    private static JComponent sectionTitle(String t) {
        JLabel l = Theme.label(t, Theme.font(13, Font.BOLD), Theme.TEXT);
        l.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.BORDER));
        l.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.BORDER),
                BorderFactory.createEmptyBorder(10, 0, 0, 0)));
        return l;
    }

    private static JComponent kv(String label, String value) {
        JPanel c = new JPanel();
        c.setOpaque(false);
        c.setLayout(new BoxLayout(c, BoxLayout.Y_AXIS));
        JLabel l = Theme.label(label, Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
        JLabel v = new JLabel(Html.wrap(value, 280));
        v.setFont(Theme.FONT_LABEL);
        v.setForeground(Theme.TEXT);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        v.setAlignmentX(Component.LEFT_ALIGNMENT);
        c.add(l);
        c.add(Box.createVerticalStrut(2));
        c.add(v);
        return c;
    }

    private static JComponent handoverEntry(HandoverRecord h) {
        JPanel box = entryBox();
        JPanel line = new JPanel(new BorderLayout(8, 0));
        line.setOpaque(false);
        JPanel bw = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        bw.setOpaque(false);
        bw.add(StatusBadge.of(h.result()));
        line.add(bw, BorderLayout.WEST);
        line.add(Theme.label(fmtFull(h.handedAt()), Theme.FONT_SMALL, Theme.TEXT_SECONDARY), BorderLayout.EAST);
        line.setAlignmentX(Component.LEFT_ALIGNMENT);
        box.add(line);
        StringBuilder sb = new StringBuilder();
        if (h.receiverName() != null) sb.append("Người nhận: ").append(h.receiverName());
        if (h.cardNumber() != null) sb.append(sb.length() > 0 ? " • " : "").append("Thẻ ").append(h.cardNumber());
        if (h.viaAuthorization()) sb.append(" • qua ủy quyền");
        if (h.handedByName() != null) sb.append("\nThực hiện bởi: ").append(h.handedByName());
        if ("REJECTED".equals(h.result()) && h.rejectReason() != null) sb.append("\nLý do từ chối: ").append(h.rejectReason());
        if ("UNDONE".equals(h.result())) {
            sb.append("\nHoàn tác lúc ").append(fmtFull(h.undoneAt())).append(h.undoneByName() == null ? "" : " bởi " + h.undoneByName());
            if (h.undoReason() != null) sb.append(": ").append(h.undoReason());
        }
        if (h.note() != null && !h.note().isBlank()) sb.append("\nGhi chú: ").append(h.note());
        box.add(Box.createVerticalStrut(6));
        JLabel t = new JLabel(Html.wrap(sb.toString(), 250));
        t.setFont(Theme.FONT_BODY);
        t.setForeground(Theme.TEXT);
        t.setAlignmentX(Component.LEFT_ALIGNMENT);
        box.add(t);
        return box;
    }

    private JComponent authorizationEntry(ParcelAuthorization a, ParcelRow parcel) {
        JPanel box = entryBox();
        JPanel line = new JPanel(new BorderLayout(8, 0));
        line.setOpaque(false);
        JPanel bw = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        bw.setOpaque(false);
        bw.add(StatusBadge.of(a.effectiveStatus()));
        line.add(bw, BorderLayout.WEST);
        if ("ACTIVE".equals(a.effectiveStatus()) && Guard.can(Permission.PARCEL_HANDOVER)) {
            JButton revoke = Buttons.text("Thu hồi");
            revoke.addActionListener(e -> revoke(a));
            line.add(revoke, BorderLayout.EAST);
        }
        line.setAlignmentX(Component.LEFT_ALIGNMENT);
        box.add(line);
        box.add(Box.createVerticalStrut(6));
        String s = a.authorizedName() + (a.authorizedResidentId() == null ? " (người ngoài)" : "")
                + "\nHiệu lực đến " + fmtFull(a.validTo())
                + (a.parcelCode() == null ? " • mọi bưu phẩm của chủ" : " • chỉ " + a.parcelCode())
                + (a.note() == null || a.note().isBlank() ? "" : "\n" + a.note());
        JLabel t = new JLabel(Html.wrap(s, 250));
        t.setFont(Theme.FONT_BODY);
        t.setForeground(Theme.TEXT);
        t.setAlignmentX(Component.LEFT_ALIGNMENT);
        box.add(t);
        return box;
    }

    private static JPanel entryBox() {
        JPanel box = new JPanel();
        box.setLayout(new BoxLayout(box, BoxLayout.Y_AXIS));
        box.setBackground(Theme.BG);
        box.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Theme.BORDER),
                BorderFactory.createEmptyBorder(8, 10, 8, 10)));
        return box;
    }

    // ================================================================== thao tác

    private void onReceived(ReceiveResult r) {
        Toaster.success(this, "Đã tiếp nhận " + r.parcel().parcelCode() + ".");
        selectedId = r.parcel().parcelId();
        page = 1;
        reload();
    }

    private void openHandover(ParcelRow p) {
        if (busy) return;
        ParcelHandoverDialog d = new ParcelHandoverDialog(this, svc, p, null, () -> {
            if (selectedId != null && selectedId.equals(p.parcelId())) loadDetail(p.parcelId(), false);
        });
        boolean ok = d.showDialog();
        if (ok) {
            Toaster.success(this, "Đã bàn giao " + p.parcelCode() + " thành công.");
            selectedId = p.parcelId();
            reload();
        } else {
            reload();      // lần thử bị từ chối đã được ghi nhận: làm mới để bảng/lịch sử khớp
        }
    }

    private void openResolve(ParcelRow p) {
        ParcelDialogs.ResolveDialog d = new ParcelDialogs.ResolveDialog(this, svc, p);
        if (d.showDialog()) {
            Toaster.success(this, "Đã gán cư dân cho " + p.parcelCode() + "; bưu phẩm chuyển sang RECEIVED.");
            selectedId = p.parcelId();
            reload();
        }
    }

    private void openAuthorization(ParcelRow p) {
        ParcelDialogs.AuthorizationDialog d = new ParcelDialogs.AuthorizationDialog(this, svc, p);
        if (d.showDialog()) {
            Toaster.success(this, "Đã lưu ủy quyền nhận bưu phẩm.");
            loadDetail(p.parcelId(), false);
        }
    }

    private void revoke(ParcelAuthorization a) {
        if (!Dialogs.confirm(this, "Thu hồi ủy quyền", "Thu hồi ủy quyền của " + a.authorizedName() + "? Người này sẽ không nhận được bưu phẩm nữa.",
                true, "Thu hồi", "Giữ lại")) return;
        Async.runVoid(() -> svc.revokeAuthorization(a.authorizationId()), () -> {
            Toaster.success(this, "Đã thu hồi ủy quyền.");
            if (selectedId != null) loadDetail(selectedId, false);
        }, e -> Dialogs.error(this, e));
    }

    private void openUndo(ParcelRow p) {
        Dialogs.Reason r = Dialogs.reason(this, "Hoàn tác bàn giao", "FR-22 • " + p.parcelCode() + " • cần quyền PARCEL_UNDO",
                "Bưu phẩm sẽ trở lại RECEIVED, lần bàn giao được đánh dấu UNDONE và ghi audit. Phải nêu lý do.",
                "Hoàn tác", true, "Bàn giao nhầm người", "Cư dân trả lại / từ chối nhận", "Ghi nhận sai thao tác", "OTHER");
        if (r == null) return;
        String reason = r.reason() + (r.note() == null || r.note().isBlank() ? "" : ": " + r.note());
        Async.run(() -> svc.undoHandover(p.parcelId(), reason), row -> {
            Toaster.success(this, "Đã hoàn tác bàn giao " + p.parcelCode() + ".");
            selectedId = p.parcelId();
            reload();
        }, (AppException e) -> Dialogs.error(this, e));
    }

    // ================================================================== ảnh chụp / demo (DemoMain: tên#biến-thể)

    /**
     * Dùng cho tools/demo.sh --screens "Parcel#biến-thể": detail | detail-delivered | detail-review | receive | receive-warn |
     * handover | resolve | authorize | undo. Trả về dialog đã prepare() (hoặc null: chỉ đổi trạng thái màn hình).
     */
    public Object shotVariant(String variant) {
        switch (variant) {
            case "detail": selectFirst("RECEIVED"); return null;
            case "detail-delivered": selectFirst("DELIVERED"); return null;
            case "detail-review": selectFirst("NEEDS_REVIEW"); return null;
            case "receive":
                if (receivePanel != null) { tabs.setSelectedIndex(0); receivePanel.fillDemo("VN88213490", "GHN"); }
                return null;
            case "receive-warn":
                if (receivePanel != null) {
                    tabs.setSelectedIndex(0);
                    ParcelRow any = rows.isEmpty() ? null : rows.get(0);
                    if (any != null) receivePanel.showResult(new ReceiveResult(any, List.of(
                            "Mã vận đơn " + any.trackingCode() + " đã từng xuất hiện ở bưu phẩm BP-0209 (DELIVERED).")));
                }
                return null;
            case "handover": {
                ParcelRow p = firstWith("RECEIVED");
                return p == null ? null : new ParcelHandoverDialog(this, svc, p, Boolean.TRUE, null).prepare();
            }
            case "resolve": {
                ParcelRow p = firstWith("NEEDS_REVIEW");
                return p == null ? null : new ParcelDialogs.ResolveDialog(this, svc, p).prepare();
            }
            case "authorize": {
                ParcelRow p = firstWith("RECEIVED");
                return p == null ? null : new ParcelDialogs.AuthorizationDialog(this, svc, p).prepare();
            }
            case "undo": {
                ParcelRow p = firstWith("DELIVERED");
                return Dialogs.reasonDialog(this, "Hoàn tác bàn giao", "FR-22 • " + (p == null ? "BP" : p.parcelCode()) + " • cần quyền PARCEL_UNDO",
                        "Bưu phẩm sẽ trở lại RECEIVED, lần bàn giao được đánh dấu UNDONE và ghi audit. Phải nêu lý do.",
                        "Hoàn tác", true, "Bàn giao nhầm người", "Cư dân trả lại / từ chối nhận", "Ghi nhận sai thao tác", "OTHER").prepare();
            }
            default: return null;
        }
    }

    private ParcelRow firstWith(String status) {
        for (ParcelRow r : rows) if (status.equals(r.status())) return r;
        return null;
    }

    private void selectFirst(String status) {
        for (int i = 0; i < rows.size(); i++) {
            if (status.equals(rows.get(i).status())) {
                int v = table.table().convertRowIndexToView(i);
                table.table().setRowSelectionInterval(v, v);
                return;
            }
        }
    }
}
