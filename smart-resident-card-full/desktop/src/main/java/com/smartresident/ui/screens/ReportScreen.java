package com.smartresident.ui.screens;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.report.model.ChartSeries;
import com.smartresident.report.model.ReportFilter;
import com.smartresident.report.model.ReportInfo;
import com.smartresident.report.model.ReportResult;
import com.smartresident.report.model.ReportType;
import com.smartresident.report.service.ReportService;
import com.smartresident.ui.components.Banner;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.DataTable;
import com.smartresident.ui.components.Dialogs;
import com.smartresident.ui.components.FormField;
import com.smartresident.ui.components.KpiCard;
import com.smartresident.ui.components.Panels;
import com.smartresident.ui.components.StateView;
import com.smartresident.ui.components.StatusBadge;
import com.smartresident.ui.components.Toaster;
import com.smartresident.ui.shell.ScreenPanel;
import com.smartresident.ui.theme.Icons;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;
import com.smartresident.ui.util.Html;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.TableCellRenderer;
import java.awt.*;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.ItemEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.File;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * UI-13 Báo cáo (FR-25): chọn loại báo cáo (theo quyền), khoảng ngày + nhóm theo, xem bảng + biểu đồ + chỉ số tổng hợp,
 * xuất CSV / HTML in được (người dùng "In → Lưu thành PDF" từ trình duyệt). Chưa chọn báo cáo: hiện các thẻ gợi ý để bấm chọn nhanh.
 */
public class ReportScreen extends ScreenPanel {
    private static final DateTimeFormatter D_IN = DateTimeFormatter.ofPattern("d/M/uuuu").withResolverStyle(ResolverStyle.STRICT);
    private static final DateTimeFormatter D_OUT = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter DT_OUT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss");
    private static final String[] PRESETS = {"Hôm nay", "7 ngày qua", "30 ngày qua", "Tháng này", "Tùy chọn"};
    private static final int PRESET_CUSTOM = 4;
    private static final String PLACEHOLDER = "— Chọn loại báo cáo —";
    private static final String CARD_PROMPT = "prompt", CARD_RESULT = "result";
    private static final String DASH = "—", VND = " \u20AB";

    private final ReportService service = new ReportService();

    // bộ lọc
    private final JComboBox<Object> typeBox = new JComboBox<>();
    private final JComboBox<String> presetBox = new JComboBox<>(PRESETS);
    private final JTextField fromText = dateField();
    private final JTextField toText = dateField();
    private final JComboBox<GroupOpt> groupBox = new JComboBox<>();
    private final JCheckBox mismatchOnly = new JCheckBox("Chỉ hiện ví lệch");
    private FormField typeField, presetField, fromField, toField, groupField;
    private JPanel mismatchPanel;
    private final JButton runBtn = Buttons.primary("Xem báo cáo", "chart-column");
    private final Banner filterBanner = new Banner(Theme.Tone.WARNING, " ", 900);

    // kết quả
    private final CardLayout resultCards = new CardLayout();
    private final JPanel resultHost = new JPanel(resultCards);
    private final JPanel promptPanel = Panels.transparent(new BorderLayout());
    private final JPanel resultPanel = Panels.transparent(new BorderLayout(0, Theme.SP_M));
    private final StateView state;

    private List<ReportInfo> catalog = List.of();
    private boolean catalogLoaded;
    private boolean adjusting;
    private int generation;
    private boolean running;
    private ReportResult current;

    public ReportScreen() {
        setLayout(new BorderLayout(0, Theme.SP_M));
        resultHost.setOpaque(false);
        resultHost.add(promptPanel, CARD_PROMPT);
        resultHost.add(resultPanel, CARD_RESULT);
        state = new StateView(resultHost);

        JPanel top = Panels.transparent(new BorderLayout(0, Theme.SP_S));
        top.add(buildFilters(), BorderLayout.NORTH);
        filterBanner.setVisible(false);
        top.add(filterBanner, BorderLayout.CENTER);
        add(top, BorderLayout.NORTH);
        add(state, BorderLayout.CENTER);

        wireEvents();
        applyPreset(2);
        updateTypeState();
        showPrompt();
    }

    @Override public String title() { return "Báo cáo"; }

    @Override public void onShow() {
        if (!catalogLoaded) loadCatalog();
    }

    // ------------------------------------------------------------------ dựng bộ lọc

    private static JTextField dateField() {
        JTextField f = new JTextField();
        f.putClientProperty("JTextField.placeholderText", "dd/MM/yyyy");
        com.smartresident.ui.components.DatePicker.attach(f, false);
        return f;
    }

