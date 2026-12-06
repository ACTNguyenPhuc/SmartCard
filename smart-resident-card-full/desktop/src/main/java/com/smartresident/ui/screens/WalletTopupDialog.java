package com.smartresident.ui.screens;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.ui.components.FormDialog;
import com.smartresident.ui.components.FormField;
import com.smartresident.ui.theme.Theme;
import com.smartresident.wallet.model.Money;
import com.smartresident.wallet.model.TopupResult;
import com.smartresident.wallet.model.WalletRow;
import com.smartresident.wallet.service.TopupService;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.math.BigDecimal;

/**
 * Nạp tiền ví (FR-18, WALLET_TOPUP). Khóa idempotency được sinh MỘT lần khi mở hộp thoại và giữ nguyên khi bấm lại
 * (double-click / thử lại sau lỗi) nên không bao giờ ghi hai lần. Nút bị khóa trong lúc chạy.
 */
final class WalletTopupDialog extends FormDialog {
    private static final String[] METHODS = {TopupService.DEFAULT_METHOD, "Chuyển khoản ngân hàng", "Thẻ ngân hàng (POS)", "Khác"};

    private final TopupService svc;
    private final WalletRow wallet;
    private final String idempotencyKey = TopupService.newIdempotencyKey();
    private TopupResult result;

    private JTextField amount;
    private JComboBox<String> method;
    private FormField fAmount;
    private JLabel balanceLine;

    WalletTopupDialog(Component parent, TopupService svc, WalletRow wallet) {
        super(parent, "Nạp tiền ví", "FR-18 • Ví " + wallet.walletCode() + " • " + wallet.residentName());
        this.svc = svc;
        this.wallet = wallet;
        setBodyWidth(480);
        setOkText("Xác nhận nạp");
    }

    TopupResult result() { return result; }

    String idempotencyKey() { return idempotencyKey; }

    @Override protected JComponent createBody() {
        amount = new JTextField();
        amount.putClientProperty("JTextField.placeholderText", "500,000");
        method = new JComboBox<>(METHODS);
        method.setEditable(true);
        fAmount = new FormField("Số tiền (" + ("VND".equals(wallet.currency()) ? "₫" : wallet.currency()) + ")", amount).setRequired(true);
        FormField fMethod = new FormField("Phương thức", method);
        balanceLine = Theme.label(" ", Theme.FONT_BODY, Theme.TEXT);
        balanceLine.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel hint = PaymentUi.hint("Giao dịch dùng idempotency_key để tránh ghi trùng khi bấm nhiều lần.", 420);
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        fAmount.setAlignmentX(Component.LEFT_ALIGNMENT);
        fMethod.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(fAmount);
        p.add(Box.createVerticalStrut(10));
        p.add(fMethod);
        p.add(Box.createVerticalStrut(12));
        p.add(balanceLine);
        p.add(Box.createVerticalStrut(6));
        p.add(hint);
        amount.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { refreshBalance(); }
            @Override public void removeUpdate(DocumentEvent e) { refreshBalance(); }
            @Override public void changedUpdate(DocumentEvent e) { refreshBalance(); }
        });
        refreshBalance();
        return p;
    }

    private void refreshBalance() {
        BigDecimal a = PaymentUi.parseAmount(amount.getText(), wallet.currency());
        String now = Money.format(wallet.balance(), wallet.currency());
        balanceLine.setText(a == null || a.signum() <= 0 ? "Số dư hiện tại: " + now
                : "Số dư hiện tại: " + now + " → sau nạp: " + Money.format(wallet.balance().add(a), wallet.currency()));
    }

    private BigDecimal parse() {
        fAmount.clearError();
        String raw = amount.getText().trim();
        if (raw.isEmpty()) { fAmount.setError("Vui lòng nhập số tiền"); return null; }
        BigDecimal a = PaymentUi.parseAmount(raw, wallet.currency());
        if (a == null) { fAmount.setError("Số tiền không hợp lệ (chỉ nhập chữ số)"); return null; }
        if (a.signum() <= 0) { fAmount.setError("Số tiền phải lớn hơn 0"); return null; }
        return a;
    }

    @Override protected String validateForm() {
        return parse() == null ? "Vui lòng kiểm tra lại các trường được đánh dấu." : null;
    }

    @Override protected boolean onOk() {
        BigDecimal a = parse();
        if (a == null) return false;
        String m = method.getEditor().getItem() == null ? "" : method.getEditor().getItem().toString().trim();
        runAsync(() -> svc.topup(wallet.walletId(), a, m, idempotencyKey), r -> result = r);   // runAsync khóa nút OK/Hủy khi đang chạy
        return false;
    }

    @Override protected void afterAsyncError(AppException e) {
        if (e.code() == ErrorCode.VALIDATION_ERROR) fAmount.setError(e.getMessage());
    }

    /** Điền sẵn số tiền (kiểm thử / ảnh chụp). */
    void prefill(String text) { amount.setText(text); }
}
