package com.smartresident.ui.screens;

import com.smartresident.facility.model.BookingDetail;
import com.smartresident.facility.model.BookingRow;
import com.smartresident.facility.model.UsageRow;
import com.smartresident.facility.service.BookingService;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.ui.components.Banner;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.Panels;
import com.smartresident.ui.components.StateView;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;

import javax.swing.*;
import java.awt.*;
import java.util.function.Consumer;

/**
 * Panel chi tiết booking (UI-08, bên phải bảng): thông tin booking + thẻ cư dân + lượt sử dụng, và các thao tác
 * Xác nhận / Hủy (BOOKING_MANAGE) / Check-in bằng thẻ (FACILITY_CHECKIN) — nút ẩn nếu thiếu quyền hoặc sai trạng thái.
 */
final class BookingDetailPanel extends JPanel {
    interface Actions {
        void confirm(BookingRow row);
        void cancel(BookingRow row);
        void checkIn(BookingRow row);
    }

    private final BookingService svc;
    private final Actions actions;
    private final JPanel content = new PaymentUi.VPanel();
    private final StateView state;
    private int seq;
    private BookingRow shown;

    BookingDetailPanel(BookingService svc, Actions actions) {
        super(new BorderLayout());
        this.svc = svc;
        this.actions = actions;
        setOpaque(false);
        JPanel card = Panels.card(new BorderLayout());
        card.add(PaymentUi.scroll(content), BorderLayout.CENTER);
        state = new StateView(card);
        state.showEmpty("calendar-check", "Chọn một booking để xem chi tiết", null, null);
        add(state, BorderLayout.CENTER);
        setPreferredSize(new Dimension(340, 100));
    }

    BookingRow shown() { return shown; }

    void clear() {
        seq++;
        shown = null;
        state.showEmpty("calendar-check", "Chọn một booking để xem chi tiết", null, null);
    }

    void show(BookingRow row) {
        if (row == null) { clear(); return; }
        final int my = ++seq;
        shown = row;
        state.showLoading("Đang tải chi tiết…");
        Async.run(() -> svc.detail(row.bookingId()), (BookingDetail d) -> {
            if (my != seq) return;
            render(d);
            state.showContent();
        }, err -> {
            if (my != seq) return;
            state.showError(err, () -> show(row));
        });
    }

    private void render(BookingDetail d) {
        BookingRow r = d.row();
        shown = r;
        content.removeAll();
        JPanel head = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        head.setOpaque(false);
        head.setAlignmentX(LEFT_ALIGNMENT);
        head.add(Theme.label("Booking " + r.code(), Theme.font(16, Font.BOLD), Theme.TEXT));
        head.add(PaymentUi.badge(r.status()));
        content.add(head);

        content.add(PaymentUi.fieldLabel("Cư dân"));
        content.add(PaymentUi.fieldValue(r.residentName() + " (" + r.residentCode() + ")", 290));
        content.add(PaymentUi.fieldLabel("Tiện ích"));
        content.add(PaymentUi.fieldValue(r.facilityName() + " (" + r.facilityCode() + ")", 290));
        content.add(PaymentUi.fieldLabel("Thời gian"));
        content.add(PaymentUi.fieldValue(PaymentUi.date(r.date()) + "  " + r.timeRange() + " • " + r.peopleCount() + " người", 290));
        content.add(PaymentUi.fieldLabel("Thẻ của cư dân"));
        content.add(PaymentUi.fieldValue(d.cardNumber() == null ? "Chưa có thẻ" : d.cardNumber() + " • " + d.cardStatus(), 290));
        if (!PaymentUi.blank(d.note())) {
            content.add(PaymentUi.fieldLabel("Ghi chú"));
            content.add(PaymentUi.fieldValue(d.note(), 290));
        }
        content.add(PaymentUi.fieldLabel("Tạo bởi"));
        content.add(PaymentUi.fieldValue(PaymentUi.orDash(d.createdBy()) + " • " + PaymentUi.dateTimeFull(d.createdAt()), 290));
        if ("CANCELLED".equals(r.status()) || !PaymentUi.blank(d.cancelReason())) {
            content.add(PaymentUi.gap(8));
            Banner b = new Banner(Theme.Tone.DANGER, "Đã hủy: " + PaymentUi.orDash(d.cancelReason())
                    + (d.cancelledBy() == null ? "" : " (bởi " + d.cancelledBy() + ")"), 280);
            b.setAlignmentX(LEFT_ALIGNMENT);
            content.add(b);
        }
        UsageRow u = d.usage();
        if (u != null) {
            content.add(PaymentUi.fieldLabel("Sử dụng"));
            content.add(PaymentUi.fieldValue("Vào " + PaymentUi.dateTimeFull(u.checkIn())
                    + (u.checkOut() == null ? " • đang sử dụng" : " • ra " + PaymentUi.hm(u.checkOut())) + (u.override() ? " • OVERRIDE" : ""), 290));
        }

        JPanel btns = new JPanel(new GridLayout(0, 1, 0, 8));
        btns.setOpaque(false);
        btns.setAlignmentX(LEFT_ALIGNMENT);
        boolean open = ("PENDING".equals(r.status()) || "CONFIRMED".equals(r.status())) && !r.checkedIn() && u == null;
        if (open && Guard.can(Permission.FACILITY_CHECKIN)) btns.add(button(Buttons.primary("Check-in bằng thẻ", "id-card"), actions::checkIn, r));
        if ("PENDING".equals(r.status()) && Guard.can(Permission.BOOKING_MANAGE)) btns.add(button(Buttons.secondary("Xác nhận", "circle-check"), actions::confirm, r));
        if (open && Guard.can(Permission.BOOKING_MANAGE)) btns.add(button(Buttons.danger("Hủy booking", "ban"), actions::cancel, r));
        if (btns.getComponentCount() > 0) {
            content.add(PaymentUi.gap(14));
            content.add(btns);
        }
        content.revalidate();
        content.repaint();
    }

    private static JButton button(JButton b, Consumer<BookingRow> c, BookingRow r) {
        b.addActionListener(e -> c.accept(r));
        return b;
    }
}
