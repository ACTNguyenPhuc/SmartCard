package com.smartresident.ui.screens;

import com.smartresident.db.Page;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.Panels;
import com.smartresident.ui.components.StateView;
import com.smartresident.ui.components.Toaster;
import com.smartresident.ui.shell.ScreenPanel;
import com.smartresident.ui.theme.Icons;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;
import com.smartresident.wallet.model.PaymentResult;
import com.smartresident.wallet.model.WalletRow;
import com.smartresident.wallet.service.PaymentService;
import com.smartresident.wallet.service.TopupService;
import com.smartresident.wallet.service.WalletService;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.util.List;
import java.util.UUID;

/**
 * UI-09 Ví & thanh toán (FR-17..20). Tab "Ví cư dân" (số dư, nạp tiền, tạo thanh toán, tạo ví + lịch sử của ví),
 * "Lịch sử giao dịch" (toàn bộ, lọc, xuất CSV, đảo) và "Đối soát". Nút ẩn theo quyền; thao tác nhạy cảm khóa nút khi đang chạy.
 */
public class WalletScreen extends ScreenPanel {
    private final WalletService wallets = new WalletService();
    private final TopupService topup = new TopupService();
    private final PaymentService payment = new PaymentService();
    private final boolean canCreate = Guard.can(Permission.WALLET_MANAGE);
    private final boolean canTopup = Guard.can(Permission.WALLET_TOPUP);
    private final boolean canPay = Guard.can(Permission.WALLET_PAY);

    private final JTabbedPane tabs = new JTabbedPane();
    private final JTextField search = new JTextField();
    private final JComboBox<WalletRow> combo = new JComboBox<>();
    private final JLabel title = Panels.section("Ví cư dân");
    private final JLabel balance = Theme.label("—", Theme.font(26, Font.BOLD), Theme.TEXT);
    private final JPanel badgeHolder = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
    private final JPanel fields = new JPanel();
    private final JLabel searchHint = PaymentUi.hint(" ", 250);
    private final JButton btnTopup = Buttons.primary("Nạp tiền", "money-bill-transfer");
    private final JButton btnPay = Buttons.secondary("Tạo thanh toán", "credit-card");
    private final JButton btnCreate = Buttons.text("Tạo ví cho cư dân", "plus");
    private final WalletLedgerPanel ledger;
    private final WalletLedgerPanel history;
    private final WalletReconcilePanel reconcile = new WalletReconcilePanel();
    private final StateView state;
    private final javax.swing.Timer debounce;
    private boolean updating;
    private int seq;
    private WalletRow current;

