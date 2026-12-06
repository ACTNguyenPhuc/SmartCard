package com.smartresident.ui.screens;

import com.smartresident.db.Page;
import com.smartresident.facility.model.BookingFilter;
import com.smartresident.facility.model.BookingRow;
import com.smartresident.facility.service.BookingService;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.DataTable;
import com.smartresident.ui.components.Dialogs;
import com.smartresident.ui.components.PaginationBar;
import com.smartresident.ui.components.StateView;
import com.smartresident.ui.components.Toaster;
import com.smartresident.ui.shell.ScreenPanel;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;

import javax.swing.*;
import java.awt.*;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * UI-08 Booking / Check-in (FR-15, FR-16). Ba tab: Lịch booking (lọc ngày / tiện ích / trạng thái / cư dân, bảng + phân trang,
 * panel chi tiết, tạo / xác nhận / hủy), Check-in / Check-out (bằng thẻ, override có lý do, đang sử dụng), Nhật ký sử dụng.
 * Quyền xem: FACILITY_VIEW; tạo/xác nhận/hủy: BOOKING_MANAGE; check-in/out: FACILITY_CHECKIN; override: FACILITY_OVERRIDE.
 */
public class BookingScreen extends ScreenPanel {
    private static final int PAGE_SIZE = 8;
    private static final String[] STATUSES = {"Tất cả", "PENDING", "CONFIRMED", "COMPLETED", "CANCELLED", "NO_SHOW"};

    private final BookingService svc = new BookingService();
    private final boolean canManage = Guard.can(Permission.BOOKING_MANAGE);
    private final boolean canCheckIn = Guard.can(Permission.FACILITY_CHECKIN);

    private final JTabbedPane tabs = new JTabbedPane();
    private final PaymentUi.DateField dateField = new PaymentUi.DateField();
    private final BookingFacilityCombo facility = new BookingFacilityCombo("Tất cả tiện ích", false);
    private final JComboBox<String> status = new JComboBox<>(STATUSES);
    private final JTextField resident = new JTextField();
    private final DataTable table = new DataTable("Mã", "Cư dân", "Tiện ích", "Ngày", "Giờ", "SL", "Trạng thái", "Thao tác");
    private final PaginationBar pager = new PaginationBar().unit("booking");
    private final StateView state;
    private final BookingDetailPanel detail;
    private final BookingCheckInPanel checkIn;
    private final BookingUsagePanel usagePanel = new BookingUsagePanel();
    private final javax.swing.Timer debounce;
    private int seq;
    private UUID selectedId;

