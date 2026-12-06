package com.smartresident.ui.screens;

import com.smartresident.admin.AuditEntry;
import com.smartresident.admin.AuditFilter;
import com.smartresident.admin.AuditQueryService;
import com.smartresident.db.Page;
import com.smartresident.error.AppException;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.DataTable;
import com.smartresident.ui.components.FormField;
import com.smartresident.ui.components.PaginationBar;
import com.smartresident.ui.components.StateView;
import com.smartresident.ui.components.Toaster;
import com.smartresident.ui.shell.ScreenPanel;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;

import javax.swing.*;
import java.awt.*;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * UI-14 — Audit log (FR-26): lọc actor / action / entity / kết quả / khoảng thời gian, bảng + phân trang, panel chi tiết
 * (JSON details đọc-only), xuất CSV danh sách đang lọc. Phạm vi xem do {@link AuditQueryService} tự giới hạn theo quyền
 * (Manager không thấy USER/CONFIG/AUTH). audit_log bất biến: màn hình này không có thao tác ghi.
 */
public class AuditScreen extends ScreenPanel {
    private static final int PAGE_SIZE = 10;
    private static final int EXPORT_MAX = 10_000;
    private static final String ALL = "Tất cả";
    private static final String BAD_DATE = "Định dạng yyyy-MM-dd HH:mm";

    private final AuditQueryService svc = new AuditQueryService();

    private final JTextField actor = new JTextField(), entityId = new JTextField(), from = new JTextField(), to = new JTextField();
    private final JComboBox<String> action = new JComboBox<>(new String[]{ALL});
    private final JComboBox<String> entityType = new JComboBox<>(new String[]{ALL});
    private final JComboBox<String> outcome = new JComboBox<>(new String[]{ALL, "SUCCESS", "DENIED", "FAILURE"});
    private FormField fFrom, fTo;

    private final DataTable table = new DataTable("ID", "Thời gian", "Actor", "Action", "Entity", "Entity ID", "Kết quả", "correlation_id");
    private final PaginationBar pager = new PaginationBar().unit("bản ghi");
    private final JPanel listBody = new JPanel(new BorderLayout(0, 12));
    private final StateView state = new StateView(listBody);
    private final AuditDetailPanel detail = new AuditDetailPanel();
    private final Map<String, AuditEntry> byId = new HashMap<>();
    private JButton exportBtn;

    private int loadSeq, currentPage = 1;
    private boolean pendingSelectFirst;
    private AuditFilter lastFilter = AuditFilter.none();

    public AuditScreen() {
        add(build(), BorderLayout.CENTER);
    }

    @Override public String title() { return "Audit log"; }

    @Override public void onShow() {
        Async.run(() -> new Object[]{svc.actions(), svc.entityTypes()}, lists -> {
            fill(action, castList((List<?>) lists[0]));
            fill(entityType, castList((List<?>) lists[1]));
        }, e -> { /* bảng sẽ báo lỗi nếu CSDL hỏng; combo vẫn dùng được với giá trị "Tất cả" */ });
        search(1);
    }

    @SuppressWarnings("unchecked")
    private static List<String> castList(List<?> l) { return (List<String>) l; }

    // ------------------------------------------------------------------------------------------ dựng UI