    public WalletScreen() {
        setLayout(new BorderLayout());
        ledger = new WalletLedgerPanel(false, this::refreshCurrent);
        history = new WalletLedgerPanel(true, this::refreshCurrent);

        // ---- thẻ ví (trái)
        JPanel card = Panels.card(new BorderLayout());
        JPanel col = new PaymentUi.VPanel();
        search.putClientProperty("JTextField.placeholderText", "Tìm ví: mã ví, tên cư dân…");
        search.putClientProperty("JTextField.leadingIcon", Icons.get("magnifying-glass", 14, Theme.TEXT_DISABLED));
        search.putClientProperty("JTextField.showClearButton", true);
        search.setAlignmentX(Component.LEFT_ALIGNMENT);
        search.setMaximumSize(new Dimension(Integer.MAX_VALUE, Theme.CONTROL_HEIGHT));
        combo.setAlignmentX(Component.LEFT_ALIGNMENT);
        combo.setMaximumSize(new Dimension(Integer.MAX_VALUE, Theme.CONTROL_HEIGHT));
        combo.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean s, boolean f) {
                String t = v instanceof WalletRow ? ((WalletRow) v).walletCode() + " — " + ((WalletRow) v).residentName() : "";
                return super.getListCellRendererComponent(l, t, i, s, f);
            }
        });
        col.add(search);
        col.add(PaymentUi.gap(6));
        col.add(combo);
        searchHint.setAlignmentX(Component.LEFT_ALIGNMENT);
        col.add(searchHint);
        col.add(PaymentUi.gap(10));
        title.setAlignmentX(Component.LEFT_ALIGNMENT);
        col.add(title);
        col.add(PaymentUi.fieldLabel("Số dư"));
        balance.setAlignmentX(Component.LEFT_ALIGNMENT);
        col.add(balance);
        col.add(PaymentUi.gap(6));
        badgeHolder.setOpaque(false);
        badgeHolder.setAlignmentX(Component.LEFT_ALIGNMENT);
        col.add(badgeHolder);
        fields.setOpaque(false);
        fields.setLayout(new BoxLayout(fields, BoxLayout.Y_AXIS));
        fields.setAlignmentX(Component.LEFT_ALIGNMENT);
        col.add(fields);
        col.add(PaymentUi.gap(10));
        JPanel btns = new JPanel(new GridLayout(0, 1, 0, 8));
        btns.setOpaque(false);
        btns.setAlignmentX(Component.LEFT_ALIGNMENT);
        if (canTopup) btns.add(btnTopup);
        if (canPay) btns.add(btnPay);
        if (canCreate) btns.add(btnCreate);
        col.add(btns);
        col.add(PaymentUi.gap(6));
        col.add(PaymentUi.hint("Cơ sở dữ liệu là nguồn số dư; thanh toán mô phỏng nội khu, không phải giao dịch ngân hàng.", 220));
        card.add(PaymentUi.scroll(col), BorderLayout.CENTER);
        card.setPreferredSize(new Dimension(310, 100));

        JPanel walletTab = new JPanel(new BorderLayout(16, 0));
        walletTab.setOpaque(false);
        walletTab.setBorder(BorderFactory.createEmptyBorder(16, 0, 0, 0));
        walletTab.add(card, BorderLayout.WEST);
        walletTab.add(ledger, BorderLayout.CENTER);
        state = new StateView(walletTab);

        tabs.addTab("Ví cư dân", state);
        JPanel h = pad(history);
        tabs.addTab("Lịch sử giao dịch", h);
        tabs.addTab("Đối soát", pad(reconcile));
        add(tabs, BorderLayout.CENTER);

        btnTopup.addActionListener(e -> openTopup());
        btnPay.addActionListener(e -> openPayment());
        btnCreate.addActionListener(e -> openCreate(null));
        debounce = new javax.swing.Timer(300, e -> loadWallets(current == null ? null : current.walletId()));
        debounce.setRepeats(false);
        search.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { debounce.restart(); }
            @Override public void removeUpdate(DocumentEvent e) { debounce.restart(); }
            @Override public void changedUpdate(DocumentEvent e) { debounce.restart(); }
        });
        combo.addActionListener(e -> { if (!updating) select((WalletRow) combo.getSelectedItem()); });
        tabs.addChangeListener(e -> {
            String t = tabs.getTitleAt(tabs.getSelectedIndex());
            if ("Lịch sử giao dịch".equals(t)) history.reload(1);
            else if ("Đối soát".equals(t)) reconcile.reload();
        });
        renderWallet(null);
    }

    private static JPanel pad(JComponent c) {
        JPanel p = new JPanel(new BorderLayout());
        p.setOpaque(false);
        p.setBorder(BorderFactory.createEmptyBorder(16, 0, 0, 0));
        p.add(c, BorderLayout.CENTER);
        return p;
    }

    @Override public String title() { return "Ví & thanh toán"; }

    @Override public void onShow() { loadWallets(current == null ? null : current.walletId()); }

    // ------------------------------------------------------------------ nạp danh sách ví

    private void loadWallets(UUID keep) {
        final int my = ++seq;
        final String kw = search.getText().trim();
        if (current == null) state.showLoading("Đang tải ví…");
        Async.run(() -> wallets.search(kw.isEmpty() ? null : kw, null, 1, 100), (Page<WalletRow> p) -> {
            if (my != seq) return;
            List<WalletRow> list = p.items();
            if (list.isEmpty() && kw.isEmpty()) {
                current = null;
                ledger.setWallet(null);
                state.showEmpty("wallet", "Chưa có ví nào. Tạo ví cho cư dân để nạp tiền và thanh toán.", canCreate ? "Tạo ví" : null,
                        canCreate ? () -> openCreate(null) : null);
                return;
            }
            updating = true;
            try {
                combo.removeAllItems();
                for (WalletRow w : list) combo.addItem(w);
                WalletRow pick = null;
                for (WalletRow w : list) if (keep != null && w.walletId().equals(keep)) pick = w;
                if (pick == null && !list.isEmpty()) pick = list.get(0);
                if (pick != null) combo.setSelectedItem(pick);
            } finally { updating = false; }
            searchHint.setText(list.isEmpty() ? "Không tìm thấy ví phù hợp." : list.size() + " ví");
            state.showContent();
            WalletRow sel = (WalletRow) combo.getSelectedItem();
            if (sel == null) { current = null; renderWallet(null); ledger.setWallet(null); return; }
            boolean changed = current == null || !current.walletId().equals(sel.walletId());
            current = sel;
            renderWallet(sel);
            if (changed) ledger.setWallet(sel.walletId()); else ledger.reload();
        }, err -> { if (my == seq) state.showError(err, () -> loadWallets(keep)); });
    }

    private void select(WalletRow w) {
        if (w == null) return;
        current = w;
        renderWallet(w);
        ledger.setWallet(w.walletId());
    }

    /** Nạp lại ví đang chọn (sau nạp tiền/thanh toán/đảo) để số dư luôn lấy từ DB. */
    private void refreshCurrent() {
        if (current == null) return;
        UUID id = current.walletId();
        Async.run(() -> wallets.get(id), (WalletRow w) -> {
            if (current == null || !current.walletId().equals(id)) return;
            current = w;
            updating = true;
            try {
                for (int i = 0; i < combo.getItemCount(); i++) if (combo.getItemAt(i).walletId().equals(id)) { combo.removeItemAt(i); combo.insertItemAt(w, i); combo.setSelectedIndex(i); break; }
            } finally { updating = false; }
            renderWallet(w);
        }, err -> Toaster.error(this, err.getMessage()));
    }

    private static JComponent cell(String label, String value) {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.add(PaymentUi.fieldLabel(label));
        p.add(PaymentUi.fieldValue(value, 0));
        return p;
    }

    private void renderWallet(WalletRow w) {
        fields.removeAll();
        badgeHolder.removeAll();
        if (w == null) {
            title.setText("Ví cư dân");
            balance.setText("—");
        } else {
            title.setText("Ví: " + w.residentName());
            balance.setText(w.balanceText());
            badgeHolder.add(PaymentUi.badge(w.status()));
            JPanel two = new JPanel(new GridLayout(1, 2, 12, 0));
            two.setOpaque(false);
            two.setAlignmentX(Component.LEFT_ALIGNMENT);
            two.add(cell("Mã ví", w.walletCode()));
            two.add(cell("Tiền tệ", w.currency()));
            fields.add(two);
            fields.add(PaymentUi.fieldLabel("Cư dân"));
            fields.add(PaymentUi.fieldValue(w.residentCode() + (w.apartmentCode() == null ? "" : " • căn " + w.apartmentCode()), 250));
            fields.add(PaymentUi.fieldLabel("Cập nhật"));
            fields.add(PaymentUi.fieldValue(PaymentUi.dateTimeFull(w.updatedAt()), 0));
        }
        boolean ok = w != null && w.active();
        btnTopup.setEnabled(ok);
        btnPay.setEnabled(ok);
        btnTopup.setToolTipText(ok || w == null ? null : "Ví không ở trạng thái ACTIVE");
        btnPay.setToolTipText(btnTopup.getToolTipText());
        fields.revalidate();
        fields.repaint();
        badgeHolder.revalidate();
    }

    // ------------------------------------------------------------------ thao tác

    private void openTopup() {
        if (current == null || !canTopup) return;
        WalletTopupDialog d = new WalletTopupDialog(this, topup, current);
        if (d.showDialog() && d.result() != null) {
            var r = d.result();
            Toaster.success(this, r.duplicate() ? "Giao dịch nạp đã được xử lý trước đó (không ghi lần hai)." : "Đã nạp " + r.transaction().amountText().substring(1) + ". Số dư mới: "
                    + com.smartresident.wallet.model.Money.format(r.balanceAfter(), current.currency()));
            refreshCurrent();
            ledger.setWallet(current.walletId());
            new WalletReceiptDialog(this, "Biên nhận nạp tiền", r.transaction().txCode() + (r.duplicate() ? " (đã xử lý trước đó)" : ""), r.receipt().toText()).showDialog();
        }
    }

    private void openPayment() {
        if (current == null || !canPay) return;
        // lấy số dư mới nhất từ DB trước khi mở wizard
        final UUID id = current.walletId();
        Async.run(this, () -> wallets.get(id), w -> {
            PaymentWizardDialog d = new PaymentWizardDialog(this, payment, w, this::onPaymentResult);
            d.showDialog();
            refreshCurrent();
            ledger.setWallet(id);
        });
    }

    private void onPaymentResult(PaymentResult r) {
        String m = r.duplicate() ? "Giao dịch " + r.transactionCode() + " đã xử lý trước đó (không trừ lần hai)."
                : r.approved() ? "Thanh toán " + r.transactionCode() + " thành công." : "Thanh toán " + r.transactionCode() + " " + r.status() + ".";
        if (r.approved()) Toaster.success(this, m); else Toaster.warn(this, m);
        refreshCurrent();
    }

    private void openCreate(String presetCode) {
        if (!canCreate) return;
        WalletCreateDialog d = new WalletCreateDialog(this, wallets, presetCode);
        if (d.showDialog() && d.result() != null) {
            Toaster.success(this, "Đã tạo ví " + d.result().walletCode() + " cho " + d.result().residentName());
            search.setText("");
            loadWallets(d.result().walletId());
        }
    }

    // ------------------------------------------------------------------ ảnh chụp / kiểm thử

    /** Biến thể: "history", "reconcile", "topup-dialog", "payment-dialog", "create-dialog". */
    public Object shotVariant(String variant) {
        switch (variant) {
            case "history": tabs.setSelectedIndex(1); return null;
            case "reconcile": tabs.setSelectedIndex(2); return null;
            case "topup-dialog": {
                if (current == null) return null;
                WalletTopupDialog d = new WalletTopupDialog(this, topup, current);
                d.prepare();
                d.prefill("500000");
                return d;
            }
            case "payment-dialog": {
                if (current == null) return null;
                PaymentWizardDialog d = new PaymentWizardDialog(this, payment, current, null);
                d.prepare();
                d.fill("NHA-HANG-A", "Nhà hàng Sảnh A", "Bữa tối tại Sảnh A", "860000");
                return d;
            }
            case "create-dialog": return new WalletCreateDialog(this, wallets, null).prepare();
            default: return null;
        }
    }

    WalletRow currentWallet() { return current; }
}
