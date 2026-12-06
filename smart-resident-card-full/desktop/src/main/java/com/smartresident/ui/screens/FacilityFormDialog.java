package com.smartresident.ui.screens;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.facility.model.Facility;
import com.smartresident.facility.model.FacilityInput;
import com.smartresident.facility.service.FacilityService;
import com.smartresident.ui.components.FormDialog;
import com.smartresident.ui.components.FormField;

import javax.swing.*;
import java.awt.*;
import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Thêm / sửa tiện ích (FR-14). Validate cạnh từng trường (mã, tên, loại, sức chứa nguyên dương, giờ đóng &gt; giờ mở, phí &ge; 0);
 * lỗi từ service (vd trùng mã) hiện inline ở trường tương ứng + banner. Không có thao tác xóa (chỉ chuyển trạng thái).
 */
final class FacilityFormDialog extends FormDialog {
    private final FacilityService svc;
    private final Facility editing;          // null = thêm mới
    private final List<String> knownTypes;
    private Facility result;

    private JTextField code, name, location, capacity, fee, description;
    private JComboBox<String> type, open, close, feeUnit, status;
    private JCheckBox walkIn, all24h;
    private FormField fCode, fName, fType, fLocation, fCapacity, fOpen, fClose, fFee, fStatus;

    FacilityFormDialog(Component parent, FacilityService svc, Facility editing, List<String> knownTypes) {
        super(parent, editing == null ? "Thêm tiện ích" : "Sửa tiện ích",
                editing == null ? "FR-14 • Tiện ích có lịch sử chỉ được chuyển INACTIVE, không xóa"
                        : "FR-14 • " + editing.code() + " • " + editing.name());
        this.svc = svc;
        this.editing = editing;
        this.knownTypes = knownTypes;
        setBodyWidth(640);
        setOkText(editing == null ? "Lưu" : "Cập nhật");
    }

    Facility result() { return result; }