    private JComponent buildFilters() {
        typeBox.setPreferredSize(new Dimension(300, Theme.CONTROL_HEIGHT));
        typeBox.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean sel, boolean foc) {
                String text = v instanceof ReportInfo ri ? ri.title() : String.valueOf(v);
                JLabel c = (JLabel) super.getListCellRendererComponent(l, text, i, sel, foc);
                if (v instanceof ReportInfo ri) c.setToolTipText(ri.description());
                else c.setForeground(sel ? c.getForeground() : Theme.TEXT_SECONDARY);
                return c;
            }
        });
        presetBox.setSelectedIndex(2);
        presetBox.setPreferredSize(new Dimension(140, Theme.CONTROL_HEIGHT));
        fromText.setPreferredSize(new Dimension(120, Theme.CONTROL_HEIGHT));
        toText.setPreferredSize(new Dimension(120, Theme.CONTROL_HEIGHT));
        groupBox.setPreferredSize(new Dimension(150, Theme.CONTROL_HEIGHT));

        typeField = new FormField("Loại báo cáo", typeBox);
        presetField = new FormField("Khoảng nhanh", presetBox);
        fromField = new FormField("Từ ngày", fromText);
        toField = new FormField("Đến ngày", toText);
        groupField = new FormField("Nhóm theo", groupBox);

        mismatchPanel = Panels.transparent(new BorderLayout());
        mismatchPanel.setBorder(BorderFactory.createEmptyBorder(24, 0, 0, 0));
        mismatchPanel.add(mismatchOnly, BorderLayout.NORTH);
        mismatchPanel.setVisible(false);

        JPanel btn = Panels.transparent(new BorderLayout());
        btn.setBorder(BorderFactory.createEmptyBorder(24, 0, 0, 0));
        btn.add(runBtn, BorderLayout.NORTH);

        JPanel p = Panels.transparent(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.gridy = 0;
        c.anchor = GridBagConstraints.NORTHWEST;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.insets = new Insets(0, 0, 0, Theme.SP_M);
        int x = 0;
        c.gridx = x++; c.weightx = 1; p.add(typeField, c);
        c.weightx = 0;
        c.gridx = x++; p.add(presetField, c);
        c.gridx = x++; p.add(fromField, c);
        c.gridx = x++; p.add(toField, c);
        c.gridx = x++; p.add(groupField, c);
        c.gridx = x++; p.add(mismatchPanel, c);
        c.gridx = x; c.insets = new Insets(0, 0, 0, 0); p.add(btn, c);
        return p;
    }

    private void wireEvents() {
        runBtn.addActionListener(e -> runReport());
        typeBox.addItemListener(e -> {
            if (e.getStateChange() == ItemEvent.SELECTED && !adjusting) onTypeChanged();
        });
        presetBox.addItemListener(e -> {
            if (e.getStateChange() == ItemEvent.SELECTED && !adjusting && presetBox.getSelectedIndex() < PRESET_CUSTOM)
                applyPreset(presetBox.getSelectedIndex());
        });
        DocumentListener dl = new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { dateEdited(); }
            @Override public void removeUpdate(DocumentEvent e) { dateEdited(); }
            @Override public void changedUpdate(DocumentEvent e) { dateEdited(); }
        };
        fromText.getDocument().addDocumentListener(dl);
        toText.getDocument().addDocumentListener(dl);
        fromText.addActionListener(e -> runReport());
        toText.addActionListener(e -> runReport());
    }

    private void dateEdited() {
        if (adjusting) return;
        fromField.clearError();
        toField.clearError();
        filterBanner.setVisible(false);
        adjusting = true;
        presetBox.setSelectedIndex(PRESET_CUSTOM);
        adjusting = false;
    }

    private void applyPreset(int idx) {
        LocalDate today = LocalDate.now();
        LocalDate from = switch (idx) {
            case 0 -> today;
            case 1 -> today.minusDays(6);
            case 2 -> today.minusDays(29);
            default -> today.withDayOfMonth(1);
        };
        adjusting = true;
        presetBox.setSelectedIndex(idx);
        fromText.setText(from.format(D_OUT));
        toText.setText(today.format(D_OUT));
        adjusting = false;
        fromField.clearError();
        toField.clearError();
        filterBanner.setVisible(false);
    }

    private ReportInfo selectedInfo() {
        Object o = typeBox.getSelectedItem();
        return o instanceof ReportInfo ri ? ri : null;
    }

    private void onTypeChanged() {
        updateTypeState();
        filterBanner.setVisible(false);
    }

    /** Đồng bộ ô nhóm/ngày/mô tả theo loại báo cáo đang chọn. */
    private void updateTypeState() {
        ReportInfo info = selectedInfo();
        adjusting = true;
        groupBox.removeAllItems();
        if (info != null) for (String g : info.groupByOptions()) groupBox.addItem(new GroupOpt(g));
        adjusting = false;
        boolean range = info != null && info.rangeBased();
        presetBox.setEnabled(range);
        fromText.setEnabled(range);
        toText.setEnabled(range);
        groupBox.setEnabled(info != null && info.groupByOptions().size() > 1);
        groupField.setVisible(info == null || info.groupByOptions().size() > 1 || info.type() != ReportType.WALLET_RECONCILIATION);
        mismatchPanel.setVisible(info != null && info.type() == ReportType.WALLET_RECONCILIATION);
        typeBox.setToolTipText(info == null ? "Chọn loại báo cáo" : info.description()
                + (range ? "" : " (Ảnh chụp trạng thái hiện tại — không áp dụng khoảng thời gian.)"));
        runBtn.setEnabled(catalogLoaded && !catalog.isEmpty());
        revalidate();
        repaint();
    }

    // ------------------------------------------------------------------ danh mục báo cáo

    private void loadCatalog() {
        state.showLoading("Đang tải danh mục báo cáo…");
        Async.run(service::availableReports, list -> {
            catalog = list;
            catalogLoaded = true;
            adjusting = true;
            Object keep = typeBox.getSelectedItem();
            typeBox.removeAllItems();
            typeBox.addItem(PLACEHOLDER);
            ReportInfo restore = null;
            for (ReportInfo ri : list) {
                typeBox.addItem(ri);
                if (keep instanceof ReportInfo k && k.type() == ri.type()) restore = ri;
            }
            typeBox.setSelectedItem(restore != null ? restore : PLACEHOLDER);
            adjusting = false;
            updateTypeState();
            if (list.isEmpty()) {
                state.showEmpty("chart-column", "Vai trò của bạn chưa được phân quyền xem báo cáo nào.", null, null);
            } else if (current == null) {
                showPrompt();
            } else {
                state.showContent();
            }
        }, e -> {
            catalogLoaded = false;
            state.showError(e, this::loadCatalog);
        });
    }

    /** Màn "chưa chọn báo cáo": các thẻ báo cáo khả dụng, bấm để xem ngay. */
    private void showPrompt() {
        promptPanel.removeAll();
        JPanel box = Panels.transparent(new BorderLayout(0, Theme.SP_L));
        JPanel head = Panels.transparent(new BorderLayout(0, 4));
        head.add(Panels.section("Bạn muốn xem báo cáo nào?"), BorderLayout.NORTH);
        head.add(Theme.label("Chọn một báo cáo bên dưới hoặc dùng bộ lọc phía trên rồi bấm \"Xem báo cáo\".", Theme.FONT_LABEL, Theme.TEXT_SECONDARY), BorderLayout.CENTER);
        box.add(head, BorderLayout.NORTH);
        JPanel grid = Panels.transparent(new GridLayout(0, 3, Theme.SP_L, Theme.SP_L));
        for (ReportInfo ri : catalog) grid.add(tile(ri));
        for (int i = catalog.size() % 3 == 0 ? 3 : catalog.size() % 3; i < 3 && !catalog.isEmpty(); i++) grid.add(Panels.transparent(new BorderLayout()));
        JPanel wrap = Panels.transparent(new BorderLayout());
        wrap.add(grid, BorderLayout.NORTH);
        box.add(wrap, BorderLayout.CENTER);
        promptPanel.add(box, BorderLayout.CENTER);
        resultCards.show(resultHost, CARD_PROMPT);
        if (catalogLoaded && !catalog.isEmpty()) state.showContent();
        promptPanel.revalidate();
        promptPanel.repaint();
    }

    private JComponent tile(ReportInfo ri) {
        JPanel t = Panels.card(new BorderLayout(Theme.SP_M, 0), Theme.SP_L);
        JLabel icon = new JLabel(Icons.get(iconOf(ri.type()), 22, Theme.PRIMARY));
        icon.setVerticalAlignment(SwingConstants.TOP);
        t.add(icon, BorderLayout.WEST);
        JPanel text = Panels.transparent(new BorderLayout(0, 4));
        text.add(Theme.label(ri.title(), Theme.FONT_LABEL_BOLD, Theme.TEXT), BorderLayout.NORTH);
        JLabel d = Theme.label(Html.wrap(ri.description(), 225), Theme.FONT_BODY, Theme.TEXT_SECONDARY);
        d.setVerticalAlignment(SwingConstants.TOP);
        text.add(d, BorderLayout.CENTER);
        t.add(text, BorderLayout.CENTER);
        t.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        t.setToolTipText("Bấm để xem báo cáo này");
        t.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                typeBox.setSelectedItem(ri);
                runReport();
            }
        });
        return t;
    }

    private static String iconOf(ReportType t) {
        return switch (t) {
            case RESIDENTS_CARDS -> "id-card";
            case FACILITY_BOOKINGS -> "calendar-check";
            case FACILITY_USAGE -> "spa";
            case WALLET_TRANSACTIONS -> "wallet";
            case WALLET_RECONCILIATION -> "coins";
            case PARCELS -> "box";
            case SERVICE_REQUESTS -> "headset";
        };
    }

    // ------------------------------------------------------------------ chạy báo cáo

    private void runReport() {
        if (running) return;
        ReportInfo info = selectedInfo();
        typeField.clearError();
        filterBanner.setVisible(false);
        if (info == null) {
            typeField.setError("Hãy chọn loại báo cáo");
            return;
        }
        LocalDate from = null, to = null;
        if (info.rangeBased()) {
            fromField.clearError();
            toField.clearError();
            from = parse(fromText.getText());
            to = parse(toText.getText());
            boolean bad = false;
            if (from == null) { fromField.setError("Ngày không hợp lệ (dd/MM/yyyy)"); bad = true; }
            if (to == null) { toField.setError("Ngày không hợp lệ (dd/MM/yyyy)"); bad = true; }
            if (bad) return;
            if (from.isAfter(to)) { fromField.setError("Phải trước hoặc bằng \"Đến ngày\""); return; }
        }
        GroupOpt g = (GroupOpt) groupBox.getSelectedItem();
        String status = info.type() == ReportType.WALLET_RECONCILIATION && mismatchOnly.isSelected() ? "MISMATCH" : null;
        ReportFilter flt = new ReportFilter(from, to, g == null ? null : g.code, status);

        running = true;
        final int gen = ++generation;
        Buttons.busy(runBtn, true, "Đang tạo…");
        state.showLoading("Đang tạo báo cáo…");
        Async.run(() -> service.run(info.type(), flt), res -> {
            if (gen != generation) return;
            running = false;
            Buttons.busy(runBtn, false, null);
            current = res.rows().isEmpty() ? null : res;
            if (res.rows().isEmpty()) {
                state.showEmpty("chart-column", "Không có dữ liệu cho bộ lọc đã chọn. Hãy thử mở rộng khoảng thời gian.", null, null);
                return;
            }
            buildResult(res);
            resultCards.show(resultHost, CARD_RESULT);
            state.showContent();
            Toaster.success(this, "Đã tạo báo cáo \"" + res.title() + "\" (" + res.rows().size() + " dòng)");
        }, err -> {
            if (gen != generation) return;
            running = false;
            Buttons.busy(runBtn, false, null);
            if (err.code() == ErrorCode.VALIDATION_ERROR) {
                // lỗi bộ lọc (vd khoảng ngày quá lớn): giữ nguyên kết quả cũ, báo ngay dưới bộ lọc bằng thông điệp của service
                filterBanner.setText(err.getMessage());
                filterBanner.setVisible(true);
                if (current != null) state.showContent(); else { showPrompt(); }
                Toaster.warn(this, err.getMessage());
            } else {
                state.showError(err, this::runReport);
            }
        });
    }

    private static LocalDate parse(String s) {
        String t = s == null ? "" : s.trim();
        if (t.isEmpty()) return null;
        try { return LocalDate.parse(t, D_IN); } catch (DateTimeParseException ignored) { /* thử ISO */ }
        try { return LocalDate.parse(t); } catch (DateTimeParseException e) { return null; }
    }

    // ------------------------------------------------------------------ hiển thị kết quả

    private void buildResult(ReportResult r) {
        resultPanel.removeAll();

        // --- hàng đầu: tên báo cáo + huy hiệu đối soát + nút xuất
        JPanel head = Panels.transparent(new BorderLayout(Theme.SP_M, 0));
        JPanel titles = Panels.transparent(new BorderLayout(0, 2));
        titles.add(Theme.label(r.title(), Theme.FONT_SECTION, Theme.TEXT), BorderLayout.NORTH);
        titles.add(Theme.label(subtitle(r), Theme.FONT_BODY, Theme.TEXT_SECONDARY), BorderLayout.CENTER);
        head.add(titles, BorderLayout.CENTER);
        JPanel actions = Panels.transparent(new FlowLayout(FlowLayout.RIGHT, Theme.SP_S, 0));
        JComponent recon = reconBadge(r);
        if (recon != null) actions.add(recon);
        JButton csv = Buttons.secondary("Xuất CSV", "file-csv");
        csv.addActionListener(e -> export(r, true));
        JButton html = Buttons.secondary("Xuất HTML (in/PDF)", "print");
        html.setToolTipText("Lưu trang HTML in được; mở bằng trình duyệt rồi chọn In → Lưu thành PDF");
        html.addActionListener(e -> export(r, false));
        actions.add(csv);
        actions.add(html);
        head.add(actions, BorderLayout.EAST);

        // --- KPI tổng hợp
        List<String[]> kpis = new ArrayList<>(), others = new ArrayList<>();
        splitSummary(r, kpis, others);
        JPanel kpiRow = Panels.transparent(new GridLayout(1, 4, Theme.SP_L, 0));
        for (String[] k : kpis) kpiRow.add(new KpiCard(k[0], k[1]));
        for (int i = kpis.size(); i < 4; i++) kpiRow.add(Panels.transparent(new BorderLayout()));
        JPanel north = Panels.transparent(new BorderLayout(0, Theme.SP_M));
        north.add(head, BorderLayout.NORTH);
        if (!kpis.isEmpty()) north.add(kpiRow, BorderLayout.CENTER);
        resultPanel.add(north, BorderLayout.NORTH);

        // --- biểu đồ + bảng
        JPanel body = Panels.transparent(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.fill = GridBagConstraints.BOTH;
        c.weighty = 1;
        c.gridy = 0;
        ChartSeries cs = r.chart();
        boolean hasChart = cs != null && !cs.labels().isEmpty();
        boolean wideTable = r.columns().size() >= 5;
        int x = 0;
        if (hasChart) {
            JPanel card = Panels.card(cs.name() == null || cs.name().isBlank() ? "Biểu đồ" : cs.name());
            ReportChartPanel chart = new ReportChartPanel();
            chart.setSeries(cs);
            card.add(chart, BorderLayout.CENTER);
            c.gridx = x++;
            c.weightx = r.columns().size() >= 7 ? 0.30 : wideTable ? 0.38 : 0.5;
            c.insets = new Insets(0, 0, 0, Theme.SP_L);
            body.add(card, c);
        }
        JPanel tcard = Panels.card(tableTitle(r));
        tcard.add(buildTable(r), BorderLayout.CENTER);
        c.gridx = x;
        c.weightx = hasChart ? (r.columns().size() >= 7 ? 0.70 : wideTable ? 0.62 : 0.5) : 1;
        c.insets = new Insets(0, 0, 0, 0);
        body.add(tcard, c);
        body.setPreferredSize(new Dimension(10, 300));
        resultPanel.add(body, BorderLayout.CENTER);

        // --- chú thích
        JPanel notes = Panels.transparent(new GridLayout(0, 1, 0, 2));
        String scope = (r.scopeNote() == null || r.scopeNote().isBlank() ? "" : r.scopeNote() + " • ")
                + "Sinh lúc " + (r.generatedAt() == null ? DASH : r.generatedAt().format(DT_OUT));
        notes.add(ellipsisLabel(scope));
        if (!others.isEmpty()) {
            StringBuilder sb = new StringBuilder("Chỉ số khác: ");
            for (int i = 0; i < others.size(); i++) sb.append(i > 0 ? " • " : "").append(others.get(i)[0]).append(": ").append(others.get(i)[1]);
            notes.add(ellipsisLabel(sb.toString()));
        }
        resultPanel.add(notes, BorderLayout.SOUTH);
        resultPanel.revalidate();
        resultPanel.repaint();
    }

    private static JLabel ellipsisLabel(String text) {
        JLabel l = Theme.label(text, Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
        l.setToolTipText(Html.wrap(text, 520));
        l.setMinimumSize(new Dimension(10, l.getPreferredSize().height));
        return l;
    }

    private String subtitle(ReportResult r) {
        ReportFilter f = r.filter();
        StringBuilder sb = new StringBuilder();
        if (f != null && f.from() != null && f.to() != null)
            sb.append("Từ ").append(f.from().format(D_OUT)).append(" đến ").append(f.to().format(D_OUT));
        else sb.append("Ảnh chụp trạng thái hiện tại");
        if (f != null && f.groupBy() != null && r.type().groupByOptions().size() > 1)
            sb.append(" • Nhóm theo ").append(new GroupOpt(f.groupBy()).label.toLowerCase(Locale.ROOT));
        if (f != null && f.status() != null) sb.append(" • Lọc: ").append("MISMATCH".equals(f.status()) ? "chỉ ví lệch" : f.status());
        return sb.toString();
    }

    private String tableTitle(ReportResult r) {
        if (r.type() == ReportType.WALLET_RECONCILIATION) return "Đối soát từng ví";
        ReportFilter f = r.filter();
        if (f != null && f.groupBy() != null && r.type().groupByOptions().size() > 1)
            return "Tổng hợp theo " + new GroupOpt(f.groupBy()).label.toLowerCase(Locale.ROOT);
        return "Tổng hợp";
    }

    /** Huy hiệu khớp/lệch đối soát số dư ví (WALLET_TRANSACTIONS, WALLET_RECONCILIATION). */
    private JComponent reconBadge(ReportResult r) {
        Object ok = r.summary().get("reconciliationOk");
        if (!(ok instanceof Boolean)) return null;
        if ((Boolean) ok) return new StatusBadge("Đối soát khớp", Theme.Tone.SUCCESS);
        Object bad = r.summary().containsKey("reconciliationMismatched") ? r.summary().get("reconciliationMismatched") : r.summary().get("mismatched");
        return new StatusBadge("Đối soát lệch" + (bad == null ? "" : " " + bad + " ví"), Theme.Tone.DANGER);
    }

    // ------------------------------------------------------------------ bảng

    private JComponent buildTable(ReportResult r) {
        List<String> cols = r.columns();
        DataTable dt = new DataTable(cols.toArray(new String[0]));
        List<Object[]> rows = new ArrayList<>();
        for (Object[] line : r.rows()) {
            Object[] o = new Object[line.length];
            for (int i = 0; i < line.length; i++) o[i] = cell(line[i], i < cols.size() ? cols.get(i) : "");
            rows.add(o);
        }
        List<Integer> numeric = new ArrayList<>();
        for (int i = 0; i < cols.size(); i++) {
            for (Object[] o : rows) if (o[i] != null) { if (o[i] instanceof Num) numeric.add(i); break; }
        }
        dt.rightAlignColumns(numeric.stream().mapToInt(Integer::intValue).toArray());
        List<Integer> status = new ArrayList<>();
        String g = r.filter() == null ? null : r.filter().groupBy();
        if (r.type() == ReportType.RESIDENTS_CARDS || "STATUS".equals(g)) status.add(0);
        int walletStatusCol = cols.indexOf("Trạng thái ví");
        if (walletStatusCol >= 0) status.add(walletStatusCol);
        dt.statusColumns(status.stream().mapToInt(Integer::intValue).toArray());
        dt.setRows(rows);
        int resultCol = cols.indexOf("Kết quả");
        if (resultCol >= 0) dt.table().getColumnModel().getColumn(resultCol).setCellRenderer(new MatchRenderer());
        fitColumns(dt, rows);
        return dt;
    }

    /** Cột rộng theo nội dung; nếu tổng vượt chiều rộng thì tắt auto-resize để bảng cuộn ngang thay vì bóp chữ. */
    private static void fitColumns(DataTable dt, List<Object[]> rows) {
        JTable t = dt.table();
        FontMetrics hf = t.getFontMetrics(Theme.FONT_TABLE_HEADER), bf = t.getFontMetrics(Theme.FONT_BODY);
        int total = 0;
        int[] widths = new int[t.getColumnCount()];
        for (int i = 0; i < widths.length; i++) {
            int w = hf.stringWidth(String.valueOf(t.getColumnModel().getColumn(i).getHeaderValue())) + 40;
            for (int r = 0; r < Math.min(rows.size(), 60); r++) {
                Object v = rows.get(r)[i];
                if (v != null) w = Math.max(w, bf.stringWidth(v.toString()) + 40);
            }
            widths[i] = Math.min(Math.max(w, 70), 260);
            total += widths[i];
        }
        for (int i = 0; i < widths.length; i++) {
            t.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
            t.getColumnModel().getColumn(i).setMinWidth(50);
        }
        final int natural = total;
        Runnable apply = () -> {
            int avail = dt.getWidth();
            if (avail <= 0) return;
            if (avail >= natural) t.setAutoResizeMode(JTable.AUTO_RESIZE_ALL_COLUMNS);
            else {
                t.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
                for (int i = 0; i < widths.length; i++) t.getColumnModel().getColumn(i).setWidth(widths[i]);
            }
        };
        dt.addComponentListener(new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent e) { apply.run(); }
        });
        apply.run();
    }

    /** Ô số có chuỗi hiển thị riêng nhưng sắp xếp theo giá trị. */
    private record Num(BigDecimal value, String text) implements Comparable<Num> {
        @Override public int compareTo(Num o) { return value.compareTo(o.value); }
        @Override public String toString() { return text; }
    }

    private static Object cell(Object v, String column) {
        if (v == null) return null;
        if (v instanceof Long l) return new Num(BigDecimal.valueOf(l), String.format(Locale.US, "%,d", l));
        if (v instanceof Integer n) return new Num(BigDecimal.valueOf(n), String.format(Locale.US, "%,d", n));
        if (v instanceof BigDecimal b) return new Num(b, column.contains("\u20AB") ? money(b, false) : decimal(b));
        if (v instanceof LocalDateTime t) return t.format(DT_OUT);
        if (v instanceof LocalDate d) return d.format(D_OUT);
        return v.toString();
    }

    /** Hiển thị "KHỚP"/"LỆCH" bằng badge xanh/đỏ. */
    private static final class MatchRenderer implements TableCellRenderer {
        private final JPanel panel = new JPanel(new GridBagLayout());

        @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean foc, int row, int col) {
            panel.removeAll();
            panel.setOpaque(true);
            panel.setBackground(sel ? Theme.TABLE_SELECTION : row % 2 == 1 ? Theme.TABLE_ZEBRA : Theme.SURFACE);
            panel.setBorder(BorderFactory.createEmptyBorder(0, 12, 0, 12));
            GridBagConstraints gc = new GridBagConstraints();
            gc.anchor = GridBagConstraints.WEST;
            gc.weightx = 1;
            String s = v == null ? "" : v.toString();
            if (s.isBlank()) panel.add(Theme.label(DASH, Theme.FONT_BODY, Theme.TEXT_SECONDARY), gc);
            else panel.add(new StatusBadge(s, "KHỚP".equalsIgnoreCase(s) ? Theme.Tone.SUCCESS : Theme.Tone.DANGER), gc);
            return panel;
        }
    }

    // ------------------------------------------------------------------ chỉ số tổng hợp

    private record Metric(String label, boolean money) {}

    private static final Map<String, Metric> METRICS = new LinkedHashMap<>();
    private static void m(String key, String label) { METRICS.put(key, new Metric(label, false)); }
    private static void mm(String key, String label) { METRICS.put(key, new Metric(label, true)); }
    static {
        m("totalCards", "Tổng số thẻ");
        m("residentsActive", "Cư dân đang hoạt động");
        m("residentsInactive", "Cư dân ngừng hoạt động");
        m("residentsSuspended", "Cư dân tạm khóa");
        m("activeResidentsWithoutActiveCard", "Cư dân chưa có thẻ hoạt động");
        m("totalBookings", "Tổng booking");
        m("confirmed", "Đã xác nhận");
        m("pending", "Chờ xác nhận");
        m("completed", "Hoàn thành");
        m("cancelled", "Đã hủy");
        m("noShow", "Vắng mặt");
        m("totalPeople", "Tổng số người");
        m("totalUsages", "Tổng lượt sử dụng");
        m("walkIn", "Walk-in");
        m("overrides", "Override");
        m("stillOpen", "Đang sử dụng");
        m("avgMinutes", "Thời lượng TB (phút)");
        mm("totalTopup", "Tổng nạp");
        mm("totalPayment", "Tổng chi");
        mm("totalReversal", "Tổng hoàn (reversal)");
        m("transactionCount", "Số giao dịch");
        m("declinedCount", "Giao dịch bị từ chối");
        mm("ledgerNet", "Sổ cái ròng");
        m("reconciliationWallets", "Số ví đối soát");
        m("reconciliationMismatched", "Ví lệch");
        mm("reconciliationTotalAbsDiff", "Tổng chênh lệch tuyệt đối");
        m("wallets", "Số ví");
        m("mismatched", "Ví lệch");
        mm("totalBalance", "Tổng số dư ví");
        mm("totalLedger", "Tổng sổ cái");
        mm("totalDiff", "Tổng chênh lệch");
        m("total", "Tổng cộng");
        m("delivered", "Đã bàn giao");
        m("received", "Đang chờ nhận");
        m("needsReview", "Cần rà soát");
        m("returned", "Đã trả lại");
        m("avgHoldHoursDelivered", "Giữ TB đã giao (giờ)");
        m("waitingOver72h", "Chờ quá 72 giờ");
        m("resolvedOrClosed", "Đã xử lý");
        m("open", "Đang mở");
        m("urgentOpen", "Khẩn cấp đang mở");
        m("avgResolveHours", "Xử lý TB (giờ)");
    }

    private static List<String> headline(ReportType t) {
        return switch (t) {
            case RESIDENTS_CARDS -> List.of("totalCards", "residentsActive", "residentsSuspended", "activeResidentsWithoutActiveCard");
            case FACILITY_BOOKINGS -> List.of("totalBookings", "completed", "cancelled", "totalPeople");
            case FACILITY_USAGE -> List.of("totalUsages", "walkIn", "overrides", "avgMinutes");
            case WALLET_TRANSACTIONS -> List.of("totalTopup", "totalPayment", "transactionCount", "declinedCount");
            case WALLET_RECONCILIATION -> List.of("wallets", "mismatched", "totalBalance", "totalDiff");
            case PARCELS -> List.of("total", "delivered", "received", "waitingOver72h");
            case SERVICE_REQUESTS -> List.of("total", "resolvedOrClosed", "open", "urgentOpen");
        };
    }

    private static void splitSummary(ReportResult r, List<String[]> kpis, List<String[]> others) {
        List<String> head = headline(r.type());
        for (String k : head) if (r.summary().containsKey(k)) kpis.add(entry(k, r.summary().get(k)));
        for (Map.Entry<String, Object> e : r.summary().entrySet()) {
            if (head.contains(e.getKey()) || e.getKey().equals("reconciliationOk")) continue;
            others.add(entry(e.getKey(), e.getValue()));
        }
    }

    private static String[] entry(String key, Object value) {
        Metric m = METRICS.get(key);
        String label = m == null ? key : m.label();
        return new String[]{label, formatValue(value, m != null && m.money())};
    }

    private static String formatValue(Object v, boolean money) {
        if (v == null) return DASH;
        if (v instanceof Boolean b) return b ? "Có" : "Không";
        if (v instanceof Long || v instanceof Integer) return String.format(Locale.US, "%,d", ((Number) v).longValue());
        if (v instanceof BigDecimal b) return money ? money(b, true) : decimal(b);
        return v.toString();
    }

    static String money(BigDecimal v, boolean unit) {
        BigDecimal s = v.stripTrailingZeros();
        String body = s.scale() <= 0 ? String.format(Locale.US, "%,d", s.toBigInteger()) : String.format(Locale.US, "%,.2f", v);
        return unit ? body + VND : body;
    }

    static String decimal(BigDecimal v) {
        BigDecimal s = v.stripTrailingZeros();
        return s.scale() <= 0 ? String.format(Locale.US, "%,d", s.toBigInteger()) : String.format(Locale.US, "%,.1f", v);
    }

    // ------------------------------------------------------------------ xuất tệp

    private void export(ReportResult r, boolean csv) {
        File dir = new File(System.getProperty("user.home"), "Documents");
        if (!dir.isDirectory()) dir = new File(System.getProperty("user.home"));
        String ext = csv ? "csv" : "html";
        JFileChooser fc = new JFileChooser(dir);
        fc.setDialogTitle(csv ? "Xuất báo cáo ra CSV" : "Xuất báo cáo ra HTML (in/PDF)");
        fc.setFileFilter(new FileNameExtensionFilter(csv ? "Tệp CSV (*.csv)" : "Trang HTML (*.html)", ext));
        fc.setAcceptAllFileFilterUsed(false);
        fc.setSelectedFile(new File(dir, "BaoCao_" + r.type().name() + "_" + LocalDate.now() + "." + ext));
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        File f = fc.getSelectedFile();
        if (!f.getName().toLowerCase(Locale.ROOT).endsWith("." + ext)) f = new File(f.getParentFile(), f.getName() + "." + ext);
        if (f.exists() && !Dialogs.confirm(this, "Ghi đè tệp", "Tệp \"" + f.getName() + "\" đã tồn tại. Bạn có muốn ghi đè?", false, "Ghi đè", "Hủy")) return;
        final Path path = f.toPath();
        final File file = f;
        Async.run(() -> {
            if (csv) service.exportCsv(r, path); else service.exportHtml(r, path);
            return path;
        }, ok -> {
            Toaster.success(this, "Đã lưu " + file.getName());
            String msg = "Đã lưu báo cáo vào:\n" + file.getAbsolutePath()
                    + (csv ? "" : "\n\nMở tệp bằng trình duyệt rồi chọn In → Lưu thành PDF để có bản PDF.")
                    + "\n\nBạn có muốn mở tệp ngay không?";
            if (Dialogs.confirm(this, "Xuất báo cáo", msg, false, "Mở tệp", "Để sau")) openFile(file);
        }, err -> Dialogs.error(this, err));
    }

    private void openFile(File f) {
        if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
            Toaster.warn(this, "Hệ thống không hỗ trợ mở tệp tự động. Hãy mở thủ công: " + f.getAbsolutePath());
            return;
        }
        Async.runVoid(() -> {
            try {
                Desktop.getDesktop().open(f);
            } catch (Exception e) {
                throw new AppException(ErrorCode.INTERNAL_ERROR, "Không mở được tệp. Hãy mở thủ công: " + f.getAbsolutePath(), e);
            }
        }, null, err -> Toaster.warn(this, err.getMessage()));
    }

    // ------------------------------------------------------------------ tùy chọn nhóm

    private static final class GroupOpt {
        final String code, label;

        GroupOpt(String code) {
            this.code = code;
            this.label = switch (code) {
                case "STATUS" -> "Trạng thái";
                case "DAY" -> "Ngày";
                case "FACILITY" -> "Tiện ích";
                case "TYPE" -> "Loại giao dịch";
                case "WALLET" -> "Ví";
                case "COURIER" -> "Đơn vị giao";
                case "CATEGORY" -> "Loại yêu cầu";
                case "PRIORITY" -> "Mức ưu tiên";
                default -> code;
            };
        }

        @Override public String toString() { return label; }
    }

    // ------------------------------------------------------------------ hỗ trợ chụp ảnh kiểm thử (DemoMain: --screens "Report#wallet")

    /**
     * Dùng bởi công cụ chụp ảnh: chọn loại báo cáo theo từ khóa (vd "wallet", "bookings", "reconciliation", "parcels", "cards")
     * và chạy; "range-error" chạy khoảng ngày quá lớn; "prompt" quay về màn chọn. Trả null (chụp cửa sổ chính).
     */
    public Object shotVariant(String variant) {
        String v = variant == null ? "" : variant.toLowerCase(Locale.ROOT).replace('-', '_');
        if (v.equals("prompt")) { current = null; showPrompt(); return null; }
        boolean rangeError = v.equals("range_error");
        for (ReportInfo ri : catalog) {
            String n = ri.type().name().toLowerCase(Locale.ROOT);
            if (rangeError ? ri.type() == ReportType.WALLET_TRANSACTIONS : n.contains(v)) {
                typeBox.setSelectedItem(ri);
                if (rangeError) {
                    adjusting = true;
                    fromText.setText(LocalDate.now().minusDays(3000).format(D_OUT));
                    adjusting = false;
                }
                runReport();
                return null;
            }
        }
        return null;
    }
}