    private JComponent build() {
        actor.putClientProperty("JTextField.placeholderText", "Tên đăng nhập");
        entityId.putClientProperty("JTextField.placeholderText", "Mã đối tượng");
        from.putClientProperty("JTextField.placeholderText", "yyyy-MM-dd HH:mm");
        to.putClientProperty("JTextField.placeholderText", "yyyy-MM-dd HH:mm");
        for (JTextField f : new JTextField[]{actor, entityId, from, to}) {
            f.putClientProperty("JTextField.showClearButton", true);
            f.addActionListener(e -> search(1));
        }
        action.setMaximumRowCount(14);
        entityType.setMaximumRowCount(12);

        JPanel row1 = flow();
        row1.add(field("Actor", actor, 170));
        row1.add(field("Action", action, 230));
        row1.add(field("Entity", entityType, 180));
        row1.add(field("Entity ID", entityId, 170));
        row1.add(field("Kết quả", outcome, 150));

        fFrom = new FormField("Từ", from);
        fTo = new FormField("Đến", to);
        from.setPreferredSize(new Dimension(190, Theme.CONTROL_HEIGHT));
        from.setToolTipText("Nhập yyyy-MM-dd HH:mm (ví dụ 2026-12-06 08:30) hoặc chỉ yyyy-MM-dd");
        to.setToolTipText("Nhập yyyy-MM-dd HH:mm hoặc chỉ yyyy-MM-dd (hết ngày đó)");
        to.setPreferredSize(new Dimension(190, Theme.CONTROL_HEIGHT));
        JButton today = Buttons.text("Hôm nay");
        today.addActionListener(e -> preset(0));
        JButton week = Buttons.text("7 ngày");
        week.addActionListener(e -> preset(7));
        JButton find = Buttons.primary("Tìm", "magnifying-glass");
        find.addActionListener(e -> search(1));
        JButton clear = Buttons.secondary("Xóa lọc");
        clear.addActionListener(e -> clearFilters());
        exportBtn = Buttons.secondary("Xuất CSV", "file-csv");
        exportBtn.addActionListener(e -> exportCsv());

        int top = Theme.label("Ag", Theme.FONT_LABEL, Theme.TEXT).getPreferredSize().height + 6;   // lệch xuống ngang ô nhập (bỏ nhãn)
        JPanel row2 = new JPanel(new BorderLayout());
        row2.setOpaque(false);
        JPanel leftPart = flow();
        leftPart.add(fFrom);
        leftPart.add(fTo);
        leftPart.add(aligned(top, today, week));
        row2.add(leftPart, BorderLayout.WEST);
        JPanel rightPart = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        rightPart.setOpaque(false);
        rightPart.add(find);
        rightPart.add(clear);
        rightPart.add(exportBtn);
        row2.add(aligned(top, rightPart), BorderLayout.EAST);

        JPanel filters = new JPanel();
        filters.setOpaque(false);
        filters.setLayout(new BoxLayout(filters, BoxLayout.Y_AXIS));
        row1.setAlignmentX(Component.LEFT_ALIGNMENT);
        row2.setAlignmentX(Component.LEFT_ALIGNMENT);
        filters.add(row1);
        filters.add(Box.createVerticalStrut(8));
        filters.add(row2);
        filters.setBorder(BorderFactory.createEmptyBorder(0, -Theme.SP_L, 0, 0));   // bù lề FlowLayout để thẳng hàng với bảng

        table.statusColumns(6);
        table.onSelect(row -> {
            if (row == null) { detail.clear(); return; }
            AuditEntry e = byId.get(String.valueOf(row[0]));
            if (e != null) detail.show(e); else detail.clear();
        });
        table.onDoubleClick(row -> { AuditEntry e = byId.get(String.valueOf(row[0])); if (e != null) detail.show(e); });
        table.table().removeColumn(table.table().getColumnModel().getColumn(0));   // cột ID ẩn
        table.columnWidths(140, 80, 150, 70, 95, 95, 130);
        table.table().setRowHeight(38);
        table.table().setPreferredScrollableViewportSize(new Dimension(700, 300));   // phần còn lại do layout giãn ra
        pager.onPage(this::loadPage);
        listBody.setOpaque(false);
        listBody.add(table, BorderLayout.CENTER);
        listBody.add(pager, BorderLayout.SOUTH);

        JPanel center = new JPanel(new BorderLayout(16, 0));
        center.setOpaque(false);
        center.add(state, BorderLayout.CENTER);
        center.add(detail, BorderLayout.EAST);

        JPanel root = new JPanel(new BorderLayout(0, 12));
        root.setOpaque(false);
        root.add(filters, BorderLayout.NORTH);
        root.add(center, BorderLayout.CENTER);
        return root;
    }

