package com.smartresident.ui.screens;

import com.smartresident.error.AppException;
import com.smartresident.report.model.DashboardKpis;
import com.smartresident.report.model.DayPoint;
import com.smartresident.report.model.RecentTransaction;
import com.smartresident.report.model.UpcomingBooking;
import com.smartresident.report.service.DashboardService;
import com.smartresident.security.Session;
import com.smartresident.ui.components.BarChart;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.DonutChart;
import com.smartresident.ui.components.DataTable;
import com.smartresident.ui.components.KpiCard;
import com.smartresident.ui.components.Panels;
import com.smartresident.ui.components.StateView;
import com.smartresident.ui.components.Toaster;
import com.smartresident.ui.shell.MainFrame;
import com.smartresident.ui.shell.NavItem;
import com.smartresident.ui.shell.ScreenPanel;
import com.smartresident.ui.theme.Icons;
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
import java.util.Map;

/**
 * UI-02 Dashboard (FR-25): banner chào + lối tắt, hàng KPI (icon + so sánh hôm qua), biểu đồ (booking quanh hôm nay,
 * thu/chi ví 7 ngày, trạng thái thẻ), "Booking sắp tới" + "Giao dịch gần đây". Khối nào người dùng không đủ quyền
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
            new KpiCard("Cư dân hoạt động", "—", "users", Theme.PRIMARY),
            new KpiCard("Thẻ hoạt động/khóa", "—", "id-card", Theme.SUCCESS),
            new KpiCard("Booking hôm nay", "—", "calendar-check", Theme.hex("#7C3AED")),
            new KpiCard("Giao dịch hôm nay", "—", "wallet", Theme.hex("#0891B2")),
            new KpiCard("Bưu phẩm chờ nhận", "—", "box", Theme.WARNING)};
    private final JPanel kpiRow = Panels.transparent(new GridLayout(1, MIN_KPI_COLUMNS, Theme.SP_L, 0));
    private final JPanel chartsRow = Panels.transparent(new GridBagLayout());
    private final JPanel lower = Panels.transparent(new GridLayout(1, 1, Theme.SP_L, 0));
    private final BarChart bookingChart = new BarChart()
            .setSeries(new String[]{"Booking"}, new Color[]{Theme.hex("#7C3AED")});
    private final BarChart walletChart = new BarChart()
            .setSeries(new String[]{"Tiền vào", "Tiền ra"}, new Color[]{Theme.SUCCESS, Theme.hex("#F59E0B")})
            .setFormat(BarChart::compactMoney, v -> String.format(Locale.US, "%,.0f ₫", v));
    private final DonutChart cardDonut = new DonutChart();
    private final JPanel bookingChartCard = chartCard("Booking quanh hôm nay", "3 ngày trước – 3 ngày tới", bookingChart, null);
    private final JPanel walletChartCard = chartCard("Thu / chi ví", "7 ngày gần nhất (giao dịch APPROVED)", walletChart,
            legend(new String[]{"Vào", "Ra"}, new Color[]{Theme.SUCCESS, Theme.hex("#F59E0B")}));
    private final JPanel cardChartCard = chartCard("Trạng thái thẻ", "Tất cả thẻ trong hệ thống", cardDonut, null);
    private final Hero hero = new Hero();
    private final Block bookings = new Block("Booking sắp tới", NavItem.BOOKINGS, "Không có booking sắp tới",
            new DataTable("Mã", "Cư dân", "Tiện ích", "Giờ", "Trạng thái").statusColumns(4).columnWidths(66, 110, 95, 135, 105));
    private final Block transactions = new Block("Giao dịch gần đây", NavItem.WALLET, "Chưa có giao dịch",
            new DataTable("Mã GD", "Loại", "Số tiền", "Thời gian", "Trạng thái").statusColumns(4).columnWidths(80, 80, 120, 85, 105));
    private final JPanel noDetail = infoCard();
    private final Timer timer = new Timer(AUTO_REFRESH_MS, e -> autoRefresh());
    private boolean loading;
    private boolean hasData;

    public DashboardScreen() {
        // KHÔNG đặt JScrollPane riêng ở đây: MainFrame đã bọc mọi màn trong một khung cuộn; khung cuộn lồng nhau sẽ nuốt con lăn chuột.
        JPanel stack = Panels.transparent(null);
        stack.setLayout(new BoxLayout(stack, BoxLayout.Y_AXIS));   // mỗi hàng giữ đúng chiều cao ưa thích
        stack.add(fixedHeight(kpiRow, Theme.SP_L));
        stack.add(fixedHeight(chartsRow, Theme.SP_L));
        stack.add(fixedHeight(lower, 0));

        JPanel content = Panels.transparent(new BorderLayout(0, Theme.SP_L));
        content.add(hero, BorderLayout.NORTH);
        content.add(stack, BorderLayout.CENTER);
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

    /** Bọc một hàng: rộng theo khung, cao đúng bằng chiều cao ưa thích (không bị co khi khung thấp — cuộn thay vì ép), cách dưới {@code gap}px. */
    private static JPanel fixedHeight(JComponent row, int gap) {
        JPanel p = new JPanel(new BorderLayout()) {
            @Override public Dimension getMinimumSize() { return getPreferredSize(); }
            @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }
        };
        p.setOpaque(false);
        p.setBorder(BorderFactory.createEmptyBorder(0, 0, gap, 0));
        p.add(row, BorderLayout.CENTER);
        return p;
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
        Async.run(service::bookingTrend, v -> { r.bookingTrend = v; done(r, manual, silent, first); },
                e -> { r.fail(e); done(r, manual, silent, first); });
        Async.run(service::walletTrend, v -> { r.walletTrend = v; done(r, manual, silent, first); },
                e -> { r.fail(e); done(r, manual, silent, first); });
        Async.run(service::cardStatusBreakdown, v -> { r.cardStatus = v; done(r, manual, silent, first); },
                e -> { r.fail(e); done(r, manual, silent, first); });
    }

    private static final class Result {
        DashboardKpis kpis;
        List<UpcomingBooking> upcoming;
        List<RecentTransaction> recent;
        List<DayPoint> bookingTrend, walletTrend;
        Map<String, Long> cardStatus;
        AppException error;
        int pending = 6;

        void fail(AppException e) { if (error == null) error = e; }
    }

    private void done(Result r, boolean manual, boolean silent, boolean first) {
        if (--r.pending > 0) return;
        loading = false;
        Buttons.busy(refresh, false, null);
        if (r.error != null) {
            if (hasData) {
                updated.setText("Làm mới thất bại lúc " + LocalTime.now().format(HMS));
                updated.setForeground(Theme.hex("#FECACA"));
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
        applyHints(k, r);
        applyCharts(r);
        hero.update(k, canOpen(NavItem.CARDS), canOpen(NavItem.BOOKINGS), canOpen(NavItem.WALLET), canOpen(NavItem.PARCELS), canOpen(NavItem.RESIDENTS));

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
        updated.setForeground(HERO_SUB);

        if (visible.isEmpty() && blocks.isEmpty() && !chartsRow.isVisible()) {
            state.showEmpty("gauge", "Chưa có số liệu nào phù hợp với quyền của bạn.", null, null);
        } else {
            state.showContent();
        }
        revalidate();
        repaint();
    }

    // ------------------------------------------------------------------ ghi chú KPI + biểu đồ

    private void applyHints(DashboardKpis k, Result r) {
        kpiCards[0].setHint(k.residentsActive() == null ? null : "Trạng thái ACTIVE", null);
        if (k.cardsBlocked() != null) {
            kpiCards[1].setHint(k.cardsBlocked() > 0 ? k.cardsBlocked() + " thẻ đang bị khóa" : "Không có thẻ bị khóa",
                    k.cardsBlocked() > 0 ? Theme.DANGER : Theme.SUCCESS);
        }
        String bk = null;
        Color bkColor = null;
        if (r.bookingTrend != null && r.bookingTrend.size() >= 4) {
            long today = Math.round(r.bookingTrend.get(3).a()), yesterday = Math.round(r.bookingTrend.get(2).a());
            long diff = today - yesterday;
            bk = diff > 0 ? "▲ " + diff + " so với hôm qua" : diff < 0 ? "▼ " + (-diff) + " so với hôm qua" : "Bằng hôm qua";
            bkColor = diff > 0 ? Theme.SUCCESS : diff < 0 ? Theme.WARNING : null;
        }
        kpiCards[2].setHint(bk, bkColor);
        String tx = null;
        Color txColor = null;
        if (r.walletTrend != null && !r.walletTrend.isEmpty()) {
            DayPoint t = r.walletTrend.get(r.walletTrend.size() - 1);
            double net = t.a() - t.b();
            tx = "Ròng " + (net > 0 ? "+" : net < 0 ? "−" : "") + com.smartresident.ui.components.BarChart.compactMoney(Math.abs(net)) + " ₫";
            txColor = net > 0 ? Theme.SUCCESS : net < 0 ? Theme.DANGER : null;
        }
        kpiCards[3].setHint(tx, txColor);
        kpiCards[4].setHint(k.parcelsPending() == null ? null : k.parcelsPending() > 0 ? "Cần bàn giao" : "Đã giao hết",
                k.parcelsPending() != null && k.parcelsPending() > 0 ? Theme.WARNING : Theme.SUCCESS);
    }

    private void applyCharts(Result r) {
        chartsRow.removeAll();
        List<JComponent> cards = new ArrayList<>();
        List<Double> weights = new ArrayList<>();
        if (r.bookingTrend != null) {
            List<String> lb = new ArrayList<>();
            double[][] v = new double[1][r.bookingTrend.size()];
            int hl = -1;
            for (int i = 0; i < r.bookingTrend.size(); i++) {
                DayPoint p = r.bookingTrend.get(i);
                lb.add(DAY.format(p.day()));
                v[0][i] = p.a();
                if (p.day().equals(LocalDate.now())) hl = i;
            }
            bookingChart.setData(lb, v, hl);
            cards.add(bookingChartCard); weights.add(0.36);
        }
        if (r.walletTrend != null) {
            List<String> lb = new ArrayList<>();
            double[][] v = new double[2][r.walletTrend.size()];
            int hl = -1;
            for (int i = 0; i < r.walletTrend.size(); i++) {
                DayPoint p = r.walletTrend.get(i);
                lb.add(DAY.format(p.day()));
                v[0][i] = p.a();
                v[1][i] = p.b();
                if (p.day().equals(LocalDate.now())) hl = i;
            }
            walletChart.setData(lb, v, hl);
            cards.add(walletChartCard); weights.add(0.40);
        }
        if (r.cardStatus != null) {
            List<DonutChart.Slice> slices = new ArrayList<>();
            for (Map.Entry<String, Long> e : r.cardStatus.entrySet())
                slices.add(new DonutChart.Slice(cardStatusLabel(e.getKey()), e.getValue(), cardStatusColor(e.getKey())));
            cardDonut.setData(slices, "thẻ");
            cards.add(cardChartCard); weights.add(0.24);
        }
        GridBagConstraints gc = new GridBagConstraints();
        gc.fill = GridBagConstraints.BOTH;
        gc.weighty = 1;
        double sum = weights.stream().mapToDouble(Double::doubleValue).sum();
        for (int i = 0; i < cards.size(); i++) {
            gc.gridx = i;
            gc.weightx = weights.get(i) / sum;
            gc.insets = new Insets(0, i == 0 ? 0 : Theme.SP_L, 0, 0);
            chartsRow.add(cards.get(i), gc);
        }
        chartsRow.setVisible(!cards.isEmpty());
    }

    private static String cardStatusLabel(String s) {
        return switch (s) {
            case "ACTIVE" -> "Hoạt động";
            case "BLOCKED" -> "Bị khóa";
            case "PENDING" -> "Chờ kích hoạt";
            case "PREPARING" -> "Đang chuẩn bị";
            case "REVOKED" -> "Đã thu hồi";
            case "PERSONALIZATION_FAILED" -> "Cá thể hóa lỗi";
            default -> s;
        };
    }

    private static Color cardStatusColor(String s) {
        return switch (s) {
            case "ACTIVE" -> Theme.SUCCESS;
            case "BLOCKED" -> Theme.DANGER;
            case "PENDING" -> Theme.WARNING;
            case "PREPARING" -> Theme.PRIMARY;
            case "REVOKED" -> Theme.NEUTRAL;
            default -> Theme.hex("#9F1239");
        };
    }

    private static JPanel chartCard(String title, String subtitle, JComponent chart, JComponent headRight) {
        JPanel card = Panels.card(new BorderLayout(0, Theme.SP_M));
        JPanel head = Panels.transparent(new BorderLayout());
        JPanel titles = Panels.transparent(new GridLayout(2, 1, 0, 2));
        titles.add(Panels.section(title));
        titles.add(Theme.label(subtitle, Theme.FONT_SMALL, Theme.TEXT_SECONDARY));
        head.add(titles, BorderLayout.WEST);
        if (headRight != null) head.add(headRight, BorderLayout.EAST);
        card.add(head, BorderLayout.NORTH);
        chart.setPreferredSize(new Dimension(220, 176));
        card.add(chart, BorderLayout.CENTER);
        return card;
    }

    private static JComponent legend(String[] names, Color[] colors) {
        JPanel p = Panels.transparent(new FlowLayout(FlowLayout.RIGHT, 10, 2));
        for (int i = 0; i < names.length; i++) {
            final Color c = colors[i];
            JLabel l = Theme.label(names[i], Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
            l.setIcon(new Icon() {
                @Override public void paintIcon(Component cmp, Graphics g, int x, int y) {
                    Graphics2D g2 = (Graphics2D) g.create();
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g2.setColor(c);
                    g2.fillRoundRect(x, y + 1, 10, 10, 4, 4);
                    g2.dispose();
                }
                @Override public int getIconWidth() { return 10; }
                @Override public int getIconHeight() { return 12; }
            });
            l.setIconTextGap(5);
            p.add(l);
        }
        return p;
    }

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM");
    private static final String[] WEEKDAY = {"Thứ hai", "Thứ ba", "Thứ tư", "Thứ năm", "Thứ sáu", "Thứ bảy", "Chủ nhật"};
    private static final Color HERO_SUB = new Color(255, 255, 255, 190);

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

    // ------------------------------------------------------------------ banner chào + lối tắt

    private final class Hero extends JPanel {
        private final JLabel greeting = Theme.label(" ", Theme.font(22, Font.BOLD), Color.WHITE);
        private final JLabel sub = Theme.label(" ", Theme.FONT_LABEL, HERO_SUB);
        private final JLabel summary = Theme.label(" ", Theme.FONT_BODY, new Color(255, 255, 255, 160));
        private final JPanel actions = Panels.transparent(new FlowLayout(FlowLayout.RIGHT, Theme.SP_S, 0));

        Hero() {
            super(new BorderLayout(Theme.SP_L, 0));
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder(18, 24, 18, 20));
            JPanel left = Panels.transparent(null);
            left.setLayout(new BoxLayout(left, BoxLayout.Y_AXIS));
            for (JLabel l : new JLabel[]{greeting, sub, summary}) { l.setAlignmentX(LEFT_ALIGNMENT); left.add(l); }
            left.add(Box.createVerticalGlue());
            sub.setBorder(BorderFactory.createEmptyBorder(4, 0, 2, 0));
            add(left, BorderLayout.CENTER);

            refresh.setIcon(Icons.get("arrows-rotate", 14, Color.WHITE));
            refresh.putClientProperty("FlatLaf.style", "background:#FFFFFF33;foreground:#FFFFFF;borderColor:#FFFFFF77;"
                    + "hoverBackground:#FFFFFF55;pressedBackground:#FFFFFF77;hoverBorderColor:#FFFFFFAA;focusWidth:0;disabledBackground:#FFFFFF22;"
                    + "disabledText:#FFFFFFAA");
            refresh.setForeground(Color.WHITE);
            JPanel right = Panels.transparent(new BorderLayout(0, Theme.SP_S));
            right.add(actions, BorderLayout.NORTH);
            JPanel stamp = Panels.transparent(new FlowLayout(FlowLayout.RIGHT, 0, 0));
            updated.setFont(Theme.FONT_SMALL);
            updated.setForeground(HERO_SUB);
            stamp.add(updated);
            right.add(stamp, BorderLayout.SOUTH);
            add(right, BorderLayout.EAST);
        }

        @Override public Dimension getPreferredSize() { return new Dimension(super.getPreferredSize().width, 104); }

        void update(DashboardKpis k, boolean cards, boolean bookingsOk, boolean wallet, boolean parcels, boolean residents) {
            Session s = Session.current();
            String name = s == null ? "" : s.fullName();
            greeting.setText("Xin chào" + (name == null || name.isBlank() ? "" : ", " + name));
            LocalDate today = LocalDate.now();
            sub.setText(WEEKDAY[today.getDayOfWeek().getValue() - 1] + ", " + today.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))
                    + (s == null ? "" : "  •  " + s.role().label()));
            List<String> parts = new ArrayList<>();
            if (k.bookingsToday() != null) parts.add(k.bookingsToday() + " booking");
            if (k.transactionsToday() != null) parts.add(k.transactionsToday() + " giao dịch");
            if (k.parcelsPending() != null) parts.add(k.parcelsPending() + " bưu phẩm chờ nhận");
            summary.setText(parts.isEmpty() ? "Chúc bạn một ngày làm việc hiệu quả." : "Hôm nay: " + String.join("  ·  ", parts));

            actions.removeAll();
            int shown = 0;
            if (cards && shown < 4) { actions.add(quick("Cấp thẻ", "id-card", NavItem.CARDS)); shown++; }
            if (bookingsOk && shown < 4) { actions.add(quick("Đặt lịch", "calendar-check", NavItem.BOOKINGS)); shown++; }
            if (wallet && shown < 4) { actions.add(quick("Nạp ví", "wallet", NavItem.WALLET)); shown++; }
            if (parcels && shown < 4) { actions.add(quick("Bưu phẩm", "box", NavItem.PARCELS)); shown++; }
            if (residents && shown < 4) { actions.add(quick("Cư dân", "users", NavItem.RESIDENTS)); shown++; }
            actions.add(refresh);
            actions.revalidate();
            actions.repaint();
        }

        private JButton quick(String text, String icon, NavItem target) {
            JButton b = new JButton(text, Icons.get(icon, 14, Color.WHITE)) {
                @Override protected void paintComponent(Graphics g) {
                    Graphics2D g2 = (Graphics2D) g.create();
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    int a = getModel().isPressed() ? 120 : getModel().isRollover() ? 85 : 51;
                    g2.setColor(new Color(255, 255, 255, a));
                    g2.fillRoundRect(0, 0, getWidth(), getHeight(), 12, 12);
                    g2.setColor(new Color(255, 255, 255, 110));
                    g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 12, 12);
                    g2.dispose();
                    super.paintComponent(g);
                }
            };
            b.setForeground(Color.WHITE);
            b.setFont(Theme.FONT_LABEL);
            b.setOpaque(false);
            b.setContentAreaFilled(false);
            b.setBorderPainted(false);
            b.setFocusPainted(false);
            b.setIconTextGap(7);
            b.setRolloverEnabled(true);
            b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            b.putClientProperty("FlatLaf.style", "margin:7,12,7,12;focusWidth:0");
            b.addActionListener(e -> open(target));
            return b;
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int w = getWidth(), h = getHeight();
            Shape box = new java.awt.geom.RoundRectangle2D.Float(0, 0, w, h, 18, 18);
            g2.setPaint(new LinearGradientPaint(0, 0, w, h, new float[]{0f, 0.55f, 1f},
                    new Color[]{Theme.hex("#1E3A8A"), Theme.hex("#2563EB"), Theme.hex("#4F46E5")}));
            g2.fill(box);
            g2.clip(box);
            g2.setColor(new Color(255, 255, 255, 20));
            g2.fillOval(w - 260, -120, 340, 340);
            g2.setColor(new Color(255, 255, 255, 14));
            g2.fillOval(w / 2 - 80, h - 40, 260, 260);
            g2.setColor(new Color(255, 255, 255, 38));
            g2.setStroke(new BasicStroke(1.4f));
            g2.drawOval(w - 190, -60, 240, 240);
            g2.dispose();
        }
    }

    // ------------------------------------------------------------------ một khối danh sách (card + bảng + "Xem tất cả")

    private final class Block {
        final JPanel card = Panels.card(new BorderLayout(0, Theme.SP_M));
        final DataTable table;
        final JButton link = Buttons.text("Xem tất cả");
        final NavItem target;

        Block(String title, NavItem target, String emptyText, DataTable table) {
            this.table = table;
            table.wheelToParent();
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