    public BookingScreen() {
        setLayout(new BorderLayout());
        checkIn = new BookingCheckInPanel(() -> reload(pager.page()));
        detail = new BookingDetailPanel(svc, new BookingDetailPanel.Actions() {
            @Override public void confirm(BookingRow row) { confirmBooking(row); }
            @Override public void cancel(BookingRow row) { cancelBooking(row); }
            @Override public void checkIn(BookingRow row) { toCheckIn(row); }
        });

        // ---- tab 1: lịch booking
        JPanel filters = new JPanel(new BorderLayout());
        filters.setOpaque(false);
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 16, 0));
        left.setOpaque(false);
        dateField.setPreferredSize(new Dimension(160, Theme.CONTROL_HEIGHT));
        facility.setPreferredSize(new Dimension(240, Theme.CONTROL_HEIGHT));
        status.setPreferredSize(new Dimension(150, Theme.CONTROL_HEIGHT));
        resident.putClientProperty("JTextField.placeholderText", "Mã BK, mã/tên cư dân…");
        resident.putClientProperty("JTextField.showClearButton", true);
        resident.setPreferredSize(new Dimension(190, Theme.CONTROL_HEIGHT));
        left.add(PaymentUi.labeled("Ngày", dateField));
        left.add(PaymentUi.labeled("Tiện ích", facility));
        left.add(PaymentUi.labeled("Trạng thái", status));
        left.add(PaymentUi.labeled("Cư dân", resident));
        filters.add(left, BorderLayout.WEST);
        if (canManage) {
            JButton create = Buttons.primary("Tạo booking", "plus");
            create.addActionListener(e -> openCreate());
            JPanel rr = new JPanel(new BorderLayout());
            rr.setOpaque(false);
            rr.add(create, BorderLayout.SOUTH);
            filters.add(rr, BorderLayout.EAST);
        }

        table.columnWidths(70, 130, 110, 55, 95, 35, 95, 120);
        table.actionColumn(7, row -> actionLabels((BookingRow) row[7]), (row, label) -> onAction((BookingRow) row[7], label));
        table.setEmptyText("Không có booking");
        table.onSelect(row -> {
            if (row == null) return;
            BookingRow br = (BookingRow) row[7];
            if (br.bookingId().equals(selectedId)) return;
            selectedId = br.bookingId();
            detail.show(br);
        });
        JPanel tableCol = new JPanel(new BorderLayout(0, 8));
        tableCol.setOpaque(false);
        tableCol.add(table, BorderLayout.CENTER);
        pager.onPage(this::reload);
        tableCol.add(pager, BorderLayout.SOUTH);
        state = new StateView(tableCol);

        JPanel bookingTab = new JPanel(new BorderLayout(16, 16));
        bookingTab.setOpaque(false);
        bookingTab.setBorder(BorderFactory.createEmptyBorder(16, 0, 0, 0));
        bookingTab.add(filters, BorderLayout.NORTH);
        bookingTab.add(state, BorderLayout.CENTER);
        bookingTab.add(detail, BorderLayout.EAST);

        tabs.addTab("Lịch booking", bookingTab);
        if (canCheckIn) {
            JPanel ci = new JPanel(new BorderLayout());
            ci.setOpaque(false);
            ci.setBorder(BorderFactory.createEmptyBorder(16, 0, 0, 0));
            ci.add(checkIn, BorderLayout.CENTER);
            tabs.addTab("Check-in / Check-out", ci);
        }
        JPanel us = new JPanel(new BorderLayout());
        us.setOpaque(false);
        us.setBorder(BorderFactory.createEmptyBorder(16, 0, 0, 0));
        us.add(usagePanel, BorderLayout.CENTER);
        tabs.addTab("Nhật ký sử dụng", us);
        add(tabs, BorderLayout.CENTER);

        debounce = new javax.swing.Timer(300, e -> reload(1));
        debounce.setRepeats(false);
        dateField.setValue(LocalDate.now());
        dateField.onCommit(() -> reload(1));
        facility.addActionListener(e -> { if (!facility.isUpdating()) reload(1); });
        status.addActionListener(e -> reload(1));
        resident.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { debounce.restart(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { debounce.restart(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { debounce.restart(); }
        });
        tabs.addChangeListener(e -> {
            Component c = tabs.getSelectedComponent();
            String t = tabs.getTitleAt(tabs.getSelectedIndex());
            if ("Check-in / Check-out".equals(t) && c != null) checkIn.onShow();
            else if ("Nhật ký sử dụng".equals(t)) usagePanel.onShow();
        });
    }

    @Override public String title() { return "Booking / Check-in"; }

    @Override public void onShow() {
        facility.load(() -> reload(pager.page()));
        detail.clear();
        selectedId = null;
    }

    // ------------------------------------------------------------------ danh sách

    private BookingFilter filter() {
        String st = status.getSelectedIndex() <= 0 ? null : (String) status.getSelectedItem();
        String kw = resident.getText().trim();
        return new BookingFilter(dateField.value(), facility.selectedId(), st, null, kw.isEmpty() ? null : kw);
    }

    private void reload(int page) {
        if (!dateField.isValidInput()) {
            state.showError("Ngày lọc không hợp lệ (định dạng dd/mm/yyyy).", null, null);
            return;
        }
        final int my = ++seq;
        state.showLoading("Đang tải lịch booking…");
        final BookingFilter f = filter();
        Async.run(() -> svc.search(f, page, PAGE_SIZE), (Page<BookingRow> p) -> {
            if (my != seq) return;
            List<Object[]> rows = new ArrayList<>();
            for (BookingRow r : p.items()) {
                rows.add(new Object[]{r.code(), r.residentName(), r.facilityName(), String.format("%02d/%02d", r.date().getDayOfMonth(), r.date().getMonthValue()),
                        r.timeRange(), String.valueOf(r.peopleCount()), r.status(), r});
            }
            pager.update(p.page(), p.pageSize(), p.total());
            if (p.total() == 0) {
                detail.clear();
                selectedId = null;
                boolean filtered = f.date() != null || f.facilityId() != null || f.status() != null || f.keyword() != null;
                state.showEmpty("calendar-check", filtered ? "Không có booking phù hợp bộ lọc" + (f.date() != null ? " (ngày " + PaymentUi.date(f.date()) + ")" : "") + "."
                        : "Chưa có booking nào.", canManage ? "Tạo booking" : null, canManage ? this::openCreate : null);
                return;
            }
            PaymentUi.setRows(table, rows, 6);
            state.showContent();
            restoreSelection(p.items());
        }, err -> { if (my == seq) state.showError(err, () -> reload(page)); });
    }

    private void restoreSelection(List<BookingRow> items) {
        BookingRow keep = null;
        for (BookingRow r : items) if (r.bookingId().equals(selectedId)) keep = r;
        if (keep == null) {
            detail.clear();
            selectedId = null;
            return;
        }
        final BookingRow k = keep;
        selectedId = null;
        for (int i = 0; i < table.rowCount(); i++) {
            if (((BookingRow) table.rowAt(i)[7]).bookingId().equals(k.bookingId())) {
                int v = table.table().convertRowIndexToView(i);
                table.table().setRowSelectionInterval(v, v);
                return;
            }
        }
    }

    // ------------------------------------------------------------------ thao tác

    private String[] actionLabels(BookingRow r) {
        List<String> l = new ArrayList<>();
        boolean open = !r.checkedIn();
        if ("PENDING".equals(r.status()) && canManage) l.add("Xác nhận");
        if (("CONFIRMED".equals(r.status()) || "PENDING".equals(r.status())) && open && canCheckIn && "CONFIRMED".equals(r.status())) l.add("Check-in");
        if (("CONFIRMED".equals(r.status()) || "PENDING".equals(r.status())) && open && canManage) l.add("Hủy");
        if (l.isEmpty()) l.add("—");
        return l.toArray(new String[0]);
    }

    private void onAction(BookingRow r, String label) {
        switch (label) {
            case "Xác nhận" -> confirmBooking(r);
            case "Check-in" -> toCheckIn(r);
            case "Hủy" -> cancelBooking(r);
            default -> { }
        }
    }

    private void confirmBooking(BookingRow r) {
        if (!Dialogs.confirm(this, "Xác nhận booking", "Xác nhận booking " + r.code() + " (" + r.facilityName() + " " + r.timeRange() + ") của " + r.residentName() + "?",
                false, "Xác nhận", "Hủy")) return;
        Async.run(this, () -> svc.confirm(r.bookingId()), nr -> {
            Toaster.success(this, "Đã xác nhận booking " + r.code());
            selectedId = r.bookingId();
            reload(pager.page());
        });
    }

    private static final String[] CANCEL_REASONS = {"Cư dân yêu cầu hủy", "Tiện ích không khả dụng / bảo trì", "Đặt trùng lịch", "OTHER"};

    private void cancelBooking(BookingRow r) {
        Dialogs.Reason reason = Dialogs.reason(this, "Hủy booking " + r.code(),
                r.facilityName() + " " + r.timeRange() + " • " + r.residentName(),
                "Chỗ sẽ được giải phóng ngay. Thao tác được ghi audit.", "Hủy booking", true, CANCEL_REASONS);
        if (reason == null) return;
        String text = reason.note().isEmpty() ? reason.reason() : reason.reason() + ": " + reason.note();
        Async.run(this, () -> svc.cancel(r.bookingId(), text), nr -> {
            Toaster.success(this, "Đã hủy booking " + r.code());
            selectedId = r.bookingId();
            reload(pager.page());
        });
    }

    private void toCheckIn(BookingRow r) {
        int idx = -1;
        for (int i = 0; i < tabs.getTabCount(); i++) if ("Check-in / Check-out".equals(tabs.getTitleAt(i))) idx = i;
        if (idx < 0) return;
        tabs.setSelectedIndex(idx);
        checkIn.prefill(r);
    }

    private void openCreate() {
        if (!canManage) return;
        final LocalDate d = dateField.value();
        final UUID fid = facility.selectedId();
        Async.run(this, svc::requiresCardAuth, req -> {
            BookingCreateDialog dlg = new BookingCreateDialog(this, svc, req, fid, d);
            if (dlg.showDialog() && dlg.result() != null) {
                BookingRow nr = dlg.result();
                Toaster.success(this, "Đã tạo booking " + nr.code() + " (" + nr.status() + ")");
                dateField.setValue(nr.date());
                selectedId = nr.bookingId();
                reload(1);
            }
        });
    }

    // ------------------------------------------------------------------ kiểm thử / ảnh chụp

    /** Biến thể chụp ảnh: "checkin", "usage", "create-dialog", "cancel" (chọn hàng hủy), "all-days". */
    public Object shotVariant(String variant) {
        switch (variant) {
            case "checkin": tabs.setSelectedIndex(1); return null;
            case "usage": tabs.setSelectedIndex(tabs.getTabCount() - 1); return null;
            case "create-dialog": {
                BookingCreateDialog d = new BookingCreateDialog(this, svc, false, null, LocalDate.now());
                return d.prepare();
            }
            case "create-dialog-auth": {
                BookingCreateDialog d = new BookingCreateDialog(this, svc, true, null, LocalDate.now());
                return d.prepare();
            }
            case "all-days": dateField.setValue(null); reload(1); return null;
            case "select-first": {
                if (table.rowCount() > 0) table.table().setRowSelectionInterval(0, 0);
                return null;
            }
            default: return null;
        }
    }

    BookingCheckInPanel checkInPanel() { return checkIn; }
}
