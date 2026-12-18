package com.smartresident.ui.screens;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.facility.model.BookingFilter;
import com.smartresident.facility.model.BookingRow;
import com.smartresident.facility.model.CheckInDeniedException;
import com.smartresident.facility.model.CheckInProof;
import com.smartresident.facility.model.FeeQuote;
import com.smartresident.facility.model.FacilityRow;
import com.smartresident.facility.model.UsageRow;
import com.smartresident.facility.service.BookingService;
import com.smartresident.facility.service.UsageService;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.ui.components.Banner;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.DataTable;
import com.smartresident.ui.components.Dialogs;
import com.smartresident.ui.components.Panels;
import com.smartresident.ui.components.StateView;
import com.smartresident.ui.components.Toaster;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;
import com.smartresident.ui.util.Html;
import com.smartresident.wallet.model.Money;

import javax.swing.*;
import java.awt.*;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Tab "Check-in / Check-out" (FR-16, quyền FACILITY_CHECKIN): chọn tiện ích (+ booking nếu có), reader + thẻ ảo, nhập PIN
 * (Dialogs.pin) -> xác thực thẻ (UsageService.authorizeCheckIn: PIN rồi RSA; tiện ích có phí ký giao dịch mang số tiền) ->
 * UsageService.checkIn (có phí: trừ ví cùng transaction). Phí + số dư ví hiện trước khi nhập PIN (quoteCheckIn); không đủ số dư
 * thì khóa nút Check-in (không có override cho tiền). Từ chối (ngoài giờ,
 * không booking...) hiện danh sách vi phạm; nếu {@link CheckInDeniedException#overridable()} và người dùng có FACILITY_OVERRIDE
 * thì có nút Override (lý do bắt buộc, audit do service ghi). Bên phải: danh sách "Đang sử dụng" với nút Check-out.
 */
final class BookingCheckInPanel extends JPanel {
    private static final String WALK_IN = "Không có booking (walk-in / theo giờ hiện tại)";
    static final String[] OVERRIDE_REASONS = {"Cư dân quên thẻ, đã đối chiếu giấy tờ", "Sự kiện / khách được quản lý duyệt",
            "Booking sai giờ, đã xác nhận với cư dân", "OTHER"};

    private final BookingService bookings = new BookingService();
    private final UsageService usage = new UsageService();
    private final boolean canCheckIn = Guard.can(Permission.FACILITY_CHECKIN);
    private final boolean canOverride = Guard.can(Permission.FACILITY_OVERRIDE);
    private final Runnable onUsageChanged;

    private final BookingFacilityCombo facility = new BookingFacilityCombo(null, false);
    private final JComboBox<Object> bookingCombo = new JComboBox<>();
    /** true khi đang nạp lại danh sách booking bằng code: không coi là người dùng đổi lựa chọn (tránh xóa kết quả/trạng thái xác thực vừa có). */
    private boolean fillingBookings;
    private final PaymentReaderPanel reader = new PaymentReaderPanel();
    private final JLabel authLabel = Theme.label("Chưa thực hiện", Theme.FONT_LABEL, Theme.TEXT);
    private final JLabel feeLabel = PaymentUi.hint(" ", 340);
    private FeeQuote quote;
    private int quoteSeq;
    private final JButton checkIn = Buttons.primary("Check-in bằng thẻ", "id-card");
    private final JButton override = Buttons.danger("Override (cần quyền FACILITY_OVERRIDE)", "lock-open");
    private final JPanel resultHolder = new JPanel(new BorderLayout());
    private final JLabel overrideHint = PaymentUi.hint("Override cần quyền riêng (FACILITY_OVERRIDE) và lý do, được ghi audit.", 340);

    private final DataTable usageTable = new DataTable("Cư dân", "Tiện ích", "Vào lúc", "Đã dùng", "Booking", "Thao tác");
    private final StateView usageState;
    private final JLabel usageCount = Theme.label(" ", Theme.FONT_BODY, Theme.TEXT_SECONDARY);
    private List<BookingRow> bookingRows = List.of();
    private int bookingSeq, usageSeq;
    private boolean busy;

    /** Từ chối có thể override đang chờ: tiện ích, booking, bằng chứng xác thực (còn hạn ngắn). */
    private record Pending(UUID facilityId, UUID bookingId, String facilityName, String bookingLabel, CheckInProof proof) {}
    private Pending pending;

    BookingCheckInPanel(Runnable onUsageChanged) {
        super(new GridBagLayout());
        this.onUsageChanged = onUsageChanged == null ? () -> {} : onUsageChanged;
        setOpaque(false);

        // ---- khối trái: check-in bằng thẻ
        JPanel form = new PaymentUi.VPanel();
        form.add(Panels.section("Check-in bằng thẻ"));
        form.add(PaymentUi.fieldLabel("Tiện ích"));
        facility.setAlignmentX(LEFT_ALIGNMENT);
        facility.setMaximumSize(new Dimension(Integer.MAX_VALUE, Theme.CONTROL_HEIGHT));
        form.add(facility);
        form.add(PaymentUi.fieldLabel("Booking"));
        bookingCombo.setAlignmentX(LEFT_ALIGNMENT);
        bookingCombo.setMaximumSize(new Dimension(Integer.MAX_VALUE, Theme.CONTROL_HEIGHT));
        bookingCombo.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean s, boolean f) {
                String t = v instanceof BookingRow ? label((BookingRow) v) : String.valueOf(v);
                return super.getListCellRendererComponent(l, t, i, s, f);
            }
        });
        form.add(bookingCombo);
        form.add(PaymentUi.fieldLabel("Phí & số dư ví"));
        feeLabel.setAlignmentX(LEFT_ALIGNMENT);
        form.add(feeLabel);
        form.add(PaymentUi.fieldLabel("Đầu đọc & thẻ"));
        reader.setAlignmentX(LEFT_ALIGNMENT);
        form.add(reader);
        form.add(PaymentUi.fieldLabel("Xác thực challenge"));
        authLabel.setAlignmentX(LEFT_ALIGNMENT);
        form.add(authLabel);
        form.add(PaymentUi.gap(14));
        checkIn.setAlignmentX(LEFT_ALIGNMENT);
        checkIn.setVisible(canCheckIn);
        form.add(checkIn);
        resultHolder.setOpaque(false);
        resultHolder.setAlignmentX(LEFT_ALIGNMENT);
        form.add(PaymentUi.gap(10));
        form.add(resultHolder);
        override.setAlignmentX(LEFT_ALIGNMENT);
        override.setVisible(false);
        form.add(PaymentUi.gap(8));
        form.add(override);
        overrideHint.setVisible(false);
        form.add(PaymentUi.gap(4));
        form.add(overrideHint);

        JPanel left = Panels.card(new BorderLayout());
        left.add(PaymentUi.scroll(form), BorderLayout.CENTER);

        // ---- khối phải: đang sử dụng
        JPanel right = new JPanel(new BorderLayout(0, 8));
        right.setOpaque(false);
        JPanel head = new JPanel(new BorderLayout());
        head.setOpaque(false);
        head.add(Panels.section("Đang sử dụng"), BorderLayout.WEST);
        JPanel hr = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        hr.setOpaque(false);
        hr.add(usageCount);
        JButton refresh = Buttons.secondary("Làm mới", "rotate");
        refresh.addActionListener(e -> loadUsage());
        hr.add(refresh);
        head.add(hr, BorderLayout.EAST);
        right.add(head, BorderLayout.NORTH);
        usageTable.columnWidths(130, 110, 80, 80, 80, 90);
        usageTable.actionColumn(5, row -> canCheckIn ? new String[]{"Check-out"} : new String[0], (row, label) -> checkOut((UsageRow) row[5]));
        usageTable.setEmptyText("Không có ai đang sử dụng tiện ích");
        usageState = new StateView(usageTable);
        right.add(usageState, BorderLayout.CENTER);

        GridBagConstraints c = new GridBagConstraints();
        c.fill = GridBagConstraints.BOTH;
        c.gridy = 0; c.weighty = 1;
        c.gridx = 0; c.weightx = 0; c.insets = new Insets(0, 0, 0, 16);
        left.setPreferredSize(new Dimension(400, 100));
        add(left, c);
        c.gridx = 1; c.weightx = 1; c.insets = new Insets(0, 0, 0, 0);
        add(right, c);

        checkIn.addActionListener(e -> startCheckIn(null));
        override.addActionListener(e -> startOverride());
        facility.addActionListener(e -> { if (!facility.isUpdating()) { clearResult(); loadBookings(null); } });
        bookingCombo.addActionListener(e -> { if (fillingBookings) return; clearResult(); refreshQuote(); });
        reader.onChange(() -> { /* chỉ để cập nhật chip; nút luôn bật, lỗi thẻ do service báo */ });
    }

    private static String label(BookingRow b) {
        return b.code() + " • " + b.residentName() + " • " + b.timeRange() + (b.status().equals("PENDING") ? " (chờ xác nhận)" : "");
    }

    /** Gọi mỗi khi vào tab: nạp tiện ích, booking hôm nay, danh sách đang sử dụng. */
    void onShow() {
        facility.load(() -> loadBookings(null));
        loadUsage();
    }

    /** Đặt sẵn tiện ích + booking (từ nút "Check-in" ở tab Lịch booking). */
    void prefill(BookingRow b) {
        clearResult();
        facility.load(() -> {
            facility.select(b.facilityId());
            loadBookings(b.bookingId());
        });
        loadUsage();
    }

    private void clearResult() {
        resultHolder.removeAll();
        resultHolder.revalidate();
        resultHolder.repaint();
        override.setVisible(false);
        overrideHint.setVisible(false);
        pending = null;
        authLabel.setText("Chưa thực hiện");
    }

    // ------------------------------------------------------------------ phí & số dư (trước khi nhập PIN)

    /** Báo phí + số dư ví của tiện ích/booking đang chọn; không đủ số dư thì khóa nút Check-in và giải thích. */
    private void refreshQuote() {
        UUID fid = facility.selectedId();
        UUID bid = selectedBookingId();
        final int my = ++quoteSeq;
        if (fid == null) { applyQuote(null, null); return; }
        Async.run(() -> usage.quoteCheckIn(fid, bid, null), (FeeQuote q) -> { if (my == quoteSeq) applyQuote(q, null); },
                err -> { if (my == quoteSeq) applyQuote(null, err.getMessage()); });
    }

    private void applyQuote(FeeQuote q, String error) {
        quote = q;
        boolean blocked = q != null && !q.sufficient();
        if (q == null) {
            feeLabel.setText(Html.wrap(error == null ? "Chọn tiện ích để xem phí." : error, 340));
            feeLabel.setForeground(error == null ? Theme.TEXT_SECONDARY : Theme.DANGER);
        } else if (q.free()) {
            feeLabel.setText(Html.wrap("Miễn phí (không trừ ví).", 340));
            feeLabel.setForeground(Theme.TEXT_SECONDARY);
        } else {
            String text = q.summary() + (blocked ? ". " + q.blockMessage() + " Check-in bị chặn." : "")
                    + (q.bookingId() == null && "PER_HOUR".equals(q.feeUnit()) ? " (không có booking: tính tối thiểu 1 giờ)" : "");
            feeLabel.setText(Html.wrap(text, 340));
            feeLabel.setForeground(blocked ? Theme.DANGER : Theme.TEXT);
        }
        if (!busy) checkIn.setEnabled(!blocked);
    }

    // ------------------------------------------------------------------ booking của tiện ích hôm nay

    private void loadBookings(UUID selectId) {
        UUID fid = facility.selectedId();
        final int my = ++bookingSeq;
        if (fid == null) { fillBookings(List.of(), null); return; }
        Async.run(() -> bookings.search(new BookingFilter(LocalDate.now(), fid, null, null, null), 1, 100).items(), (List<BookingRow> list) -> {
            if (my != bookingSeq) return;
            List<BookingRow> open = new ArrayList<>();
            for (BookingRow r : list) if (!r.checkedIn() && ("CONFIRMED".equals(r.status()) || "PENDING".equals(r.status()))) open.add(r);
            fillBookings(open, selectId);
        }, err -> { if (my == bookingSeq) fillBookings(List.of(), null); });
    }

    private void fillBookings(List<BookingRow> rows, UUID selectId) {
        bookingRows = rows;
        fillingBookings = true;
        try {
            bookingCombo.removeAllItems();
            bookingCombo.addItem(WALK_IN);
            for (BookingRow r : rows) bookingCombo.addItem(r);
            if (selectId != null) for (BookingRow r : rows) if (r.bookingId().equals(selectId)) bookingCombo.setSelectedItem(r);
        } finally {
            fillingBookings = false;
        }
        refreshQuote();
    }

    UUID selectedBookingId() {
        Object o = bookingCombo.getSelectedItem();
        return o instanceof BookingRow ? ((BookingRow) o).bookingId() : null;
    }

    private String selectedBookingLabel() {
        Object o = bookingCombo.getSelectedItem();
        return o instanceof BookingRow ? label((BookingRow) o) : "không có booking";
    }

    // ------------------------------------------------------------------ check-in

    /** Bấm "Check-in": hỏi PIN rồi xác thực + check-in (không override). */
    private void startCheckIn(String overrideReason) {
        FacilityRow f = facility.selectedRow();
        if (f == null) { Dialogs.error(this, "Chưa chọn tiện ích", "Vui lòng chọn tiện ích cần check-in."); return; }
        runCheckIn(new Pending(f.facilityId(), selectedBookingId(), f.name(), selectedBookingLabel(), null), overrideReason);
    }

    private void startOverride() {
        Pending p = pending;
        if (p == null || !canOverride) return;
        Dialogs.Reason r = Dialogs.reason(this, "Override check-in",
                "FACILITY_OVERRIDE • " + p.facilityName() + " • " + p.bookingLabel(),
                "Override cho phép check-in dù vi phạm quy tắc lịch; lý do bắt buộc và được ghi audit (FACILITY_OVERRIDE).",
                "Override & check-in", true, OVERRIDE_REASONS);
        if (r == null) return;
        String reason = r.note().isEmpty() ? r.reason() : r.reason() + ": " + r.note();
        runCheckIn(p, reason);
    }

    /** Luồng thật: PIN (trừ khi còn bằng chứng hợp lệ) -> authorizeCheckIn (có phí: ký số tiền) -> checkIn (trừ ví nếu có phí). */
    private void runCheckIn(Pending p, String overrideReason) {
        if (busy) return;
        CheckInProof reuse = p.proof() != null && p.proof().isValidNow() ? p.proof() : null;
        char[] pin = null;
        if (reuse == null) {
            FeeQuote q = quote;
            String ctx = p.facilityName() + " • " + p.bookingLabel() + (q != null && !q.free() ? " • " + q.summary() : "");
            pin = Dialogs.pin(this, "Xác thực check-in", ctx, -1);
            if (pin == null) return;
        }
        setBusy(true);
        clearResultKeepAuth();
        final char[] fpin = pin;
        record Out(CheckInProof proof, UsageRow row, CheckInDeniedException denied) {}
        Async.run(() -> {
            CheckInProof proof = reuse != null ? reuse : usage.authorizeCheckIn(p.facilityId(), p.bookingId(), fpin);
            try {
                return new Out(proof, usage.checkIn(proof, p.bookingId(), p.facilityId(), overrideReason), null);
            } catch (CheckInDeniedException e) {
                return new Out(proof, null, e);
            }
        }, (Out out) -> {
            setBusy(false);
            java.time.LocalTime until = java.time.LocalTime.ofInstant(out.proof().validUntil(), ZoneId.systemDefault()).withNano(0);
            authLabel.setText((out.proof().signed() != null ? "Đã ký giao dịch phí • hết hạn " : "CARD_AUTHENTICATED • hết hạn ") + until);
            if (out.row() != null) onSuccess(out.row());
            else onDenied(new Pending(p.facilityId(), p.bookingId(), p.facilityName(), p.bookingLabel(), out.proof()), out.denied());
        }, (AppException err) -> {
            setBusy(false);
            authLabel.setText("Thất bại (" + err.code() + ")");
            showBanner(Theme.Tone.DANGER, err.getMessage() + " (Mã tham chiếu: " + err.correlationId() + ")");
            if (err.code() == ErrorCode.INSUFFICIENT_BALANCE) refreshQuote();
            Dialogs.error(this, err);
        });
    }

    private void clearResultKeepAuth() {
        resultHolder.removeAll();
        override.setVisible(false);
        overrideHint.setVisible(false);
    }

    private void onSuccess(UsageRow u) {
        pending = null;
        String msg = "Check-in thành công: " + u.residentName() + " (" + u.residentCode() + ") • " + u.facilityName()
                + " • vào lúc " + PaymentUi.hm(u.checkIn()) + (u.bookingCode() == null ? " • walk-in" : " • " + u.bookingCode())
                + (u.override() ? " • OVERRIDE: " + u.overrideReason() : "")
                + (u.charged() ? " • Đã trừ phí " + Money.format(u.feeCharged()) + " (" + u.walletTxCode() + ")" : "");
        showBanner(Theme.Tone.SUCCESS, msg);
        Toaster.success(this, "Đã check-in " + u.residentName() + " tại " + u.facilityName());
        loadBookings(null);
        loadUsage();
        onUsageChanged.run();
    }

    private void onDenied(Pending p, CheckInDeniedException e) {
        pending = e.overridable() ? p : null;
        StringBuilder sb = new StringBuilder("Từ chối check-in");
        for (String v : e.violations()) sb.append("\n• ").append(v);
        if (e.violations().isEmpty()) sb.append(": ").append(e.getMessage());
        showBanner(Theme.Tone.DANGER, sb.toString());
        override.setVisible(e.overridable() && canOverride);
        overrideHint.setVisible(e.overridable() && !canOverride);
        if (e.overridable() && !canOverride) overrideHint.setText("<html><body style='width:340px'>Cần tài khoản có quyền FACILITY_OVERRIDE (Admin/Manager) để cho phép ngoại lệ.</body></html>");
        revalidate();
        repaint();
    }

    private void showBanner(Theme.Tone tone, String text) {
        resultHolder.removeAll();
        Banner b = new Banner(tone, text, 330);
        resultHolder.add(b, BorderLayout.CENTER);
        resultHolder.revalidate();
        resultHolder.repaint();
    }

    private void setBusy(boolean b) {
        busy = b;
        checkIn.setEnabled(!b && (quote == null || quote.sufficient()));
        override.setEnabled(!b);
        if (b) Buttons.busy(checkIn, true, "Đang xác thực…"); else Buttons.busy(checkIn, false, null);
    }

    // ------------------------------------------------------------------ đang sử dụng / check-out

    void loadUsage() {
        final int my = ++usageSeq;
        usageState.showLoading("Đang tải danh sách đang sử dụng…");
        Async.run(() -> usage.currentUsage(null), (List<UsageRow> list) -> {
            if (my != usageSeq) return;
            List<Object[]> rows = new ArrayList<>();
            for (UsageRow u : list) {
                rows.add(new Object[]{u.residentName(), u.facilityName(), PaymentUi.hm(u.checkIn()), PaymentUi.duration(u.minutes()),
                        u.bookingCode() == null ? "Walk-in" : u.bookingCode(), u});
            }
            usageTable.setRows(rows);
            usageCount.setText(list.size() + " lượt");
            usageState.showContent();
        }, err -> { if (my == usageSeq) usageState.showError(err, this::loadUsage); });
    }

    private void checkOut(UsageRow u) {
        if (!Dialogs.confirm(this, "Check-out", "Check-out " + u.residentName() + " khỏi " + u.facilityName() + " (vào lúc " + PaymentUi.hm(u.checkIn()) + ")?",
                false, "Check-out", "Hủy")) return;
        Async.run(this, () -> usage.checkOut(u.usageId()), r -> {
            Toaster.success(this, "Đã check-out " + u.residentName() + " (" + PaymentUi.duration(r.minutes()) + ")");
            loadUsage();
            loadBookings(null);
            onUsageChanged.run();
        });
    }

    // ------------------------------------------------------------------ kiểm thử

    /** Cho kiểm thử/ảnh chụp: chọn tiện ích theo mã. */
    void selectFacilityByCode(String code) {
        for (FacilityRow r : facility.rows()) if (r.code().equals(code)) facility.select(r.facilityId());
    }

    /** Cho kiểm thử: chạy check-in với PIN cho trước (không hiện hộp PIN). */
    void testCheckIn(UUID facilityId, UUID bookingId, char[] pin, String overrideReason, java.util.function.Consumer<String> done) {
        record Out(UsageRow row, CheckInDeniedException denied) {}
        Async.run(() -> {
            CheckInProof proof = usage.authorizeCheckIn(facilityId, bookingId, pin);
            try { return new Out(usage.checkIn(proof, bookingId, facilityId, overrideReason), null); }
            catch (CheckInDeniedException e) { return new Out(null, e); }
        }, out -> done.accept(out.row() != null ? "OK " + out.row().residentName() + (out.row().override() ? " OVERRIDE" : "")
                : "DENIED overridable=" + out.denied().overridable() + " " + out.denied().violations()),
                err -> done.accept("ERROR " + err.code() + " " + err.getMessage()));
    }
}
