package com.smartresident.ui.screens;

import com.smartresident.error.AppException;
import com.smartresident.report.model.DashboardKpis;
import com.smartresident.report.model.RecentTransaction;
import com.smartresident.report.model.UpcomingBooking;
import com.smartresident.report.service.DashboardService;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.DataTable;
import com.smartresident.ui.components.KpiCard;
import com.smartresident.ui.components.Panels;
import com.smartresident.ui.components.StateView;
import com.smartresident.ui.components.Toaster;
import com.smartresident.ui.shell.MainFrame;
import com.smartresident.ui.shell.NavItem;
import com.smartresident.ui.shell.ScreenPanel;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;

import javax.swing.*;
import java.awt.*;
import java.awt.event.HierarchyEvent;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * UI-02 Dashboard (FR-25): hàng KPI + "Booking sắp tới" + "Giao dịch gần đây". Khối nào người dùng không đủ quyền
 * (service trả null) thì bị ẩn, phần còn lại co giãn. Tự làm mới mỗi 60 giây khi màn đang hiển thị
 * (timer dừng khi rời màn hoặc khi gỡ khỏi cây component). Dữ liệu tải song song bằng {@link Async}.
 */
public class DashboardScreen extends ScreenPanel {
    private static final int AUTO_REFRESH_MS = 60_000;
    private static final int LIST_LIMIT = 6;
    private static final int MIN_KPI_COLUMNS = 4;
    private static final DateTimeFormatter HMS = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter DM_HM = DateTimeFormatter.ofPattern("dd/MM HH:mm");

    private final DashboardService service = new DashboardService();
    private final StateView state;
    private final JLabel updated = Theme.label(" ", Theme.FONT_BODY, Theme.TEXT_SECONDARY);
    private final JButton refresh = Buttons.secondary("Làm mới", "arrows-rotate");
    private final KpiCard[] kpiCards = {
            new KpiCard("Cư dân đang hoạt động", "—"),
            new KpiCard("Thẻ hoạt động / bị khóa", "—"),
            new KpiCard("Booking hôm nay", "—"),
            new KpiCard("Giao dịch hôm nay", "—"),
            new KpiCard("Bưu phẩm chờ nhận", "—")};
    private final JPanel kpiRow = Panels.transparent(new GridLayout(1, MIN_KPI_COLUMNS, Theme.SP_L, 0));
    private final JPanel lower = Panels.transparent(new GridLayout(1, 1, Theme.SP_L, 0));
    private final Block bookings = new Block("Booking sắp tới", NavItem.BOOKINGS, "Không có booking sắp tới",
            new DataTable("Mã", "Cư dân", "Tiện ích", "Giờ", "Trạng thái").statusColumns(4).columnWidths(66, 110, 95, 135, 105));
    private final Block transactions = new Block("Giao dịch gần đây", NavItem.WALLET, "Chưa có giao dịch",
            new DataTable("Mã GD", "Loại", "Số tiền", "Thời gian", "Trạng thái").statusColumns(4).columnWidths(80, 80, 120, 85, 105));
    private final JPanel noDetail = infoCard();
    private final Timer timer = new Timer(AUTO_REFRESH_MS, e -> autoRefresh());
    private boolean loading;
    private boolean hasData;

