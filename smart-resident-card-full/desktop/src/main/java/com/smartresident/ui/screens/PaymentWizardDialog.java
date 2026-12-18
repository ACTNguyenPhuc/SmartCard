package com.smartresident.ui.screens;

import com.smartresident.error.AppException;
import com.smartresident.ui.components.Banner;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.FormDialog;
import com.smartresident.ui.components.FormField;
import com.smartresident.ui.components.Stepper;
import com.smartresident.ui.components.Toaster;
import com.smartresident.ui.theme.Icons;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;
import com.smartresident.wallet.model.Money;
import com.smartresident.wallet.model.PaymentDisplay;
import com.smartresident.wallet.model.PaymentRequest;
import com.smartresident.wallet.model.PaymentResult;
import com.smartresident.wallet.model.WalletRow;
import com.smartresident.wallet.service.LedgerService;
import com.smartresident.wallet.service.PaymentService;

import javax.swing.*;
import java.awt.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

/**
 * Thanh toán bằng thẻ (FR-19, WALLET_PAY) theo 3 bước: 1) nhập merchant/nội dung/số tiền; 2) xác nhận NỘI DUNG SẼ KÝ
 * (đúng {@link PaymentDisplay}: merchant, nội dung, số tiền, số dư trước/sau — không sửa được sau bước này) + reader/thẻ ảo
 * + nhập PIN và ký; 3) kết quả APPROVED / DECLINED / REJECTED (kèm cảnh báo trùng yêu cầu). Khóa idempotency gắn với yêu cầu:
 * thử lại sau lỗi dùng cùng yêu cầu/khóa (không trừ hai lần); "Quay lại"/"Thanh toán khác" sinh khóa mới.
 * Kết quả luôn được báo cho {@code onResult} (kể cả khi người dùng đã đóng hộp thoại trong lúc đang ký).
 */
final class PaymentWizardDialog extends FormDialog {
    private final PaymentService svc;
    private final WalletRow wallet;
    private final Consumer<PaymentResult> onResult;
    private final Component owner;

    private int step;
    private String key = PaymentService.newIdempotencyKey();
    private PaymentRequest request;
    private PaymentDisplay display;
    private PaymentResult result;

    private final CardLayout cards = new CardLayout();
    private final JPanel stack = new JPanel(cards);
    private Stepper stepper;
    private JTextField merchantRef, description, amount;
    private JComboBox<String> merchantName;
    private FormField fRef, fName, fDesc, fAmount, fPin;
    private JPasswordField pin;
    private final JPanel confirmPanel = new JPanel();
    private final JPanel resultPanel = new JPanel();
    private final JButton backBtn = Buttons.secondary("Quay lại", "arrow-left");
    private final JButton receiptBtn = Buttons.secondary("Biên nhận", "receipt");
    private boolean busy;

    PaymentWizardDialog(Component parent, PaymentService svc, WalletRow wallet, Consumer<PaymentResult> onResult) {
        super(parent, "Tạo thanh toán", "FR-19 • Ví " + wallet.walletCode() + " • " + wallet.residentName()
                + " • Số dư " + Money.format(wallet.balance(), wallet.currency()));
        this.svc = svc;
        this.wallet = wallet;
        this.onResult = onResult == null ? r -> { } : onResult;
        this.owner = parent;
        setBodyWidth(800);
        setOkText("Tiếp tục");
        backBtn.setVisible(false);
        receiptBtn.setVisible(false);
        backBtn.addActionListener(e -> goBack());
        receiptBtn.addActionListener(e -> openReceipt());
        addFooterButton(backBtn);
        addFooterButton(receiptBtn);
    }

    PaymentResult result() { return result; }

    // ------------------------------------------------------------------ dựng giao diện

