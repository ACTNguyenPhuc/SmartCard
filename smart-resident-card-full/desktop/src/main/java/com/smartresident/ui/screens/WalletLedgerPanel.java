package com.smartresident.ui.screens;

import com.smartresident.db.Page;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.DataTable;
import com.smartresident.ui.components.Dialogs;
import com.smartresident.ui.components.PaginationBar;
import com.smartresident.ui.components.StateView;
import com.smartresident.ui.components.Toaster;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;
import com.smartresident.wallet.model.Receipt;
import com.smartresident.wallet.model.TransactionFilter;
import com.smartresident.wallet.model.TransactionRow;
import com.smartresident.wallet.service.LedgerService;

import javax.swing.*;
import java.awt.*;
import java.io.File;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Bảng sổ giao dịch (FR-20) + bộ lọc + phân trang + xuất CSV + biên nhận + đảo giao dịch (WALLET_REVERSE, lý do bắt buộc).
 * {@code global=false}: gắn với một ví (tab "Ví cư dân"); {@code global=true}: toàn bộ ví (tab "Lịch sử giao dịch") —
 * lọc quá rộng bị service từ chối (VALIDATION_ERROR) và message được hiển thị nguyên văn.
 */
final class WalletLedgerPanel extends JPanel {
    private static final int PAGE_SIZE = 8;
    private static final String ALL = "Tất cả";

    private final LedgerService svc = new LedgerService();
    private final boolean global;
    private final Runnable onChanged;
    private final boolean canReverse = Guard.can(Permission.WALLET_REVERSE);

    private final PaymentUi.DateField from = new PaymentUi.DateField();
    private final PaymentUi.DateField to = new PaymentUi.DateField();
    private final JComboBox<String> type = new JComboBox<>(new String[]{ALL, "TOPUP", "PAYMENT", "REVERSAL"});
    private final JComboBox<String> status = new JComboBox<>(new String[]{ALL, "APPROVED", "DECLINED", "REJECTED", "REVERSED"});
    private final JTextField keyword = new JTextField();
    private final DataTable table;
    private final PaginationBar pager = new PaginationBar().unit("giao dịch");
    private final StateView state;
    private final javax.swing.Timer debounce;
    private final int actionCol, statusCol;
    private UUID walletId;
    private int seq;