    @Override protected JComponent createBody() {
        code = new JTextField();
        code.putClientProperty("JTextField.placeholderText", "TI-07");
        name = new JTextField();
        name.putClientProperty("JTextField.placeholderText", "Hồ bơi");
        Set<String> types = new LinkedHashSet<>(knownTypes);
        types.add("Thể thao");
        types.add("Cộng đồng");
        type = new JComboBox<>(types.toArray(new String[0]));
        type.setEditable(true);
        location = new JTextField();
        location.putClientProperty("JTextField.placeholderText", "Tầng 3 Tòa A");
        capacity = new JTextField();
        capacity.putClientProperty("JTextField.placeholderText", "40");
        open = PaymentUi.timeCombo(LocalTime.of(0, 0), LocalTime.of(23, 30), 30);
        close = PaymentUi.timeCombo(LocalTime.of(0, 30), LocalTime.of(23, 59), 30);
        fee = new JTextField();
        fee.putClientProperty("JTextField.placeholderText", "0 = miễn phí");
        feeUnit = new JComboBox<>(new String[]{"PER_USE", "PER_HOUR"});
        feeUnit.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean s, boolean f) {
                String t = "PER_HOUR".equals(v) ? "Theo giờ (PER_HOUR)" : "Theo lượt (PER_USE)";
                return super.getListCellRendererComponent(l, t, i, s, f);
            }
        });
        status = new JComboBox<>(new String[]{"ACTIVE", "INACTIVE", "MAINTENANCE"});
        status.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean s, boolean f) {
                return super.getListCellRendererComponent(l, v + ("MAINTENANCE".equals(v) ? " (bảo trì)" : ""), i, s, f);
            }
        });
        all24h = new JCheckBox("Mở cửa 24/24 (00:00–24:00)");
        all24h.setOpaque(false);
        all24h.addActionListener(e -> apply24h());
        walkIn = new JCheckBox("Cho phép khách vãng lai (walk-in), không cần booking");
        walkIn.setOpaque(false);
        description = new JTextField();
        description.putClientProperty("JTextField.placeholderText", "Mô tả ngắn (không bắt buộc)");

        fCode = new FormField("Mã tiện ích", code).setRequired(true).setHelper("Tối đa 20 ký tự, không trùng.");
        fName = new FormField("Tên tiện ích", name).setRequired(true);
        fType = new FormField("Loại", type).setRequired(true);
        fLocation = new FormField("Vị trí", location);
        fCapacity = new FormField("Sức chứa", capacity).setRequired(true).setHelper("Số nguyên dương.");
        fOpen = new FormField("Giờ mở cửa", open).setRequired(true);
        fClose = new FormField("Giờ đóng cửa", close).setRequired(true);
        fFee = new FormField("Phí", fee).setHelper("VND, không âm.");
        fStatus = new FormField("Trạng thái", status);
        FormField fUnit = new FormField("Đơn vị phí", feeUnit);
        FormField fDesc = new FormField("Mô tả", description);

        if (editing != null) {
            code.setText(editing.code());
            name.setText(editing.name());
            type.setSelectedItem(editing.type());
            location.setText(editing.location() == null ? "" : editing.location());
            capacity.setText(String.valueOf(editing.capacity()));
            open.setSelectedItem(com.smartresident.facility.model.DayTime.fmt(editing.openTime()));
            close.setSelectedItem(com.smartresident.facility.model.DayTime.fmt(editing.closeTime()));
            fee.setText(editing.fee() == null ? "0" : editing.fee().stripTrailingZeros().toPlainString());
            feeUnit.setSelectedItem(editing.feeUnit() == null ? "PER_USE" : editing.feeUnit());
            walkIn.setSelected(editing.allowWalkIn());
            description.setText(editing.description() == null ? "" : editing.description());
            status.setSelectedItem(editing.status());
            all24h.setSelected(editing.open24h());
            apply24h();
        } else {
            open.setSelectedItem("06:00");
            close.setSelectedItem("22:00");
            fee.setText("0");
            walkIn.setSelected(false);
            type.setSelectedIndex(0);
        }

        JPanel p = new JPanel(new GridBagLayout());
        p.setOpaque(false);
        GridBagConstraints c = new GridBagConstraints();
        c.fill = GridBagConstraints.HORIZONTAL;
        c.weightx = 1;
        c.insets = new Insets(0, 0, 8, 12);
        row(p, c, 0, fCode, fName);
        row(p, c, 1, fType, fLocation);
        row(p, c, 2, fCapacity, fStatus);
        row(p, c, 3, fOpen, fClose);
        c.gridy = 4; c.gridx = 0; c.gridwidth = 2; c.insets = new Insets(0, 0, 8, 0);
        p.add(all24h, c);
        row(p, c, 5, fFee, fUnit);
        c.gridy = 6; c.gridx = 0; c.gridwidth = 2; c.insets = new Insets(0, 0, 8, 0);
        p.add(fDesc, c);
        c.gridy = 7;
        p.add(walkIn, c);
        return p;
    }

    /** Tick "24/24": đặt 00:00–24:00 và khóa hai ô giờ. */
    private void apply24h() {
        boolean on = all24h.isSelected();
        if (on) {
            open.setSelectedItem("00:00");
            close.setSelectedItem("24:00");
        }
        open.setEnabled(!on);
        close.setEnabled(!on);
    }

    private static void row(JPanel p, GridBagConstraints c, int y, JComponent a, JComponent b) {
        c.gridy = y; c.gridwidth = 1;
        c.gridx = 0; c.insets = new Insets(0, 0, 8, 12);
        p.add(a, c);
        c.gridx = 1; c.insets = new Insets(0, 0, 8, 0);
        p.add(b, c);
    }

    private void clearErrors() {
        for (FormField f : new FormField[]{fCode, fName, fType, fLocation, fCapacity, fOpen, fClose, fFee, fStatus}) f.clearError();
    }

    private FacilityInput readInput() { return parse(false); }

    /** Đọc + kiểm tra form. Lỗi: gắn vào từng trường; trả null nếu có lỗi. */
    private FacilityInput parse(boolean quiet) {
        clearErrors();
        boolean ok = true;
        String cd = code.getText().trim();
        if (cd.isEmpty()) { fCode.setError("Mã tiện ích bắt buộc"); ok = false; }
        else if (cd.length() > 20) { fCode.setError("Tối đa 20 ký tự"); ok = false; }
        String nm = name.getText().trim();
        if (nm.isEmpty()) { fName.setError("Tên tiện ích bắt buộc"); ok = false; }
        else if (nm.length() > 150) { fName.setError("Tối đa 150 ký tự"); ok = false; }
        Object tp = type.getEditor().getItem();
        String ty = tp == null ? "" : tp.toString().trim();
        if (ty.isEmpty()) { fType.setError("Loại tiện ích bắt buộc"); ok = false; }
        else if (ty.length() > 30) { fType.setError("Tối đa 30 ký tự"); ok = false; }
        String loc = location.getText().trim();
        if (loc.length() > 150) { fLocation.setError("Tối đa 150 ký tự"); ok = false; }
        int cap = 0;
        try {
            cap = Integer.parseInt(capacity.getText().trim());
            if (cap <= 0) { fCapacity.setError("Sức chứa phải là số nguyên dương"); ok = false; }
        } catch (NumberFormatException e) {
            fCapacity.setError("Sức chứa phải là số nguyên dương");
            ok = false;
        }
        LocalTime o = PaymentUi.parseTime(open.getEditor().getItem());
        LocalTime cl = PaymentUi.parseTime(close.getEditor().getItem());
        if (o == null) { fOpen.setError("Giờ không hợp lệ (HH:mm)"); ok = false; }
        if (cl == null) { fClose.setError("Giờ không hợp lệ (HH:mm)"); ok = false; }
        if (o != null && cl != null && !cl.isAfter(o)) { fClose.setError("Giờ đóng cửa phải lớn hơn giờ mở cửa"); ok = false; }
        BigDecimal fe = BigDecimal.ZERO;
        String feeTxt = fee.getText().trim();
        if (!feeTxt.isEmpty()) {
            BigDecimal parsed = PaymentUi.parseAmount(feeTxt, "VND");
            if (parsed == null) { fFee.setError("Phí không hợp lệ"); ok = false; }
            else fe = parsed;
        }
        if (!ok) return null;
        return new FacilityInput(cd, nm, ty, loc.isEmpty() ? null : loc, cap, o, cl, fe, (String) feeUnit.getSelectedItem(),
                walkIn.isSelected(), description.getText().trim().isEmpty() ? null : description.getText().trim(),
                (String) status.getSelectedItem());
    }

    @Override protected String validateForm() {
        return parse(true) == null ? "Vui lòng kiểm tra lại các trường được đánh dấu." : null;
    }

    @Override protected boolean onOk() {
        FacilityInput in = readInput();
        if (in == null) return false;
        runAsync(() -> editing == null ? svc.create(in) : svc.update(editing.facilityId(), in), f -> result = f);
        return false;   // runAsync tự đóng khi thành công
    }

    @Override protected void afterAsyncError(AppException e) {
        if (e.code() == ErrorCode.CONFLICT && e.getMessage() != null && e.getMessage().contains("Mã tiện ích")) {
            fCode.setError("Mã tiện ích đã tồn tại");
        } else if (e.code() == ErrorCode.VALIDATION_ERROR && e.getMessage() != null) {
            String m = e.getMessage();
            if (m.contains("Sức chứa")) fCapacity.setError(m);
            else if (m.contains("Giờ")) fClose.setError(m);
            else if (m.contains("Phí") || m.contains("phí")) fFee.setError(m);
            else if (m.contains("Tên")) fName.setError(m);
            else if (m.contains("Mã")) fCode.setError(m);
            else if (m.contains("Loại")) fType.setError(m);
        }
    }

    /** Dùng cho ảnh chụp: tô sẵn một lỗi hiển thị. */
    void previewErrors() { parse(true); }
}