    @Override protected JComponent createBody() {
        stepper = new Stepper("Nhập thông tin", "Xác nhận & ký", "Kết quả");
        stepper.setPreferredSize(new Dimension(190, 100));
        JPanel left = new JPanel(new BorderLayout());
        left.setOpaque(false);
        left.add(stepper, BorderLayout.NORTH);

        stack.setOpaque(false);
        stack.add(buildForm(), "0");
        confirmPanel.setOpaque(false);
        confirmPanel.setLayout(new BoxLayout(confirmPanel, BoxLayout.Y_AXIS));
        stack.add(confirmPanel, "1");
        resultPanel.setOpaque(false);
        resultPanel.setLayout(new BoxLayout(resultPanel, BoxLayout.Y_AXIS));
        stack.add(resultPanel, "2");

        JPanel p = new JPanel(new BorderLayout(24, 0));
        p.setOpaque(false);
        p.add(left, BorderLayout.WEST);
        p.add(stack, BorderLayout.CENTER);
        stepper.setCurrent(0);
        return p;
    }

    private JComponent buildForm() {
        merchantRef = new JTextField();
        merchantRef.putClientProperty("JTextField.placeholderText", "VD: NHA-HANG-A");
        merchantName = new JComboBox<>(new String[]{"Nhà hàng Sảnh A", "Phí gửi xe tháng", "Phí dịch vụ tiện ích", "Cửa hàng tiện lợi tòa A"});
        merchantName.setEditable(true);
        description = new JTextField();
        description.putClientProperty("JTextField.placeholderText", "Nội dung thanh toán");
        amount = new JTextField();
        amount.putClientProperty("JTextField.placeholderText", "860,000");
        fRef = new FormField("Mã merchant / dịch vụ", merchantRef).setRequired(true).setHelper("Tối đa 32 byte; nằm trong dữ liệu được thẻ ký.");
        fName = new FormField("Tên merchant / dịch vụ", merchantName).setRequired(true);
        fDesc = new FormField("Nội dung", description).setRequired(true);
        fAmount = new FormField("Số tiền (" + ("VND".equals(wallet.currency()) ? "₫" : wallet.currency()) + ")", amount).setRequired(true);
        JPanel p = new JPanel(new GridBagLayout());
        p.setOpaque(false);
        GridBagConstraints c = new GridBagConstraints();
        c.fill = GridBagConstraints.HORIZONTAL;
        c.weightx = 1;
        c.gridx = 0; c.gridy = 0; c.gridwidth = 2; c.insets = new Insets(0, 0, 8, 0);
        Banner b = new Banner(Theme.Tone.INFO, "Bước 1/3: nhập giao dịch. Ở bước sau, nội dung này được hiển thị lại để xác nhận rồi mới ký bằng thẻ.", 500);
        p.add(b, c);
        c.gridy = 1; c.gridwidth = 1; c.insets = new Insets(0, 0, 8, 12);
        p.add(fRef, c);
        c.gridx = 1; c.insets = new Insets(0, 0, 8, 0);
        p.add(fName, c);
        c.gridx = 0; c.gridy = 2; c.gridwidth = 2;
        p.add(fDesc, c);
        c.gridy = 3; c.gridwidth = 1; c.insets = new Insets(0, 0, 8, 12);
        p.add(fAmount, c);
        JPanel wrap = new JPanel(new BorderLayout());
        wrap.setOpaque(false);
        wrap.add(p, BorderLayout.NORTH);
        return wrap;
    }

    private void showStep(int s) {
        step = s;
        cards.show(stack, String.valueOf(s));
        backBtn.setVisible(s == 1);
        receiptBtn.setVisible(s == 2 && result != null && result.transactionId() != null);
        switch (s) {
            case 0 -> { stepper.setCurrent(0); setOkText("Tiếp tục"); setCancelText("Hủy"); }
            case 1 -> { stepper.setCurrent(1); setOkText("Ký & thanh toán"); setCancelText("Hủy giao dịch"); }
            default -> {
                stepper.setCurrent(result != null && result.approved() ? 3 : 2);
                setOkText("Thanh toán khác");
                setCancelText("Đóng");
            }
        }
        clearMessage();
        pack();
    }

