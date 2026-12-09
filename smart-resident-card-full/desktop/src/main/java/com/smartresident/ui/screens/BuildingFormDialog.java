package com.smartresident.ui.screens;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.resident.model.Building;
import com.smartresident.resident.service.BuildingService;
import com.smartresident.ui.components.FormField;

import javax.swing.*;
import java.awt.*;
import java.util.regex.Pattern;

/** Form thêm tòa nhà: mã tòa (vd "D"), tên tòa, địa chỉ (không bắt buộc). Mã trùng hiện inline cạnh ô Mã tòa. */
final class BuildingFormDialog extends ResidentBaseDialog {
    private static final int BODY_W = 480;
    private static final Pattern CODE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,19}");

    private final BuildingService service;
    private Building saved;
    private JTextField tCode, tName, tAddress;
    private FormField fCode, fName;

    BuildingFormDialog(Component parent, BuildingService service) {
        super(parent, "Thêm tòa nhà", "Danh mục tòa nhà", BODY_W);
        this.service = service;
        setOkText("Lưu");
    }

    Building saved() { return saved; }

    @Override protected JComponent createBody() {
        tCode = new JTextField();
        tCode.putClientProperty("JTextField.placeholderText", "D");
        tName = new JTextField();
        tName.putClientProperty("JTextField.placeholderText", "Tòa D - Garden Tower");
        tAddress = new JTextField();
        tAddress.putClientProperty("JTextField.placeholderText", "Địa chỉ (không bắt buộc)");
        fCode = new FormField("Mã tòa", tCode).setRequired(true);
        fName = new FormField("Tên tòa", tName).setRequired(true);
        FormField fAddress = new FormField("Địa chỉ", tAddress);

        JPanel grid = ResidentUiKit.formGrid(BODY_W - 40);
        add(grid, fCode, 0);
        add(grid, fName, 1);
        add(grid, fAddress, 2);
        return grid;
    }

    private static void add(JPanel grid, FormField f, int row) {
        GridBagConstraints gc = new GridBagConstraints();
        gc.gridx = 0;
        gc.gridy = row;
        gc.weightx = 1;
        gc.fill = GridBagConstraints.HORIZONTAL;
        gc.anchor = GridBagConstraints.NORTHWEST;
        gc.insets = new Insets(0, 0, 12, 0);
        grid.add(f, gc);
    }

    @Override protected String validateForm() {
        fCode.clearError();
        fName.clearError();
        boolean bad = false;
        String code = tCode.getText().trim();
        if (code.isEmpty()) { fCode.setError("Vui lòng nhập mã tòa"); bad = true; }
        else if (!CODE.matcher(code).matches()) { fCode.setError("Chỉ gồm chữ, số, '-', '.', '_' (tối đa 20 ký tự)"); bad = true; }
        if (tName.getText().trim().isEmpty()) { fName.setError("Vui lòng nhập tên tòa"); bad = true; }
        if (bad) {
            repackLater();
            return "Vui lòng kiểm tra các trường được đánh dấu.";
        }
        return null;
    }

    @Override protected boolean onOk() {
        String code = tCode.getText().trim(), name = tName.getText().trim(), addr = tAddress.getText().trim();
        runAsync(() -> service.create(code, name, addr), b -> saved = b);
        return false;
    }

    @Override protected void afterAsyncError(AppException e) {
        if (e.code() == ErrorCode.CONFLICT) fCode.setError("Mã tòa đã tồn tại");
        repackLater();
    }
}
