package com.smartresident.ui.screens;

import com.smartresident.admin.PermissionInfo;
import com.smartresident.admin.PermissionMatrix;
import com.smartresident.admin.RoleInfo;
import com.smartresident.admin.UserService;
import com.smartresident.security.Permission;
import com.smartresident.ui.components.DataTable;
import com.smartresident.ui.components.StateView;
import com.smartresident.ui.theme.Icons;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;

import javax.swing.*;
import javax.swing.table.TableCellRenderer;
import java.awt.*;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Tab "Ma trận phân quyền" (UI-12b): bảng permission × role dạng ✓, có cột nhóm quyền; chỉ đọc. */
final class UserMatrixPanel extends JPanel {

    private static final String[] GROUPS = {"Quản trị", "Cư dân & căn hộ", "Thẻ thông minh", "Tiện ích", "Ví & thanh toán",
            "Bưu phẩm", "Yêu cầu dịch vụ", "Báo cáo", "Khác"};

    private final UserService svc;
    private final JPanel holder = new JPanel(new BorderLayout());
    private final StateView state = new StateView(holder);
    private int seq;

    UserMatrixPanel(UserService svc) {
        super(new BorderLayout(0, 12));
        this.svc = svc;
        setOpaque(false);
        holder.setOpaque(false);
        add(state, BorderLayout.CENTER);
        JLabel note = Theme.label("Quyền thật được kiểm ở service layer (Guard.require); ẩn/hiện nút trên UI chỉ hỗ trợ trải nghiệm. "
                + "Thay đổi vai trò được ghi audit và có hiệu lực ở lần đăng nhập kế tiếp.", Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
        add(note, BorderLayout.SOUTH);
    }

    void reload() {
        int my = ++seq;
        state.showLoading("Đang tải ma trận phân quyền…");
        Async.run(svc::permissionMatrix, m -> { if (my == seq) show(m); },
                e -> { if (my == seq) state.showError(e, this::reload); });
    }

    private void show(PermissionMatrix m) {
        if (m.permissions().isEmpty()) { state.showEmpty("shield", "Chưa có quyền nào trong cơ sở dữ liệu", null, null); return; }
        List<RoleInfo> roles = m.roles();
        List<String> cols = new ArrayList<>(List.of("Nhóm", "Mã quyền", "Mô tả"));
        for (RoleInfo r : roles) cols.add(UserFormDialog.roleLabel(r.roleCode()));
        DataTable t = new DataTable(cols.toArray(new String[0]));

        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < m.permissions().size(); i++) order.add(i);
        order.sort(Comparator.<Integer>comparingInt(i -> groupIndex(m.permissions().get(i).permissionCode()))
                .thenComparingInt(i -> enumOrder(m.permissions().get(i).permissionCode())));

        List<Object[]> rows = new ArrayList<>();
        int prevGroup = -1;
        int[] totals = new int[roles.size()];
        for (int i : order) {
            PermissionInfo p = m.permissions().get(i);
            int g = groupIndex(p.permissionCode());
            Object[] r = new Object[cols.size()];
            r[0] = g != prevGroup ? GROUPS[g] : "";
            prevGroup = g;
            r[1] = p.permissionCode();
            r[2] = p.description() == null ? "" : p.description();
            for (int k = 0; k < roles.size(); k++) {
                boolean has = m.granted(i, k);
                r[3 + k] = has;
                if (has) totals[k]++;
            }
            rows.add(r);
        }
        Object[] sum = new Object[cols.size()];
        sum[0] = "";
        sum[1] = "TỔNG SỐ QUYỀN";
        sum[2] = m.permissions().size() + " quyền trong hệ thống";
        for (int k = 0; k < roles.size(); k++) sum[3 + k] = totals[k];
        rows.add(sum);
        t.setRows(rows);

        JTable jt = t.table();
        jt.setRowHeight(32);
        jt.setRowSorter(null);   // giữ đúng thứ tự nhóm
        jt.getTableHeader().setReorderingAllowed(false);
        int[] w = new int[cols.size()];
        w[0] = 120; w[1] = 180; w[2] = 240;
        for (int k = 0; k < roles.size(); k++) w[3 + k] = 100;
        t.columnWidths(w);
        jt.setAutoResizeMode(JTable.AUTO_RESIZE_SUBSEQUENT_COLUMNS);
        Renderer rd = new Renderer(rows.size() - 1);
        for (int c = 0; c < jt.getColumnCount(); c++) jt.getColumnModel().getColumn(c).setCellRenderer(rd);
        jt.setPreferredScrollableViewportSize(new Dimension(900, 14 * 33));
        holder.removeAll();
        holder.add(t, BorderLayout.CENTER);
        holder.revalidate();
        state.showContent();
    }

    static int groupIndex(String code) {
        if (code.startsWith("USER_") || code.startsWith("CONFIG_") || code.startsWith("AUDIT_")) return 0;
        if (code.startsWith("RESIDENT_") || code.startsWith("APARTMENT_")) return 1;
        if (code.startsWith("CARD_")) return 2;
        if (code.startsWith("FACILITY_") || code.startsWith("BOOKING_")) return 3;
        if (code.startsWith("WALLET_") || code.startsWith("FINANCE_")) return 4;
        if (code.startsWith("PARCEL_")) return 5;
        if (code.startsWith("SERVICE_REQUEST_")) return 6;
        if (code.startsWith("DASHBOARD_") || code.startsWith("REPORT_")) return 7;
        return 8;
    }

    private static int enumOrder(String code) {
        try { return Permission.valueOf(code).ordinal(); } catch (IllegalArgumentException e) { return Integer.MAX_VALUE; }
    }

    /** Ô ✓ (Boolean) hoặc chữ; hàng cuối là hàng tổng. Nền zebra giống DataTable. */
    private static final class Renderer implements TableCellRenderer {
        private final int sumRow;
        private final JLabel label = new JLabel();

        Renderer(int sumRow) { this.sumRow = sumRow; }

        @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean foc, int row, int col) {
            int mr = t.convertRowIndexToModel(row);
            label.setOpaque(true);
            label.setBackground(mr == sumRow ? Theme.TABLE_HEADER_BG : mr % 2 == 1 ? Theme.TABLE_ZEBRA : Theme.SURFACE);
            label.setForeground(Theme.TEXT);
            label.setFont(Theme.FONT_BODY);
            label.setIcon(null);
            label.setText("");
            label.setHorizontalAlignment(SwingConstants.LEFT);
            label.setBorder(BorderFactory.createEmptyBorder(0, 12, 0, 12));
            if (v instanceof Boolean b) {
                if (b) label.setIcon(Icons.get("check", 13, Theme.SUCCESS));
            } else {
                label.setText(v == null ? "" : v.toString());
                if (col == 0) label.setFont(Theme.FONT_LABEL_BOLD.deriveFont(12f));
                if (col == 1 && mr != sumRow) label.setForeground(Theme.TEXT_SECONDARY);
                if (col == 2) label.setForeground(Theme.TEXT_SECONDARY);
                if (mr == sumRow) label.setFont(Theme.FONT_LABEL_BOLD.deriveFont(12f));
                if (v instanceof Integer) label.setFont(Theme.FONT_LABEL_BOLD.deriveFont(12f));
            }
            return label;
        }
    }
}