    // ------------------------------------------------------------------ kiểm tra / xử lý

    @Override protected String validateForm() {
        if (step == 0) return parseForm() == null ? "Vui lòng kiểm tra lại các trường được đánh dấu." : null;
        if (step == 1) {
            char[] p = pin.getPassword();
            boolean ok = p.length >= 6 && p.length <= 8;
            for (char ch : p) if (ch < '0' || ch > '9') ok = false;
            Arrays.fill(p, '\0');
            fPin.clearError();
            if (!ok) { fPin.setError("PIN gồm 6–8 chữ số"); return "Vui lòng nhập PIN (6–8 chữ số) để ký."; }
        }
        return null;
    }

    private record Form(String ref, String name, String desc, BigDecimal amount) {}

    private Form parseForm() {
        for (FormField f : new FormField[]{fRef, fName, fDesc, fAmount}) f.clearError();
        boolean ok = true;
        String ref = merchantRef.getText().trim();
        if (ref.isEmpty()) { fRef.setError("Vui lòng nhập mã merchant/dịch vụ"); ok = false; }
        else if (ref.getBytes(StandardCharsets.UTF_8).length > 32) { fRef.setError("Tối đa 32 byte"); ok = false; }
        Object n = merchantName.getEditor().getItem();
        String name = n == null ? "" : n.toString().trim();
        if (name.isEmpty()) { fName.setError("Vui lòng nhập tên merchant/dịch vụ"); ok = false; }
        else if (name.length() > 100) { fName.setError("Tối đa 100 ký tự"); ok = false; }
        String desc = description.getText().trim();
        if (desc.isEmpty()) { fDesc.setError("Vui lòng nhập nội dung thanh toán"); ok = false; }
        else if (desc.length() > 200) { fDesc.setError("Tối đa 200 ký tự"); ok = false; }
        BigDecimal a = PaymentUi.parseAmount(amount.getText(), wallet.currency());
        if (amount.getText().trim().isEmpty()) { fAmount.setError("Vui lòng nhập số tiền"); ok = false; }
        else if (a == null) { fAmount.setError("Số tiền không hợp lệ (chỉ nhập chữ số)"); ok = false; }
        else if (a.signum() <= 0) { fAmount.setError("Số tiền phải lớn hơn 0"); ok = false; }
        return ok ? new Form(ref, name, desc, a) : null;
    }

    @Override protected boolean onOk() {
        if (busy) return false;
        switch (step) {
            case 0 -> createRequest();
            case 1 -> sign();
            default -> restart();
        }
        return false;
    }

    private <T> void async(Callable<T> work, Consumer<T> ok) {
        busy = true;
        setOkEnabled(false);
        backBtn.setEnabled(false);
        clearMessage();
        Async.run(work, r -> { busy = false; setOkEnabled(true); backBtn.setEnabled(true); ok.accept(r); },
                (AppException e) -> {
                    busy = false;
                    setOkEnabled(true);
                    backBtn.setEnabled(true);
                    if (isDisplayable()) showError(CardUi.friendly(e));
                    else Toaster.error(owner, e.getMessage());
                });
    }

    private void createRequest() {
        Form f = parseForm();
        if (f == null) return;
        record Made(PaymentRequest req, PaymentDisplay disp) {}
        async(() -> {
            PaymentRequest rq = svc.createPaymentRequest(wallet.walletId(), f.ref(), f.name(), f.desc(), f.amount(), key);
            return new Made(rq, svc.display(rq));
        }, m -> {
            request = m.req();
            display = m.disp();
            renderConfirm();
            showStep(1);
            pin.requestFocusInWindow();
        });
    }

    private void goBack() {
        if (busy) return;
        request = null;
        display = null;
        key = PaymentService.newIdempotencyKey();   // sửa thông tin = yêu cầu mới
        if (pin != null) pin.setText("");
        showStep(0);
    }

