package com.smartresident.ui.screens;

import com.smartresident.error.AppException;
import com.smartresident.resident.model.ResidentLookup;
import com.smartresident.ui.components.FormDialog;
import com.smartresident.ui.components.FormField;
import com.smartresident.wallet.model.WalletRow;
import com.smartresident.wallet.service.WalletService;

import javax.swing.*;
import java.awt.*;

/** Tạo ví cho cư dân chưa có ví (FR-17, WALLET_MANAGE). Số dư luôn bắt đầu 0. */
final class WalletCreateDialog extends FormDialog {
    private final WalletService svc;
    private final String presetResidentCode;
    private BookingResidentPicker picker;
    private JComboBox<String> currency;
    private FormField fResident;
    private WalletRow result;

    WalletCreateDialog(Component parent, WalletService svc, String presetResidentCode) {
        super(parent, "Tạo ví cư dân", "FR-17 • Số dư ban đầu 0, mỗi cư dân một ví đang hoạt động cho mỗi loại tiền tệ");
        this.svc = svc;
        this.presetResidentCode = presetResidentCode;
        setBodyWidth(500);
        setOkText("Tạo ví");
    }

    WalletRow result() { return result; }

    @Override protected JComponent createBody() {
        picker = new BookingResidentPicker();
        if (presetResidentCode != null) picker.searchFor(presetResidentCode);
        currency = new JComboBox<>(new String[]{"VND"});
        fResident = new FormField("Cư dân", picker).setRequired(true);
        fResident.component().setMaximumSize(new Dimension(Integer.MAX_VALUE, 100));
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        fResident.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(fResident);
        p.add(Box.createVerticalStrut(10));
        FormField fc = new FormField("Tiền tệ", currency);
        fc.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(fc);
        return p;
    }

    @Override protected String validateForm() {
        fResident.clearError();
        if (picker.selected() == null) { fResident.setError("Vui lòng chọn cư dân"); return "Vui lòng chọn cư dân."; }
        return null;
    }

    @Override protected boolean onOk() {
        ResidentLookup r = picker.selected();
        String cur = (String) currency.getSelectedItem();
        runAsync(() -> svc.createWallet(r.id(), cur), w -> result = w);
        return false;
    }

    @Override protected void afterAsyncError(AppException e) { /* lỗi hiện ở banner trong hộp thoại */ }
}
