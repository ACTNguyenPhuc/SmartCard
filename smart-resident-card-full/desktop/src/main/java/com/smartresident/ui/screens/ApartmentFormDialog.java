package com.smartresident.ui.screens;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.resident.model.ApartmentInput;
import com.smartresident.resident.model.ApartmentRow;
import com.smartresident.resident.model.Building;
import com.smartresident.resident.service.ApartmentService;
import com.smartresident.ui.components.FormField;

import javax.swing.*;
import java.awt.*;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Form thêm / sửa căn hộ (FR-04): tòa, mã căn, tầng, diện tích, trạng thái (chỉ ACTIVE/INACTIVE — không có xóa).
 * Lỗi trùng mã trong tòa (CONFLICT) hiện inline cạnh ô Mã căn + banner trong dialog.
 */
final class ApartmentFormDialog extends ResidentBaseDialog {
    private static final int BODY_W = 560;
    private static final String PICK_BUILDING = "— Chọn tòa —";
    private static final Pattern CODE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,19}");

    private final ApartmentService service;
    private final List<Building> buildings = new ArrayList<>();
    private final ApartmentRow existing;
    private ApartmentRow saved;
    private final List<UUID> buildingIds = new ArrayList<>();

    private JComboBox<String> cBuilding, cStatus;
    private JTextField tCode, tFloor, tArea;
    private FormField fBuilding, fCode, fFloor, fArea;

    /** @param activeBuildings các tòa ACTIVE; existing == null = thêm mới. */
    ApartmentFormDialog(Component parent, ApartmentService service, List<Building> activeBuildings, ApartmentRow existing) {
        super(parent, existing == null ? "Thêm căn hộ" : "Sửa căn hộ",
                existing == null ? "FR-04" : "FR-04 • " + existing.code() + " • Tòa " + existing.buildingCode(), BODY_W);
        this.service = service;
        this.existing = existing;
        this.buildings.addAll(activeBuildings);
        setOkText("Lưu");
    }

    ApartmentRow saved() { return saved; }

    @Override protected JComponent createBody() {
        cBuilding = new JComboBox<>();
        cBuilding.addItem(PICK_BUILDING);
        buildingIds.add(null);
        for (Building b : buildings) { cBuilding.addItem(b.label()); buildingIds.add(b.id()); }
        if (existing != null && buildings.stream().noneMatch(b -> b.id().equals(existing.buildingId()))) {
            cBuilding.addItem(existing.buildingCode() + " — " + existing.buildingName());   // tòa hiện tại đã INACTIVE
            buildingIds.add(existing.buildingId());
        }
        tCode = new JTextField();
        tCode.putClientProperty("JTextField.placeholderText", "A-1205");
        tFloor = new JTextField();
        tFloor.putClientProperty("JTextField.placeholderText", "12");
        tArea = new JTextField();
        tArea.putClientProperty("JTextField.placeholderText", "78.5 (không bắt buộc)");
        cStatus = new JComboBox<>(new String[]{"ACTIVE", "INACTIVE"});

        fBuilding = new FormField("Tòa", cBuilding).setRequired(true);
        fCode = new FormField("Mã căn", tCode).setRequired(true);
        fFloor = new FormField("Tầng", tFloor).setRequired(true);
        fArea = new FormField("Diện tích (m²)", tArea);
        FormField fStatus = new FormField("Trạng thái", cStatus);

        if (existing != null) {
            int idx = buildingIds.indexOf(existing.buildingId());
            if (idx >= 0) cBuilding.setSelectedIndex(idx);
            tCode.setText(existing.code());
            tFloor.setText(String.valueOf(existing.floor()));
            tArea.setText(existing.areaM2() == null ? "" : existing.areaM2().stripTrailingZeros().toPlainString());
            cStatus.setSelectedItem(existing.status());
        }

        JPanel grid = ResidentUiKit.formGrid(BODY_W - 40);
        cell(grid, fBuilding, 0, 0);
        cell(grid, fCode, 1, 0);
        cell(grid, fFloor, 0, 1);
        cell(grid, fArea, 1, 1);
        cell(grid, fStatus, 0, 2);
        return grid;
    }

    private static void cell(JPanel grid, FormField f, int col, int row) {
        GridBagConstraints gc = new GridBagConstraints();
        gc.gridx = col;
        gc.gridy = row;
        gc.weightx = 1;
        gc.fill = GridBagConstraints.HORIZONTAL;
        gc.anchor = GridBagConstraints.NORTHWEST;
        gc.insets = new Insets(0, col == 0 ? 0 : 8, 12, col == 0 ? 8 : 0);
        grid.add(f, gc);
    }

    private Integer parseFloor() {
        try {
            int v = Integer.parseInt(tFloor.getText().trim());
            return v >= -5 && v <= 200 ? v : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** null = để trống; ngược lại giá trị hợp lệ; ném IllegalArgumentException nếu sai. */
    private BigDecimal parseArea() {
        String s = tArea.getText().trim().replace(',', '.');
        if (s.isEmpty()) return null;
        BigDecimal v;
        try {
            v = new BigDecimal(s);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Diện tích phải là số (vd 78.5)");
        }
        if (v.signum() <= 0) throw new IllegalArgumentException("Diện tích phải lớn hơn 0");
        if (v.scale() > 2) throw new IllegalArgumentException("Tối đa 2 chữ số thập phân");
        if (v.compareTo(new BigDecimal("999999.99")) > 0) throw new IllegalArgumentException("Diện tích quá lớn");
        return v;
    }

    @Override protected String validateForm() {
        for (FormField f : new FormField[]{fBuilding, fCode, fFloor, fArea}) f.clearError();
        boolean bad = false;
        if (cBuilding.getSelectedIndex() <= 0) { fBuilding.setError("Vui lòng chọn tòa"); bad = true; }
        String code = tCode.getText().trim();
        if (code.isEmpty()) { fCode.setError("Vui lòng nhập mã căn"); bad = true; }
        else if (!CODE.matcher(code).matches()) { fCode.setError("Chỉ gồm chữ, số, '-', '.', '_' (tối đa 20 ký tự)"); bad = true; }
        if (tFloor.getText().trim().isEmpty()) { fFloor.setError("Vui lòng nhập tầng"); bad = true; }
        else if (parseFloor() == null) { fFloor.setError("Tầng là số nguyên từ -5 đến 200"); bad = true; }
        try { parseArea(); } catch (IllegalArgumentException e) { fArea.setError(e.getMessage()); bad = true; }
        if (bad) {
            repackLater();
            return "Vui lòng kiểm tra các trường được đánh dấu.";
        }
        return null;
    }

    @Override protected boolean onOk() {
        ApartmentInput in = new ApartmentInput(buildingIds.get(cBuilding.getSelectedIndex()), tCode.getText().trim(),
                parseFloor(), parseArea(), (String) cStatus.getSelectedItem());
        runAsync(() -> existing == null ? service.create(in) : service.update(existing.id(), in), row -> saved = row);
        return false;
    }

    @Override protected void afterAsyncError(AppException e) {
        if (e.code() == ErrorCode.CONFLICT) fCode.setError("Mã căn đã tồn tại trong tòa này");
        repackLater();
    }

    /** Điền sẵn dữ liệu minh họa cho ảnh "lỗi trùng mã căn" (gọi sau prepare()). */
    void demoDuplicate(int buildingIndex, String code, String floor, String area, String message) {
        cBuilding.setSelectedIndex(buildingIndex);
        tCode.setText(code);
        tFloor.setText(floor);
        tArea.setText(area);
        fCode.setError("Mã căn đã tồn tại trong tòa này");
        showError(message);
        repackNow();
    }
}