    WalletLedgerPanel(boolean global, Runnable onChanged) {
        super(new BorderLayout(0, 16));
        this.global = global;
        this.onChanged = onChanged == null ? () -> {} : onChanged;
        setOpaque(false);

        String[] cols = global
                ? new String[]{"Mã GD", "Thời gian", "Ví / cư dân", "Loại", "Số tiền", "Số dư sau", "Trạng thái", "Thao tác"}
                : new String[]{"Mã GD", "Thời gian", "Loại", "Số tiền", "Số dư sau", "Trạng thái", "Thao tác"};
        table = new DataTable(cols);
        actionCol = cols.length - 1;
        statusCol = cols.length - 2;
        if (global) table.columnWidths(80, 90, 160, 80, 100, 100, 90, 110);
        else table.columnWidths(80, 90, 80, 100, 100, 95, 110);
        table.actionColumn(actionCol, row -> labels((TransactionRow) row[actionCol]), (row, label) -> onAction((TransactionRow) row[actionCol], label));
        table.setEmptyText("Không có giao dịch");

        // ---- bộ lọc
        JPanel filters = new JPanel(new BorderLayout());
        filters.setOpaque(false);
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 0));
        left.setOpaque(false);
        from.setPreferredSize(new Dimension(global ? 140 : 130, Theme.CONTROL_HEIGHT));
        to.setPreferredSize(new Dimension(global ? 140 : 130, Theme.CONTROL_HEIGHT));
        type.setPreferredSize(new Dimension(120, Theme.CONTROL_HEIGHT));
        status.setPreferredSize(new Dimension(120, Theme.CONTROL_HEIGHT));
        if (global) {
            keyword.putClientProperty("JTextField.placeholderText", "Mã GD, mã ví, cư dân…");
            keyword.putClientProperty("JTextField.showClearButton", true);
            keyword.setPreferredSize(new Dimension(210, Theme.CONTROL_HEIGHT));
            left.add(PaymentUi.labeled("Tìm kiếm", keyword));
        }
        left.add(PaymentUi.labeled("Từ ngày", from));
        left.add(PaymentUi.labeled("Đến ngày", to));
        left.add(PaymentUi.labeled("Loại", type));
        left.add(PaymentUi.labeled("Trạng thái", status));
        filters.add(left, BorderLayout.WEST);
        if (Guard.can(Permission.WALLET_VIEW) || Guard.can(Permission.FINANCE_REPORT)) {
            JButton export = Buttons.secondary("Xuất CSV", "file-csv");
            export.addActionListener(e -> exportCsv());
            JPanel rr = new JPanel(new BorderLayout());
            rr.setOpaque(false);
            rr.add(export, BorderLayout.SOUTH);
            filters.add(rr, BorderLayout.EAST);
        }
        add(filters, BorderLayout.NORTH);

        JPanel center = new JPanel(new BorderLayout(0, 8));
        center.setOpaque(false);
        center.add(table, BorderLayout.CENTER);
        pager.onPage(this::reload);
        center.add(pager, BorderLayout.SOUTH);
        state = new StateView(center);
        add(state, BorderLayout.CENTER);

        if (global) {
            LocalDate today = LocalDate.now();
            to.setValue(today);
            from.setValue(today.minusDays(30));
        }
        debounce = new javax.swing.Timer(300, e -> reload(1));
        debounce.setRepeats(false);
        from.onCommit(() -> reload(1));
        to.onCommit(() -> reload(1));
        type.addActionListener(e -> reload(1));
        status.addActionListener(e -> reload(1));
        keyword.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { debounce.restart(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { debounce.restart(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { debounce.restart(); }
        });
        if (!global) state.showEmpty("wallet", "Chọn một ví để xem giao dịch", null, null);
    }

    /** Gắn với một ví (chỉ cho global=false) và nạp trang 1. */
    void setWallet(UUID id) {
        this.walletId = id;
        if (id == null) { seq++; state.showEmpty("wallet", "Chọn một ví để xem giao dịch", null, null); return; }
        reload(1);
    }

    void reload() { reload(Math.max(1, pager.page())); }

    private TransactionFilter filter() {
        String t = type.getSelectedIndex() <= 0 ? null : (String) type.getSelectedItem();
        String s = status.getSelectedIndex() <= 0 ? null : (String) status.getSelectedItem();
        String kw = keyword.getText().trim();
        return new TransactionFilter(global ? null : walletId, null, kw.isEmpty() ? null : kw, t, s, from.value(), to.value());
    }

    void reload(int page) {
        if (!global && walletId == null) return;
        if (!from.isValidInput() || !to.isValidInput()) {
            state.showError("Ngày lọc không hợp lệ (định dạng dd/mm/yyyy).", null, null);
            return;
        }
        final int my = ++seq;
        state.showLoading("Đang tải giao dịch…");
        final TransactionFilter f = filter();
        Async.run(() -> svc.searchTransactions(f, page, PAGE_SIZE), (Page<TransactionRow> p) -> {
            if (my != seq) return;
            List<Object[]> rows = new ArrayList<>();
            for (TransactionRow t : p.items()) rows.add(row(t));
            pager.update(p.page(), p.pageSize(), p.total());
            if (p.total() == 0) { state.showEmpty("receipt", "Không có giao dịch phù hợp bộ lọc.", null, null); return; }
            PaymentUi.setRows(table, rows, statusCol);
            state.showContent();
        }, err -> { if (my == seq) state.showError(err, () -> reload(page)); });
    }

    private Object[] row(TransactionRow t) {
        String time = PaymentUi.dateTime(t.time());
        if (global) {
            return new Object[]{t.txCode(), time, t.walletCode() + " • " + t.residentName(), t.type(), t.amountText(), t.balanceAfterText(), t.status(), t};
        }
        return new Object[]{t.txCode(), time, t.type(), t.amountText(), t.balanceAfterText(), t.status(), t};
    }

    private String[] labels(TransactionRow t) {
        if (t.reversible() && canReverse) return new String[]{"Biên nhận", "Đảo"};
        return new String[]{"Biên nhận"};
    }

    private void onAction(TransactionRow t, String label) {
        if ("Biên nhận".equals(label)) showReceipt(t);
        else if ("Đảo".equals(label)) reverse(t);
    }

    // ------------------------------------------------------------------ biên nhận / đảo / xuất

    private void showReceipt(TransactionRow t) {
        Async.run(this, () -> svc.receipt(t.transactionId()), (Receipt r) ->
                new WalletReceiptDialog(this, "Biên nhận giao dịch", t.txCode(), r.toText()).showDialog());
    }

    private static final String[] REVERSE_REASONS = {"Nhập nhầm số tiền", "Cư dân yêu cầu hoàn", "Giao dịch trùng / lỗi", "OTHER"};

    private void reverse(TransactionRow t) {
        if (!canReverse) return;
        Dialogs.Reason r = Dialogs.reason(this, "Đảo giao dịch " + t.txCode(),
                "FR-20 • " + t.type() + " " + t.amountText() + " • " + t.walletCode() + " • " + t.residentName(),
                "Tạo giao dịch REVERSAL đối ứng; giao dịch gốc không bị sửa. Cần quyền WALLET_REVERSE, lý do được ghi audit.",
                "Đảo giao dịch", true, REVERSE_REASONS);
        if (r == null) return;
        String reason = r.note().isEmpty() ? r.reason() : r.reason() + ": " + r.note();
        Async.run(this, () -> svc.reverse(t.transactionId(), reason), rev -> {
            Toaster.success(this, "Đã đảo " + t.txCode() + " bằng giao dịch " + rev.txCode() + ". Số dư mới: " + rev.balanceAfterText());
            reload(pager.page());
            onChanged.run();
        });
    }

    private void exportCsv() {
        if (!global && walletId == null) return;
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("Xuất sổ giao dịch (CSV)");
        fc.setSelectedFile(new File("giao-dich-" + DateTimeFormatter.ofPattern("yyyyMMdd-HHmm").format(LocalDateTime.now()) + ".csv"));
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path path = fc.getSelectedFile().toPath();
        final TransactionFilter f = filter();
        Async.run(this, () -> svc.exportCsv(f, path), n -> Toaster.success(this, "Đã xuất " + n + " giao dịch ra " + path.getFileName()));
    }

    /** Dùng cho kiểm thử: dữ liệu hàng hiện tại. */
    int rowCount() { return table.rowCount(); }

    TransactionRow rowAt(int i) { return (TransactionRow) table.rowAt(i)[actionCol]; }

    /** Cho kiểm thử/ảnh chụp: đặt bộ lọc loại/trạng thái theo chỉ số. */
    void filterStatus(String s) { status.setSelectedItem(s); }
}
