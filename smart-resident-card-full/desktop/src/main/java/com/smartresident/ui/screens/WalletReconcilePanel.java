package com.smartresident.ui.screens;

import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.DataTable;
import com.smartresident.ui.components.KpiCard;
import com.smartresident.ui.components.StateView;
import com.smartresident.ui.components.StatusBadge;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;
import com.smartresident.wallet.model.Money;
import com.smartresident.wallet.model.Reconciliation;
import com.smartresident.wallet.service.LedgerService;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/** Khối "Đối soát" (FR-20): tổng số dư ví so với tổng sổ cái, badge KHỚP / LỆCH và danh sách ví lệch. */
final class WalletReconcilePanel extends JPanel {
    private final LedgerService svc = new LedgerService();
    private final KpiCard kWallets = new KpiCard("Số ví", "—");
    private final KpiCard kBalance = new KpiCard("Tổng số dư các ví", "—");
    private final KpiCard kLedger = new KpiCard("Tổng theo sổ cái", "—");
    private final KpiCard kDiff = new KpiCard("Chênh lệch", "—");
    private final JPanel badgeHolder = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
    private final DataTable table = new DataTable("Ví", "Cư dân", "Số dư ví", "Tổng sổ cái", "Chênh lệch", "Trạng thái ví");
    private final StateView state;
    private int seq;

    WalletReconcilePanel() {
        super(new BorderLayout(0, 16));
        setOpaque(false);
        JPanel kpis = new JPanel(new GridLayout(1, 4, 16, 0));
        kpis.setOpaque(false);
        kpis.add(kWallets);
        kpis.add(kBalance);
        kpis.add(kLedger);
        kpis.add(kDiff);
        JPanel head = new JPanel(new BorderLayout(0, 12));
        head.setOpaque(false);
        JPanel bar = new JPanel(new BorderLayout());
        bar.setOpaque(false);
        badgeHolder.setOpaque(false);
        JPanel l = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 0));
        l.setOpaque(false);
        l.add(Theme.label("Kết quả đối soát:", Theme.FONT_LABEL_BOLD, Theme.TEXT));
        l.add(badgeHolder);
        bar.add(l, BorderLayout.WEST);
        JButton run = Buttons.secondary("Chạy đối soát", "arrows-rotate");
        run.addActionListener(e -> reload());
        bar.add(run, BorderLayout.EAST);
        head.add(bar, BorderLayout.NORTH);
        head.add(kpis, BorderLayout.CENTER);
        add(head, BorderLayout.NORTH);
        table.setEmptyText("Tất cả ví khớp sổ cái");
        state = new StateView(table);
        add(state, BorderLayout.CENTER);
    }

    void reload() {
        final int my = ++seq;
        state.showLoading("Đang đối soát sổ cái…");
        Async.run(svc::reconciliation, (Reconciliation r) -> {
            if (my != seq) return;
            kWallets.setValue(String.valueOf(r.walletCount()));
            kBalance.setValue(Money.format(r.totalBalance()));
            kLedger.setValue(Money.format(r.totalLedger()));
            kDiff.setValue(Money.format(r.totalDiff()));
            badgeHolder.removeAll();
            badgeHolder.add(r.ok() ? new StatusBadge("KHỚP", Theme.Tone.SUCCESS) : new StatusBadge("LỆCH " + r.mismatches().size() + " VÍ", Theme.Tone.DANGER));
            badgeHolder.revalidate();
            badgeHolder.repaint();
            List<Object[]> rows = new ArrayList<>();
            for (Reconciliation.Row w : r.mismatches()) {
                rows.add(new Object[]{w.walletCode(), w.residentName(), Money.format(w.balance(), w.currency()), Money.format(w.ledgerSum(), w.currency()),
                        Money.format(w.diff(), w.currency()), w.status()});
            }
            PaymentUi.setRows(table, rows, 5);
            if (r.ok()) state.showEmpty("circle-check", "Tất cả " + r.walletCount() + " ví khớp với sổ cái.", null, null);
            else state.showContent();
        }, err -> { if (my == seq) state.showError(err, this::reload); });
    }
}
