package com.smartresident.ui.screens;

import com.smartresident.cardauth.CardAuthFlow;
import com.smartresident.cardauth.CardAuthResult;
import com.smartresident.crypto.Operation;
import com.smartresident.error.AppException;
import com.smartresident.facility.model.BookingInput;
import com.smartresident.facility.model.BookingRow;
import com.smartresident.facility.model.FacilityRow;
import com.smartresident.facility.model.SlotAvailability;
import com.smartresident.facility.service.BookingService;
import com.smartresident.resident.model.ResidentLookup;
import com.smartresident.ui.components.Banner;
import com.smartresident.ui.components.DataTable;
import com.smartresident.ui.components.FormDialog;
import com.smartresident.ui.components.FormField;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;

import javax.swing.*;
import java.awt.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * Tạo booking (FR-15, quyền BOOKING_MANAGE): chọn cư dân (tra cứu), tiện ích, ngày, giờ (kèm lịch trống từ
 * {@link BookingService#availability}) và số người. Khi cấu hình {@code booking.requires_pin} bật, dialog có bước xác thực thẻ
 * (đưa thẻ cư dân vào đầu đọc + nhập PIN: PIN mở khóa riêng RSA trên thẻ, rồi thẻ ký challenge RSA-PSS) rồi truyền {@link CardAuthResult} cho service.
 */
final class BookingCreateDialog extends FormDialog {
    private final BookingService svc;
    private final boolean requiresAuth;
    private final UUID presetFacility;
    private final LocalDate presetDate;
    private BookingRow result;

    private BookingResidentPicker picker;
    private BookingFacilityCombo facility;
    private PaymentUi.DateField dateField;
    private JComboBox<String> start, end;
    private JTextField people, note;
    private JPasswordField pin;
    private FormField fResident, fFacility, fDate, fStart, fEnd, fPeople, fPin;
    private DataTable avail;
    private JLabel availHint;
    private int availSeq;
    private FacilityRow lastFacility;

    BookingCreateDialog(Component parent, BookingService svc, boolean requiresAuth, UUID presetFacility, LocalDate presetDate) {
        super(parent, "Tạo booking", "FR-15 • Đặt lịch tiện ích cho cư dân" + (requiresAuth ? " • Yêu cầu xác thực thẻ (PIN + RSA)" : ""));
        this.svc = svc;
        this.requiresAuth = requiresAuth;
        this.presetFacility = presetFacility;
        this.presetDate = presetDate;
        setBodyWidth(800);
        setOkText("Tạo booking");
    }

    BookingRow result() { return result; }

    @Override protected JComponent createBody() {
        picker = new BookingResidentPicker();
        facility = new BookingFacilityCombo(null, true);
        dateField = new PaymentUi.DateField();
        dateField.setValue(presetDate == null || presetDate.isBefore(LocalDate.now()) ? LocalDate.now() : presetDate);
        start = PaymentUi.timeCombo(LocalTime.of(0, 0), LocalTime.of(23, 30), 30);
        end = PaymentUi.timeCombo(LocalTime.of(0, 30), LocalTime.of(23, 59), 30);
        people = new JTextField("1");
        note = new JTextField();
        note.putClientProperty("JTextField.placeholderText", "Ghi chú (không bắt buộc)");

        fResident = new FormField("Cư dân", picker).setRequired(true);
        fFacility = new FormField("Tiện ích", facility).setRequired(true);
        fDate = new FormField("Ngày", dateField).setRequired(true);
        fStart = new FormField("Giờ bắt đầu", start).setRequired(true);
        fEnd = new FormField("Giờ kết thúc", end).setRequired(true);
        fPeople = new FormField("Số người", people).setRequired(true);
        FormField fNote = new FormField("Ghi chú", note);
        picker.setMaximumSize(new Dimension(Integer.MAX_VALUE, 100));
        fResident.component().setMaximumSize(new Dimension(Integer.MAX_VALUE, 100));

        JPanel left = new JPanel(new GridBagLayout());
        left.setOpaque(false);
        GridBagConstraints c = new GridBagConstraints();
        c.fill = GridBagConstraints.HORIZONTAL;
        c.weightx = 1;
        c.gridx = 0; c.gridy = 0; c.gridwidth = 2; c.insets = new Insets(0, 0, 8, 0);
        left.add(fResident, c);
        c.gridy = 1; left.add(fFacility, c);
        c.gridy = 2; c.gridwidth = 1; c.insets = new Insets(0, 0, 8, 12);
        left.add(fDate, c);
        c.gridx = 1; c.insets = new Insets(0, 0, 8, 0);
        left.add(fPeople, c);
        c.gridx = 0; c.gridy = 3; c.insets = new Insets(0, 0, 8, 12);
        left.add(fStart, c);
        c.gridx = 1; c.insets = new Insets(0, 0, 8, 0);
        left.add(fEnd, c);
        c.gridx = 0; c.gridy = 4; c.gridwidth = 2;
        left.add(fNote, c);

        JPanel right = new JPanel(new BorderLayout(0, 8));
        right.setOpaque(false);
        right.add(Theme.label("Lịch trống theo khung giờ", Theme.FONT_LABEL, Theme.TEXT), BorderLayout.NORTH);
        avail = new DataTable("Khung giờ", "Đã đặt", "Còn lại", "Ghi chú");
        avail.columnWidths(90, 70, 70, 120);
        avail.setEmptyText("Chọn tiện ích và ngày để xem lịch trống");
        avail.table().setRowHeight(32);
        avail.setPreferredSize(new Dimension(340, 230));
        avail.onSelect(row -> pickSlot());
        right.add(avail, BorderLayout.CENTER);
        availHint = PaymentUi.hint("Bấm một khung giờ còn chỗ để điền giờ bắt đầu/kết thúc; có thể chỉnh giờ tùy ý.", 340);
        right.add(availHint, BorderLayout.SOUTH);

        JPanel top = new JPanel(new GridBagLayout());
        top.setOpaque(false);
        GridBagConstraints g = new GridBagConstraints();
        g.fill = GridBagConstraints.BOTH;
        g.gridy = 0; g.gridx = 0; g.weightx = 0.5; g.weighty = 1; g.insets = new Insets(0, 0, 0, 20);
        top.add(left, g);
        g.gridx = 1; g.insets = new Insets(0, 0, 0, 0);
        top.add(right, g);

        JPanel body = new JPanel();
        body.setOpaque(false);
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
        top.setAlignmentX(Component.LEFT_ALIGNMENT);
        body.add(top);
        if (requiresAuth) {
            body.add(Box.createVerticalStrut(12));
            JPanel auth = new JPanel(new BorderLayout(16, 0));
            auth.setOpaque(false);
            auth.setAlignmentX(Component.LEFT_ALIGNMENT);
            JPanel info = new JPanel();
            info.setOpaque(false);
            info.setLayout(new BoxLayout(info, BoxLayout.Y_AXIS));
            Banner b = new Banner(Theme.Tone.WARNING, "Chính sách yêu cầu xác thực thẻ: cư dân đưa thẻ vào đầu đọc và nhập PIN (PIN mở khóa riêng RSA trên thẻ, rồi thẻ ký challenge RSA-PSS để chứng minh thẻ thật). Thẻ phải đúng của cư dân đã chọn.", 420);
            b.setAlignmentX(Component.LEFT_ALIGNMENT);
            info.add(b);
            info.add(Box.createVerticalStrut(8));
            PaymentReaderPanel reader = new PaymentReaderPanel();
            reader.setAlignmentX(Component.LEFT_ALIGNMENT);
            info.add(reader);
            auth.add(info, BorderLayout.CENTER);
            pin = new JPasswordField();
            pin.putClientProperty("JTextField.placeholderText", "6–8 chữ số");
            pin.putClientProperty("JPasswordField.showRevealButton", false);
            pin.setPreferredSize(new Dimension(200, Theme.CONTROL_HEIGHT));
            fPin = new FormField("PIN của cư dân", pin).setRequired(true);
            fPin.setPreferredSize(new Dimension(220, 90));
            auth.add(fPin, BorderLayout.EAST);
            body.add(auth);
        }

        facility.addActionListener(e -> { if (!facility.isUpdating()) onFacilityChanged(); });
        dateField.onCommit(this::loadAvailability);
        facility.load(() -> {
            if (presetFacility != null) facility.select(presetFacility);
            onFacilityChanged();
        });
        return body;
    }

    private void onFacilityChanged() {
        FacilityRow f = facility.selectedRow();
        if (f != null && (lastFacility == null || !lastFacility.facilityId().equals(f.facilityId()))) {
            lastFacility = f;
            try {
                String[] hrs = f.hours().split("–");
                LocalTime o = PaymentUi.parseTime(hrs[0]), cl = PaymentUi.parseTime(hrs[1]);
                if (o != null && cl != null) {
                    LocalTime lastStart = com.smartresident.facility.model.DayTime.isEnd(cl) ? LocalTime.of(23, 30) : cl.minusMinutes(30);
                    PaymentUi.refillTimeCombo(start, o, lastStart.isBefore(o) ? o : lastStart, 30);
                    PaymentUi.refillTimeCombo(end, o.plusMinutes(30), cl, 30);
                    start.setSelectedItem(com.smartresident.facility.model.DayTime.fmt(o));
                    LocalTime e1 = o.plusHours(1);
                    end.setSelectedItem(com.smartresident.facility.model.DayTime.fmt(e1.isBefore(o) || e1.isAfter(cl) ? cl : e1));
                }
            } catch (RuntimeException ignored) { /* giờ hiển thị không đọc được: giữ nguyên combo */ }
        }
        loadAvailability();
    }

    private final List<SlotAvailability> slots = new ArrayList<>();

    private void loadAvailability() {
        FacilityRow f = facility.selectedRow();
        LocalDate d = dateField.value();
        if (f == null || d == null) { slots.clear(); avail.setRows(new ArrayList<>()); return; }
        final int my = ++availSeq;
        Async.run(() -> svc.availability(f.facilityId(), d), (List<SlotAvailability> list) -> {
            if (my != availSeq) return;
            slots.clear();
            slots.addAll(list);
            List<Object[]> rows = new ArrayList<>();
            for (SlotAvailability s : list) {
                rows.add(new Object[]{s.label(), s.booked() + "/" + s.capacity(),
                        s.bookable() ? s.remaining() + " chỗ" : "0", s.bookable() ? "Còn chỗ" : s.note()});
            }
            avail.setRows(rows);
            avail.setEmptyText(list.isEmpty() ? "Tiện ích chưa có khung giờ cho ngày này" : "");
        }, err -> { if (my == availSeq) { avail.setRows(new ArrayList<>()); avail.setEmptyText(err.getMessage()); } });
    }

    private void pickSlot() {
        int r = avail.selectedModelRow();
        if (r < 0 || r >= slots.size()) return;
        SlotAvailability s = slots.get(r);
        if (!s.bookable()) return;
        start.setSelectedItem(com.smartresident.facility.model.DayTime.fmt(s.start()));
        end.setSelectedItem(com.smartresident.facility.model.DayTime.fmt(s.end()));
    }

    private BookingInput parse() {
        for (FormField f : new FormField[]{fResident, fFacility, fDate, fStart, fEnd, fPeople}) f.clearError();
        if (fPin != null) fPin.clearError();
        boolean ok = true;
        ResidentLookup res = picker.selected();
        if (res == null) { fResident.setError("Vui lòng chọn cư dân"); ok = false; }
        FacilityRow f = facility.selectedRow();
        if (f == null) { fFacility.setError("Vui lòng chọn tiện ích"); ok = false; }
        LocalDate d = dateField.value();
        if (d == null) { fDate.setError("Ngày không hợp lệ (dd/mm/yyyy)"); ok = false; }
        else if (d.isBefore(LocalDate.now())) { fDate.setError("Không thể đặt lịch trong quá khứ"); ok = false; }
        LocalTime s = PaymentUi.parseTime(start.getEditor().getItem());
        LocalTime e = PaymentUi.parseTime(end.getEditor().getItem());
        if (s == null) { fStart.setError("Giờ không hợp lệ (HH:mm)"); ok = false; }
        if (e == null) { fEnd.setError("Giờ không hợp lệ (HH:mm)"); ok = false; }
        if (s != null && e != null && !e.isAfter(s)) { fEnd.setError("Giờ kết thúc phải lớn hơn giờ bắt đầu"); ok = false; }
        int n = 0;
        try {
            n = Integer.parseInt(people.getText().trim());
            if (n < 1) { fPeople.setError("Số người phải lớn hơn 0"); ok = false; }
        } catch (NumberFormatException ex) { fPeople.setError("Số người không hợp lệ"); ok = false; }
        if (requiresAuth) {
            char[] p = pin.getPassword();
            boolean valid = p.length >= 6 && p.length <= 8;
            for (char ch : p) if (ch < '0' || ch > '9') valid = false;
            Arrays.fill(p, '\0');
            if (!valid) { fPin.setError("PIN gồm 6–8 chữ số"); ok = false; }
        }
        if (!ok) return null;
        String nt = note.getText().trim();
        return new BookingInput(res.id(), f.facilityId(), LocalDateTime.of(d, s), com.smartresident.facility.model.DayTime.at(d, e), n, nt.isEmpty() ? null : nt);
    }

    @Override protected String validateForm() {
        return parse() == null ? "Vui lòng kiểm tra lại các trường được đánh dấu." : null;
    }

    @Override protected boolean onOk() {
        BookingInput in = parse();
        if (in == null) return false;
        final char[] p = requiresAuth ? pin.getPassword() : null;
        if (requiresAuth) pin.setText("");
        runAsync(() -> {
            CardAuthResult auth = null;
            if (p != null) auth = new CardAuthFlow().authenticateCard(p);   // PIN rồi RSA challenge-response; xóa PIN sau dùng
            return svc.create(in, auth);
        }, r -> result = r);
        return false;
    }

    @Override protected void afterAsyncError(AppException e) { loadAvailability(); }

    @Override protected void onClosed() { if (pin != null) pin.setText(""); }
}