    private static JPanel flow() {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 16, 0));
        p.setOpaque(false);
        return p;
    }

    private static JComponent field(String label, JComponent c, int width) {
        c.setPreferredSize(new Dimension(width, Theme.CONTROL_HEIGHT));
        return new FormField(label, c);
    }

    private static JPanel aligned(int top, JComponent... cs) {
        JPanel inner = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        inner.setOpaque(false);
        for (JComponent c : cs) inner.add(c);
        return aligned(top, inner);
    }

    private static JPanel aligned(int top, JPanel inner) {
        JPanel p = new JPanel(new BorderLayout());
        p.setOpaque(false);
        p.setBorder(BorderFactory.createEmptyBorder(top, 0, 0, 0));
        p.add(inner, BorderLayout.NORTH);
        return p;
    }

    private static void fill(JComboBox<String> cb, List<String> values) {
        Object sel = cb.getSelectedItem();
        cb.removeAllItems();
        cb.addItem(ALL);
        for (String v : values) cb.addItem(v);
        cb.setSelectedItem(sel == null ? ALL : sel);
        if (cb.getSelectedItem() == null) cb.setSelectedIndex(0);
    }

    // ------------------------------------------------------------------------------------------ lọc / nạp

    /** Đọc bộ lọc từ form; null nếu có lỗi nhập (lỗi hiện cạnh ô). */
    private AuditFilter readFilter() {
        fFrom.clearError();
        fTo.clearError();
        LocalDateTime f = null, t = null;
        boolean ok = true;
        try { f = AuditFormat.parseInput(from.getText(), false); } catch (IllegalArgumentException e) { fFrom.setError(BAD_DATE); ok = false; }
        try { t = AuditFormat.parseInput(to.getText(), true); } catch (IllegalArgumentException e) { fTo.setError(BAD_DATE); ok = false; }
        if (ok && f != null && t != null && !f.isBefore(t)) { fTo.setError("Phải sau mốc \"Từ\""); ok = false; }
        if (!ok) return null;
        return new AuditFilter(blankNull(actor.getText()), sel(action), sel(entityType), blankNull(entityId.getText()), sel(outcome), f, t);
    }

    private static String sel(JComboBox<String> cb) {
        Object o = cb.getSelectedItem();
        return o == null || ALL.equals(o) ? null : o.toString();
    }

    private static String blankNull(String s) { return s == null || s.isBlank() ? null : s.trim(); }

    private void search(int page) {
        AuditFilter f = readFilter();
        if (f == null) return;
        lastFilter = f;
        loadPage(page);
    }

    private void loadPage(int page) {
        int my = ++loadSeq;
        currentPage = page;
        AuditFilter f = lastFilter;
        state.showLoading("Đang tải audit log…");
        Async.run(() -> svc.search(f, page, PAGE_SIZE), res -> { if (my == loadSeq) apply(res, f); },
                e -> { if (my == loadSeq) state.showError(e, () -> loadPage(page)); });
    }

    private void apply(Page<AuditEntry> res, AuditFilter f) {
        byId.clear();
        List<Object[]> rows = new ArrayList<>();
        for (AuditEntry e : res.items()) {
            byId.put(String.valueOf(e.auditId()), e);
            rows.add(new Object[]{String.valueOf(e.auditId()), AuditFormat.time(e.eventTime()), e.actorUsername(), e.action(),
                    e.entityType(), e.entityId(), e.outcome(), e.correlationId()});
        }
        table.setRows(rows);
        pager.update(res.page(), res.pageSize(), res.total());
        detail.clear();
        exportBtn.setEnabled(res.total() > 0);
        if (res.total() == 0) {
            boolean filtered = !f.equals(AuditFilter.none());
            state.showEmpty("scroll", filtered ? "Không có bản ghi audit phù hợp với bộ lọc" : "Chưa có bản ghi audit nào", null, null);
            return;
        }
        state.showContent();
        if (pendingSelectFirst) { pendingSelectFirst = false; table.table().setRowSelectionInterval(0, 0); }
    }

    private void clearFilters() {
        actor.setText("");
        entityId.setText("");
        from.setText("");
        to.setText("");
        action.setSelectedIndex(0);
        entityType.setSelectedIndex(0);
        outcome.setSelectedIndex(0);
        search(1);
    }

    /** days = 0: từ 00:00 hôm nay; days = 7: từ 00:00 của 7 ngày trước. Cận trên để trống (đến hiện tại). */
    private void preset(int days) {
        LocalDate d = LocalDate.now().minusDays(days);
        from.setText(d.atStartOfDay().format(AuditFormat.INPUT));
        to.setText("");
        search(1);
    }

    // ------------------------------------------------------------------------------------------ xuất CSV

    private void exportCsv() {
        AuditFilter f = readFilter();
        if (f == null) return;
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("Xuất audit log (CSV)");
        fc.setSelectedFile(new File("audit-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm")) + ".csv"));
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        File file = fc.getSelectedFile();
        exportBtn.setEnabled(false);
        Async.run(() -> {
            List<AuditEntry> all = new ArrayList<>();
            int page = 1;
            while (all.size() < EXPORT_MAX) {
                Page<AuditEntry> p = svc.search(f, page++, 200);
                all.addAll(p.items());
                if (all.size() >= p.total() || p.items().isEmpty()) break;
            }
            Files.writeString(file.toPath(), "﻿" + AuditFormat.toCsv(all), StandardCharsets.UTF_8);
            return all.size();
        }, n -> {
            exportBtn.setEnabled(true);
            Toaster.success(this, "Đã xuất " + n + " bản ghi ra " + file.getName() + (n >= EXPORT_MAX ? " (giới hạn " + EXPORT_MAX + " dòng)" : ""));
        }, (AppException e) -> {
            exportBtn.setEnabled(true);
            com.smartresident.ui.components.Dialogs.error(this, e);
        });
    }

    // ------------------------------------------------------------------------------------------ chụp ảnh (DemoMain)

    /**
     * Biến thể cho tools/demo.sh --screens "Audit#...": {@code select-<ACTION>} (chọn bản ghi đầu tiên có action đó) |
     * {@code denied} (lọc kết quả DENIED) | {@code invalid-date} (ngày nhập sai) | {@code empty} (lọc không có kết quả) | {@code today}.
     */
    public Object shotVariant(String v) {
        if (v.startsWith("select-")) {
            action.setSelectedItem(v.substring(7));
            pendingSelectFirst = true;
            search(1);
        } else if (v.equals("denied")) {
            outcome.setSelectedItem("DENIED");
            search(1);
        } else if (v.equals("invalid-date")) {
            from.setText("06/12/2026");
            search(1);
        } else if (v.equals("empty")) {
            actor.setText("khong-co-ai-ten-nay");
            search(1);
        } else if (v.equals("today")) {
            preset(0);
        }
        return null;
    }
}
