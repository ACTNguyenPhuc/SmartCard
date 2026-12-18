package com.smartresident.ui.screens;

import com.smartresident.db.Page;
import com.smartresident.facility.model.UsageFilter;
import com.smartresident.facility.model.UsageRow;
import com.smartresident.facility.service.UsageService;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.DataTable;
import com.smartresident.ui.components.PaginationBar;
import com.smartresident.ui.components.StateView;
import com.smartresident.ui.util.Async;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/** Tab "Nhật ký sử dụng" (FR-16): lịch sử check-in/check-out, lọc theo tiện ích, khoảng ngày, đang mở, override. */
final class BookingUsagePanel extends JPanel {
    private static final int PAGE_SIZE = 8;

    private final UsageService svc = new UsageService();
    private final BookingFacilityCombo facility = new BookingFacilityCombo("Tất cả tiện ích", false);
    private final PaymentUi.DateField from = new PaymentUi.DateField();
    private final PaymentUi.DateField to = new PaymentUi.DateField();
    private final JCheckBox openOnly = new JCheckBox("Chỉ đang sử dụng");
    private final JCheckBox overrideOnly = new JCheckBox("Chỉ override");
    private final DataTable table = new DataTable("Cư dân", "Tiện ích", "Booking", "Vào lúc", "Ra lúc", "Thời lượng", "Override", "Thẻ", "Phí");
    private final PaginationBar pager = new PaginationBar().unit("lượt");
    private final StateView state;
    private int seq;

    BookingUsagePanel() {
        super(new BorderLayout(0, 16));
        setOpaque(false);
        JPanel filters = new JPanel(new FlowLayout(FlowLayout.LEFT, 16, 0));
        filters.setOpaque(false);
        facility.setPreferredSize(new Dimension(240, 36));
        filters.add(PaymentUi.labeled("Tiện ích", facility));
        filters.add(PaymentUi.labeled("Từ ngày", from));
        filters.add(PaymentUi.labeled("Đến ngày", to));
        JPanel checks = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 0));
        checks.setOpaque(false);
        openOnly.setOpaque(false);
        overrideOnly.setOpaque(false);
        checks.add(openOnly);
        checks.add(overrideOnly);
        JPanel checkWrap = new JPanel(new BorderLayout());
        checkWrap.setOpaque(false);
        checkWrap.add(checks, BorderLayout.SOUTH);
        filters.add(checkWrap);
        JPanel north = new JPanel(new BorderLayout());
        north.setOpaque(false);
        north.add(filters, BorderLayout.WEST);
        JButton refresh = Buttons.secondary("Làm mới", "rotate");
        refresh.addActionListener(e -> reload(1));
        JPanel rr = new JPanel(new BorderLayout());
        rr.setOpaque(false);
        rr.add(refresh, BorderLayout.SOUTH);
        north.add(rr, BorderLayout.EAST);
        add(north, BorderLayout.NORTH);

        table.columnWidths(130, 110, 80, 90, 90, 90, 90, 100, 100);
        table.setEmptyText("Không có lượt sử dụng");
        JPanel center = new JPanel(new BorderLayout(0, 8));
        center.setOpaque(false);
        center.add(table, BorderLayout.CENTER);
        pager.onPage(this::reload);
        center.add(pager, BorderLayout.SOUTH);
        state = new StateView(center);
        add(state, BorderLayout.CENTER);

        facility.addActionListener(e -> { if (!facility.isUpdating()) reload(1); });
        from.onCommit(() -> reload(1));
        to.onCommit(() -> reload(1));
        openOnly.addActionListener(e -> reload(1));
        overrideOnly.addActionListener(e -> reload(1));
    }

    void onShow() {
        facility.load(() -> reload(pager.page()));
    }

    private void reload(int page) {
        final int my = ++seq;
        state.showLoading("Đang tải nhật ký sử dụng…");
        UsageFilter f = new UsageFilter(facility.selectedId(), null, from.value(), to.value(), openOnly.isSelected(), overrideOnly.isSelected());
        Async.run(() -> svc.history(f, page, PAGE_SIZE), (Page<UsageRow> p) -> {
            if (my != seq) return;
            List<Object[]> rows = new ArrayList<>();
            for (UsageRow u : p.items()) {
                rows.add(new Object[]{u.residentName(), u.facilityName(), u.bookingCode() == null ? "Walk-in" : u.bookingCode(),
                        PaymentUi.dateTime(u.checkIn()), u.checkOut() == null ? "Đang dùng" : PaymentUi.dateTime(u.checkOut()),
                        PaymentUi.duration(u.minutes()), u.override() ? "OVERRIDE" : "—", PaymentUi.orDash(u.cardNumber()),
                        u.charged() ? com.smartresident.wallet.model.Money.format(u.feeCharged()) : "—"});
            }
            pager.update(p.page(), p.pageSize(), p.total());
            if (p.total() == 0) { state.showEmpty("clock-rotate-left", "Không có lượt sử dụng phù hợp bộ lọc.", null, null); return; }
            PaymentUi.setRows(table, rows, 6);
            state.showContent();
        }, err -> { if (my == seq) state.showError(err, () -> reload(page)); });
    }
}