    public DashboardScreen() {
        JPanel content = Panels.transparent(new BorderLayout(0, Theme.SP_L));
        JPanel north = Panels.transparent(new BorderLayout(0, Theme.SP_L));
        north.add(toolbar(), BorderLayout.NORTH);
        north.add(kpiRow, BorderLayout.CENTER);
        content.add(north, BorderLayout.NORTH);
        content.add(lower, BorderLayout.CENTER);
        state = new StateView(content);
        add(state, BorderLayout.CENTER);

        timer.setRepeats(true);
        refresh.addActionListener(e -> load(true));
        // Dừng/bật timer theo việc màn có đang hiển thị (CardLayout ẩn màn khi chuyển mục khác)
        addHierarchyListener(e -> {
            if ((e.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0) {
                if (isShowing()) timer.start(); else timer.stop();
            }
        });
    }

    @Override public String title() { return "Dashboard"; }

    @Override public void onShow() {
        timer.restart();
        load(false);
    }

    @Override public void removeNotify() {
        timer.stop();
        super.removeNotify();
    }

    // ------------------------------------------------------------------ bố cục

    private JComponent toolbar() {
        JPanel bar = Panels.transparent(new FlowLayout(FlowLayout.RIGHT, Theme.SP_M, 0));
        bar.add(updated);
        bar.add(refresh);
        return bar;
    }

    private static JPanel infoCard() {
        JPanel p = Panels.card(new FlowLayout(FlowLayout.LEFT, Theme.SP_M, 0), Theme.SP_L);
        p.add(new JLabel(com.smartresident.ui.theme.Icons.get("circle-info", 18, Theme.PRIMARY)));
        p.add(Theme.label("Vai trò hiện tại chưa có khối thông tin chi tiết trên Dashboard. Hãy dùng menu bên trái để làm việc với các chức năng được phân quyền.",
                Theme.FONT_LABEL, Theme.TEXT_SECONDARY));
        return p;
    }

    // ------------------------------------------------------------------ nạp dữ liệu

    private void autoRefresh() {
        if (isShowing()) load(false, true);
    }

    private void load(boolean manual) { load(manual, false); }

    private void load(boolean manual, boolean silent) {
        if (loading) return;
        loading = true;
        boolean first = !hasData;
        if (first) state.showLoading("Đang tải dashboard…");
        Buttons.busy(refresh, true, "Đang tải…");

        final Result r = new Result();
        Async.run(service::kpis, v -> { r.kpis = v; done(r, manual, silent, first); },
                e -> { r.fail(e); done(r, manual, silent, first); });
        Async.run(() -> service.upcomingBookings(LIST_LIMIT), v -> { r.upcoming = v; done(r, manual, silent, first); },
                e -> { r.fail(e); done(r, manual, silent, first); });
        Async.run(() -> service.recentTransactions(LIST_LIMIT), v -> { r.recent = v; done(r, manual, silent, first); },
                e -> { r.fail(e); done(r, manual, silent, first); });
    }

    private static final class Result {
        DashboardKpis kpis;
        List<UpcomingBooking> upcoming;
        List<RecentTransaction> recent;
        AppException error;
        int pending = 3;

        void fail(AppException e) { if (error == null) error = e; }
    }

    private void done(Result r, boolean manual, boolean silent, boolean first) {
        if (--r.pending > 0) return;
        loading = false;
        Buttons.busy(refresh, false, null);
        if (r.error != null) {
            if (hasData) {
                updated.setText("Làm mới thất bại lúc " + LocalTime.now().format(HMS));
                updated.setForeground(Theme.DANGER);
                if (manual) Toaster.error(this, r.error.getMessage());
            } else {
                state.showError(r.error, () -> load(true));
            }
            return;
        }
        apply(r);
        hasData = true;
        if (manual && !silent) Toaster.success(this, "Đã làm mới Dashboard");
    }

    // ------------------------------------------------------------------ hiển thị

    private void apply(Result r) {
        DashboardKpis k = r.kpis;
        String[] values = {
                num(k.residentsActive()), k.cardsText(), num(k.bookingsToday()), num(k.transactionsToday()), num(k.parcelsPending())};
        List<KpiCard> visible = new ArrayList<>();
        for (int i = 0; i < kpiCards.length; i++) {
            if (values[i] != null) {
                kpiCards[i].setValue(values[i]);
                visible.add(kpiCards[i]);
            }
        }
        kpiRow.removeAll();
        int cols = Math.max(MIN_KPI_COLUMNS, visible.size());
        kpiRow.setLayout(new GridLayout(1, cols, Theme.SP_L, 0));
        for (KpiCard c : visible) kpiRow.add(c);
        for (int i = visible.size(); i < cols; i++) kpiRow.add(Panels.transparent(new BorderLayout()));
        kpiRow.setVisible(!visible.isEmpty());

        lower.removeAll();
        List<JComponent> blocks = new ArrayList<>();
        if (r.upcoming != null) {
            List<Object[]> rows = new ArrayList<>();
            for (UpcomingBooking b : r.upcoming)
                rows.add(new Object[]{b.bookingCode(), b.residentName(), b.facilityName(), b.timeLabel(), b.status()});
            bookings.show(rows, canOpen(bookings.target));
            blocks.add(bookings.card);
        }
        if (r.recent != null) {
            List<Object[]> rows = new ArrayList<>();
            for (RecentTransaction t : r.recent)
                rows.add(new Object[]{t.txCode(), t.type(), signedMoney(t.signedAmount()), when(t.createdAt()), t.status()});
            transactions.show(rows, canOpen(transactions.target));
            blocks.add(transactions.card);
        }
        if (blocks.isEmpty()) {
            lower.setLayout(new BorderLayout());
            // thẻ thông tin nằm sát trên, không kéo giãn hết chiều cao
            JPanel top = Panels.transparent(new BorderLayout());
            top.add(noDetail, BorderLayout.NORTH);
            lower.add(top, BorderLayout.CENTER);
        } else {
            // booking (5 cột, có cột giờ dài) rộng hơn giao dịch một chút; một khối thì chiếm hết
            lower.setLayout(new GridBagLayout());
            GridBagConstraints gc = new GridBagConstraints();
            gc.fill = GridBagConstraints.BOTH;
            gc.weighty = 1;
            for (int i = 0; i < blocks.size(); i++) {
                gc.gridx = i;
                gc.weightx = blocks.size() == 1 ? 1 : blocks.get(i) == bookings.card ? 0.54 : 0.46;
                gc.insets = new Insets(0, i == 0 ? 0 : Theme.SP_L, 0, 0);
                lower.add(blocks.get(i), gc);
            }
        }

        LocalDateTime at = k.queriedAt() == null ? LocalDateTime.now() : k.queriedAt();
        updated.setText("Cập nhật lúc " + at.format(HMS));
        updated.setForeground(Theme.TEXT_SECONDARY);

        if (visible.isEmpty() && blocks.isEmpty()) {
            state.showEmpty("gauge", "Chưa có số liệu nào phù hợp với quyền của bạn.", null, null);
        } else {
            state.showContent();
        }
        revalidate();
        repaint();
    }

    private static String num(Long v) { return v == null ? null : String.format(Locale.US, "%,d", v); }

    private static String when(LocalDateTime t) {
        if (t == null) return null;
        return t.toLocalDate().equals(LocalDate.now()) ? t.format(HM) : t.format(DM_HM);
    }

    /** "+500,000 ₫" / "-120,000 ₫" (VND không lẻ thì bỏ phần thập phân). */
    static String signedMoney(BigDecimal v) {
        if (v == null) return null;
        String sign = v.signum() < 0 ? "-" : "+";
        BigDecimal a = v.abs().stripTrailingZeros();
        String body = a.scale() <= 0 ? String.format(Locale.US, "%,d", a.toBigInteger())
                : String.format(Locale.US, "%,.2f", v.abs());
        return sign + body + " ₫";
    }

    // ------------------------------------------------------------------ điều hướng

    private MainFrame mainFrame() {
        Window w = SwingUtilities.getWindowAncestor(this);
        return w instanceof MainFrame ? (MainFrame) w : null;
    }

    private boolean canOpen(NavItem item) {
        MainFrame mf = mainFrame();
        return mf != null && mf.sidebar().has(item);
    }

    private void open(NavItem item) {
        MainFrame mf = mainFrame();
        if (mf != null) mf.showScreen(item);
    }

    // ------------------------------------------------------------------ một khối danh sách (card + bảng + "Xem tất cả")

    private final class Block {
        final JPanel card = Panels.card(new BorderLayout(0, Theme.SP_M));
        final DataTable table;
        final JButton link = Buttons.text("Xem tất cả");
        final NavItem target;

        Block(String title, NavItem target, String emptyText, DataTable table) {
            this.table = table;
            this.target = target;
            table.setEmptyText(emptyText);
            JPanel head = Panels.transparent(new BorderLayout());
            head.add(Panels.section(title), BorderLayout.WEST);
            link.setVisible(false);
            link.addActionListener(e -> open(target));
            head.add(link, BorderLayout.EAST);
            head.setPreferredSize(new Dimension(10, Theme.CONTROL_HEIGHT));
            JPanel body = Panels.transparent(new BorderLayout());
            body.add(table, BorderLayout.NORTH);   // bảng ôm theo số hàng, phần thừa của thẻ để trống như Figma
            card.add(head, BorderLayout.NORTH);
            card.add(body, BorderLayout.CENTER);
        }

        void show(List<Object[]> rows, boolean canOpenTarget) {
            table.setRows(rows);
            int shown = Math.max(rows.size(), 3);
            table.table().setPreferredScrollableViewportSize(new Dimension(100, shown * (Theme.ROW_HEIGHT + 1)));
            link.setVisible(canOpenTarget);
            table.revalidate();
        }
    }
}
