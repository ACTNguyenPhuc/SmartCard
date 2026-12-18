package com.smartresident.ui.screens;

import com.smartresident.cards.service.CardLifecycleService;
import com.smartresident.cards.service.PinPolicy;
import com.smartresident.error.AppException;
import com.smartresident.ui.components.Banner;
import com.smartresident.ui.components.FormDialog;
import com.smartresident.ui.components.FormField;
import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;
import java.util.Arrays;
import java.util.UUID;

/**
 * Mở khóa PIN (FR-11, quyền CARD_UNBLOCK/Admin): xác minh danh tính cư dân (checkbox đã kiểm tra giấy tờ) + PUK (che) +
 * PIN mới + nhập lại + lý do -> {@link CardLifecycleService#unblockPin}. Thẻ phải đang nằm trong reader. Lệnh chạy trong Async
 * (qua {@link #runAsync}); lỗi (PUK sai còn N lần, thẻ không khớp...) hiện ngay trong dialog.
 */
final class CardUnblockPinDialog extends FormDialog {
    private final CardLifecycleService service;
    private final UUID cardId;
    private final String cardNumber;
    private JCheckBox verified;
    private JPasswordField puk, pinNew, pinConfirm;
    private JTextField reason;
    private FormField fPuk, fNew, fConfirm, fReason;
    private boolean done;

    CardUnblockPinDialog(Component parent, CardLifecycleService service, UUID cardId, String cardNumber, String residentName) {
        super(parent, "Mở khóa PIN", "FR-11 • Cần quyền CARD_UNBLOCK • " + cardNumber + (residentName == null ? "" : " • " + residentName));
        this.service = service;
        this.cardId = cardId;
        this.cardNumber = cardNumber;
        setOkText("Mở khóa").setBodyWidth(520);
    }

    boolean isDone() { return done; }

    @Override protected JComponent createBody() {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        Banner b = new Banner(Theme.Tone.WARNING, "PIN đang bị khóa. Xác minh danh tính cư dân ngoài hệ thống (giấy tờ tùy thân) trước khi "
                + "tiếp tục. Thẻ " + cardNumber + " phải đang nằm trong đầu đọc.", 450);
        b.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(b);
        p.add(Box.createVerticalStrut(12));
        verified = new JCheckBox("Tôi đã kiểm tra giấy tờ tùy thân và xác nhận người yêu cầu là chủ thẻ");
        verified.setOpaque(false);
        verified.setFont(Theme.FONT_LABEL);
        verified.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(verified);
        p.add(Box.createVerticalStrut(12));
        puk = pw("8–16 chữ số");
        pinNew = pw("6–8 chữ số");
        pinConfirm = pw("Nhập lại PIN mới");
        reason = new JTextField();
        reason.putClientProperty("JTextField.placeholderText", "Cư dân quên PIN, đã xuất trình CCCD");
        reason.setPreferredSize(new Dimension(400, Theme.CONTROL_HEIGHT));
        fPuk = new FormField("Mã xác thực quản trị (PUK)", puk);
        fNew = new FormField("PIN mới", pinNew).setHelper("Chính sách: 6–8 chữ số, không dãy lặp/liên tiếp, không trùng PIN mặc định.");
        fConfirm = new FormField("Nhập lại PIN mới", pinConfirm);
        fReason = new FormField("Lý do mở khóa", reason);
        for (FormField f : new FormField[]{fPuk, fNew, fConfirm, fReason}) {
            f.setAlignmentX(Component.LEFT_ALIGNMENT);
            p.add(f);
            p.add(Box.createVerticalStrut(8));
        }
        return p;
    }

    private static JPasswordField pw(String placeholder) {
        JPasswordField f = new JPasswordField();
        f.putClientProperty("JPasswordField.showRevealButton", false);
        f.putClientProperty("JTextField.placeholderText", placeholder);
        f.setPreferredSize(new Dimension(280, Theme.CONTROL_HEIGHT));
        return f;
    }

    @Override protected String validateForm() {
        fPuk.clearError(); fNew.clearError(); fConfirm.clearError(); fReason.clearError();
        if (!verified.isSelected()) return "Cần xác minh danh tính cư dân trước khi mở khóa PIN.";
        char[] a = puk.getPassword(), b = pinNew.getPassword(), c = pinConfirm.getPassword();
        try {
            boolean ok = true;
            try {
                PinPolicy.validatePuk(a);
            } catch (AppException e) {
                fPuk.setError(e.getMessage());
                ok = false;
            }
            try {
                PinPolicy.validateNewPin(b);   // 6–8 chữ số, không dãy yếu và KHÔNG được trùng PIN mặc định
            } catch (AppException e) {
                fNew.setError(e.getMessage());
                ok = false;
            }
            if (!Arrays.equals(b, c)) { fConfirm.setError("PIN nhập lại không khớp"); ok = false; }
            if (reason.getText().trim().isEmpty()) { fReason.setError("Vui lòng nhập lý do mở khóa"); ok = false; }
            return ok ? null : "Vui lòng kiểm tra lại các trường được đánh dấu.";
        } finally {
            Arrays.fill(a, '\0'); Arrays.fill(b, '\0'); Arrays.fill(c, '\0');
        }
    }

    @Override protected boolean onOk() {
        char[] a = puk.getPassword(), b = pinNew.getPassword();
        byte[] pukBytes = CardUi.asciiBytes(a);
        Arrays.fill(a, '\0');
        String why = reason.getText().trim();
        clearFields();   // xóa ngay khỏi giao diện; service xóa các mảng còn lại
        runAsync(() -> {
            service.unblockPin(cardId, pukBytes, b, why, true);
            return Boolean.TRUE;
        }, ok -> done = true);
        return false;   // giữ dialog mở tới khi Async xong (runAsync tự đóng khi thành công)
    }

    private void clearFields() { puk.setText(""); pinNew.setText(""); pinConfirm.setText(""); }

    @Override protected void onClosed() { if (puk != null) clearFields(); }
}
