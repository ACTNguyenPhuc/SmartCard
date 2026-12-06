package com.smartresident.ui.screens;

import com.smartresident.facility.model.Facility;
import com.smartresident.facility.model.FacilitySlot;
import com.smartresident.facility.model.SlotInput;
import com.smartresident.facility.service.FacilityService;
import com.smartresident.ui.components.Banner;
import com.smartresident.ui.components.FormDialog;
import com.smartresident.ui.components.FormField;
import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;
import java.time.LocalTime;

/** Thêm / sửa khung giờ (công suất riêng) của một tiện ích (FR-14). Công suất trống = theo sức chứa tiện ích. */
final class FacilitySlotDialog extends FormDialog {
    private static final String[] DAYS = {"Mọi ngày", "Thứ hai", "Thứ ba", "Thứ tư", "Thứ năm", "Thứ sáu", "Thứ bảy", "Chủ nhật"};

    private final FacilityService svc;
    private final Facility facility;
    private final FacilitySlot editing;
    private JComboBox<String> day, start, end;
    private JTextField capacity;
    private FormField fStart, fEnd, fCapacity;

    FacilitySlotDialog(Component parent, FacilityService svc, Facility facility, FacilitySlot editing) {
        super(parent, editing == null ? "Thêm khung giờ" : "Sửa khung giờ",
                "FR-14 • " + facility.code() + " • " + facility.name() + " • mở cửa " + facility.hours());
        this.svc = svc;
        this.facility = facility;
        this.editing = editing;
        setBodyWidth(520);
        setOkText(editing == null ? "Thêm" : "Cập nhật");
    }

    @Override protected JComponent createBody() {
        day = new JComboBox<>(DAYS);
        start = PaymentUi.timeCombo(LocalTime.of(0, 0), LocalTime.of(23, 30), 30);
        end = PaymentUi.timeCombo(LocalTime.of(0, 30), LocalTime.of(23, 59), 30);
        capacity = new JTextField();
        capacity.putClientProperty("JTextField.placeholderText", "Để trống = theo sức chứa tiện ích (" + facility.capacity() + ")");
        if (editing != null) {
            day.setSelectedIndex(editing.dayOfWeek() == null ? 0 : editing.dayOfWeek());
            start.setSelectedItem(com.smartresident.facility.model.DayTime.fmt(editing.startTime()));
            end.setSelectedItem(com.smartresident.facility.model.DayTime.fmt(editing.endTime()));
            capacity.setText(editing.capacity() == null ? "" : String.valueOf(editing.capacity()));
        } else {
            start.setSelectedItem(com.smartresident.facility.model.DayTime.fmt(facility.openTime()));
            LocalTime e = facility.openTime().plusHours(1);
            boolean wrapped = e.isBefore(facility.openTime());   // mở lúc 23:xx: +1h qua nửa đêm
            end.setSelectedItem(com.smartresident.facility.model.DayTime.fmt(wrapped || e.isAfter(facility.closeTime()) ? facility.closeTime() : e));
        }
        fStart = new FormField("Giờ bắt đầu", start).setRequired(true);
        fEnd = new FormField("Giờ kết thúc", end).setRequired(true);
        fCapacity = new FormField("Công suất khung giờ", capacity).setHelper("Số nguyên dương, không vượt sức chứa tiện ích.");
        JPanel p = new JPanel(new GridBagLayout());
        p.setOpaque(false);
        GridBagConstraints c = new GridBagConstraints();
        c.fill = GridBagConstraints.HORIZONTAL;
        c.weightx = 1;
        c.gridx = 0; c.gridy = 0; c.gridwidth = 2; c.insets = new Insets(0, 0, 8, 0);
        p.add(new FormField("Áp dụng cho", day), c);
        c.gridy = 1; c.gridwidth = 1; c.insets = new Insets(0, 0, 8, 12);
        p.add(fStart, c);
        c.gridx = 1; c.insets = new Insets(0, 0, 8, 0);
        p.add(fEnd, c);
        c.gridx = 0; c.gridy = 2; c.gridwidth = 2;
        p.add(fCapacity, c);
        c.gridy = 3;
        p.add(new Banner(Theme.Tone.INFO, "Khung giờ dùng để tính chỗ trống khi đặt lịch; không được trùng khung khác cùng ngày.", 440), c);
        return p;
    }

    private SlotInput parse() {
        fStart.clearError(); fEnd.clearError(); fCapacity.clearError();
        boolean ok = true;
        LocalTime s = PaymentUi.parseTime(start.getEditor().getItem());
        LocalTime e = PaymentUi.parseTime(end.getEditor().getItem());
        if (s == null) { fStart.setError("Giờ không hợp lệ (HH:mm)"); ok = false; }
        if (e == null) { fEnd.setError("Giờ không hợp lệ (HH:mm)"); ok = false; }
        if (s != null && e != null && !e.isAfter(s)) { fEnd.setError("Giờ kết thúc phải lớn hơn giờ bắt đầu"); ok = false; }
        Integer cap = null;
        String ct = capacity.getText().trim();
        if (!ct.isEmpty()) {
            try {
                cap = Integer.parseInt(ct);
                if (cap <= 0) { fCapacity.setError("Công suất phải là số nguyên dương"); ok = false; }
                else if (cap > facility.capacity()) { fCapacity.setError("Không vượt sức chứa tiện ích (" + facility.capacity() + ")"); ok = false; }
            } catch (NumberFormatException ex) {
                fCapacity.setError("Công suất phải là số nguyên dương");
                ok = false;
            }
        }
        if (!ok) return null;
        int d = day.getSelectedIndex();
        return new SlotInput(d == 0 ? null : d, s, e, cap);
    }

    @Override protected String validateForm() {
        return parse() == null ? "Vui lòng kiểm tra lại các trường được đánh dấu." : null;
    }

    @Override protected boolean onOk() {
        SlotInput in = parse();
        if (in == null) return false;
        runAsync(() -> editing == null ? svc.addSlot(facility.facilityId(), in) : svc.updateSlot(editing.slotId(), in), r -> { });
        return false;
    }
}