    private void restart() {
        request = null;
        display = null;
        result = null;
        key = PaymentService.newIdempotencyKey();
        merchantRef.setText("");
        description.setText("");
        amount.setText("");
        if (pin != null) pin.setText("");
        showStep(0);
    }

    private void sign() {
        if (request == null) return;
        char[] p = pin.getPassword();
        pin.setText("");
        final PaymentRequest rq = request;
        async(() -> svc.confirmPayment(rq, p), res -> {   // PIN được xóa trong service
            result = res;
            onResult.accept(res);
            if (isDisplayable()) {
                renderResult(res);
                showStep(2);
            }
        });
    }

    // ------------------------------------------------------------------ bước 2: xác nhận nội dung ký

    private void renderConfirm() {
        PaymentDisplay d = display;
        confirmPanel.removeAll();
        JPanel box = new JPanel();
        box.setLayout(new BoxLayout(box, BoxLayout.Y_AXIS));
        box.setBackground(Theme.BG);
        box.setOpaque(true);
        box.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Theme.BORDER), BorderFactory.createEmptyBorder(8, 14, 8, 14)));
        box.setAlignmentX(Component.LEFT_ALIGNMENT);
        box.add(PaymentUi.kv("Mã giao dịch", d.txCode(), false));
        box.add(PaymentUi.kv("Merchant / dịch vụ", d.merchantName() + " (" + d.merchantRef() + ")", false));
        box.add(PaymentUi.kv("Nội dung", d.description(), false));
        box.add(PaymentUi.kv("Số tiền", d.amountText(), true));
        box.add(PaymentUi.kv("Thẻ", d.cardNumber() + " • " + d.residentName(), false));
        box.add(PaymentUi.kv("Số dư trước → sau", Money.format(d.currentBalance(), d.currency()) + " → "
                + (d.sufficientBalance() ? Money.format(d.balanceIfApproved(), d.currency()) : "không đủ số dư"), false));
        box.add(PaymentUi.kv("Payload hash", shortHash(d.payloadHashHex()), false));
        confirmPanel.add(box);
        confirmPanel.add(Box.createVerticalStrut(10));
        Banner warn = new Banner(Theme.Tone.WARNING, "Không thể sửa số tiền sau khi ký. Nhập PIN trên đầu đọc để xác nhận. "
                + "Thẻ sẽ ký đúng nội dung ở trên (merchant, nội dung, số tiền).", 500);
        warn.setAlignmentX(Component.LEFT_ALIGNMENT);
        confirmPanel.add(warn);
        if (!d.sufficientBalance()) {
            confirmPanel.add(Box.createVerticalStrut(8));
            Banner low = new Banner(Theme.Tone.DANGER, "Số dư hiện tại không đủ cho giao dịch này: nếu tiếp tục ký, giao dịch sẽ bị từ chối (DECLINED) và số dư không đổi.", 500);
            low.setAlignmentX(Component.LEFT_ALIGNMENT);
            confirmPanel.add(low);
        }
        confirmPanel.add(Box.createVerticalStrut(10));
        JPanel row = new JPanel(new BorderLayout(16, 0));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        PaymentReaderPanel reader = new PaymentReaderPanel();
        row.add(reader, BorderLayout.CENTER);
        pin = new JPasswordField();
        pin.putClientProperty("JTextField.placeholderText", "6–8 chữ số");
        pin.putClientProperty("JPasswordField.showRevealButton", false);
        pin.setPreferredSize(new Dimension(200, Theme.CONTROL_HEIGHT));
        fPin = new FormField("PIN của chủ thẻ", pin).setRequired(true);
        fPin.setPreferredSize(new Dimension(210, 80));
        row.add(fPin, BorderLayout.EAST);
        confirmPanel.add(row);
        confirmPanel.add(Box.createVerticalStrut(4));
        confirmPanel.add(PaymentUi.hint("PIN được kiểm tra trên chip; ô nhập được xóa ngay sau khi gửi.", 500));
        confirmPanel.revalidate();
    }

    private static String shortHash(String h) {
        if (h == null || h.length() < 20) return h == null ? "—" : h;
        return h.substring(0, 8) + "…" + h.substring(h.length() - 8);
    }

    // ------------------------------------------------------------------ bước 3: kết quả

    private void renderResult(PaymentResult r) {
        resultPanel.removeAll();
        JPanel head = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 0));
        head.setOpaque(false);
        head.setAlignmentX(Component.LEFT_ALIGNMENT);
        String icon = r.approved() ? "circle-check" : "circle-xmark";
        Color col = r.approved() ? Theme.SUCCESS : Theme.DANGER;
        head.add(new JLabel(Icons.get(icon, 30, col)));
        head.add(PaymentUi.badge(r.status()));
        head.add(Theme.label(r.approved() ? "Thanh toán thành công" : "DECLINED".equals(r.status()) ? "Giao dịch bị từ chối" : "Giao dịch không hợp lệ",
                Theme.font(16, Font.BOLD), Theme.TEXT));
        resultPanel.add(head);
        resultPanel.add(Box.createVerticalStrut(12));
        if (r.duplicate()) {
            Banner dup = new Banner(Theme.Tone.INFO, "Yêu cầu này đã được xử lý trước đó (không trừ tiền lần hai). Đây là kết quả gốc.", 500);
            dup.setAlignmentX(Component.LEFT_ALIGNMENT);
            resultPanel.add(dup);
            resultPanel.add(Box.createVerticalStrut(8));
        }
        Banner msg = new Banner(r.approved() ? Theme.Tone.SUCCESS : Theme.Tone.DANGER, r.message() == null ? r.status() : r.message(), 500);
        msg.setAlignmentX(Component.LEFT_ALIGNMENT);
        resultPanel.add(msg);
        resultPanel.add(Box.createVerticalStrut(10));
        JPanel box = new JPanel();
        box.setLayout(new BoxLayout(box, BoxLayout.Y_AXIS));
        box.setBackground(Theme.BG);
        box.setOpaque(true);
        box.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Theme.BORDER), BorderFactory.createEmptyBorder(8, 14, 8, 14)));
        box.setAlignmentX(Component.LEFT_ALIGNMENT);
        box.add(PaymentUi.kv("Mã giao dịch", r.transactionCode(), true));
        box.add(PaymentUi.kv("Số tiền", Money.format(r.amount(), r.currency()), false));
        box.add(PaymentUi.kv(r.approved() ? "Số dư sau giao dịch" : "Số dư hiện tại (không đổi)", Money.format(r.balanceAfter(), r.currency()), true));
        box.add(PaymentUi.kv("Trạng thái", r.status(), false));
        resultPanel.add(box);
        resultPanel.revalidate();
    }

    private void openReceipt() {
        if (result == null || result.transactionId() == null) return;
        PaymentResult r = result;
        Async.run(this, () -> new LedgerService().receipt(r.transactionId()),
                rc -> new WalletReceiptDialog(this, "Biên nhận giao dịch", r.transactionCode(), rc.toText()).showDialog());
    }

    @Override protected void onClosed() { if (pin != null) pin.setText(""); }

    // ------------------------------------------------------------------ kiểm thử / ảnh chụp

    /** Điền biểu mẫu bước 1 (kiểm thử / ảnh chụp). */
    void fill(String ref, String name, String desc, String amt) {
        merchantRef.setText(ref);
        merchantName.setSelectedItem(name);
        description.setText(desc);
        amount.setText(amt);
    }

    /** Chuyển sang bước 2 ngay (đồng bộ; chỉ cho ảnh chụp: gọi từ luồng không phải EDT hoặc trước khi hiện). */
    void previewConfirm(PaymentRequest rq, PaymentDisplay d) {
        request = rq;
        display = d;
        renderConfirm();
        showStep(1);
    }

    int step() { return step; }
}
