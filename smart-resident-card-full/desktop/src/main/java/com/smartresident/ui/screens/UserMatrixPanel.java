package com.smartresident.ui.screens;

import com.smartresident.admin.PermissionChange;
import com.smartresident.admin.PermissionInfo;
import com.smartresident.admin.PermissionMatrix;
import com.smartresident.admin.PermissionService;
import com.smartresident.admin.RoleInfo;
import com.smartresident.admin.UserService;
import com.smartresident.security.Permission;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.DataTable;
import com.smartresident.ui.components.Dialogs;
import com.smartresident.ui.components.StateView;
import com.smartresident.ui.components.Toaster;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableCellRenderer;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Tab "Ma trận phân quyền" (UI-12b): bảng permission × role. Chế độ xem hiển thị ✓; bấm "Chỉnh sửa" để tích / bỏ tích từng ô,
 * rồi "Lưu thay đổi" (nhập lý do, ghi lịch sử + audit) hoặc "Hủy". "Khôi phục mặc định" đưa một / mọi vai trò về ma trận gốc.
 * Ô khác mặc định có chấm cam. Vai trò ADMIN bị khóa để không tự khóa hệ thống.
 */
final class UserMatrixPanel extends JPanel {

    private static final String[] GROUPS = {"Quản trị", "Cư dân & căn hộ", "Thẻ thông minh", "Tiện ích", "Ví & thanh toán",
            "Bưu phẩm", "Yêu cầu dịch vụ", "Báo cáo", "Khác"};
    private static final Color AMBER = Theme.hex("#F59E0B");

    private final UserService svc;
    private final PermissionService permSvc = new PermissionService();
    private final Runnable onChanged;
    private final JPanel holder = new JPanel(new BorderLayout());
    private final StateView state = new StateView(holder);
    private final JLabel status = Theme.label("", Theme.FONT_LABEL, Theme.TEXT_SECONDARY);
    private final JButton editBtn = Buttons.secondary("Chỉnh sửa", "pen");
    private final JButton saveBtn = Buttons.primary("Lưu thay đổi", "check");
    private final JButton cancelBtn = Buttons.secondary("Hủy");
    private final JButton resetBtn = Buttons.secondary("Khôi phục mặc định", "arrows-rotate");

    private int seq;
    private boolean editing;
    private PermissionMatrix matrix;
    private int[] rowPerm = new int[0];                    // hàng model -> chỉ số permission (-1 = hàng tổng)
    private final Map<String, Boolean> pending = new HashMap<>();   // "r|p" -> giá trị mong muốn (khác đã lưu)
    private DataTable dataTable;

    UserMatrixPanel(UserService svc, Runnable onChanged) {
        super(new BorderLayout(0, 12));
        this.svc = svc;
        this.onChanged = onChanged;
        setOpaque(false);
        holder.setOpaque(false);

        editBtn.addActionListener(e -> setEditing(true));
        cancelBtn.addActionListener(e -> { pending.clear(); setEditing(false); refreshView(); });
        saveBtn.addActionListener(e -> save());
        resetBtn.addActionListener(e -> reset());

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        buttons.setOpaque(false);
        buttons.add(resetBtn);
        buttons.add(cancelBtn);
        buttons.add(saveBtn);
        buttons.add(editBtn);
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 14, 0));
        left.setOpaque(false);
        left.add(status);
        left.add(legend());
        JPanel bar = new JPanel(new BorderLayout());
        bar.setOpaque(false);
        bar.add(left, BorderLayout.WEST);
        bar.add(buttons, BorderLayout.EAST);
        add(bar, BorderLayout.NORTH);
        add(state, BorderLayout.CENTER);
        JLabel note = Theme.label("Quyền thật được kiểm ở service layer (Guard.require); ẩn/hiện nút trên UI chỉ hỗ trợ trải nghiệm. "
                + "Vai trò ADMIN được khóa. Mọi thay đổi được ghi vào lịch sử phân quyền và audit; người dùng thuộc vai trò bị sửa nên đăng nhập lại để chắc chắn áp dụng.",
                Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
        add(note, BorderLayout.SOUTH);
        setEditing(false);
    }

    private JComponent legend() {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 0));
        p.setOpaque(false);
        p.add(legendItem(AMBER, "Khác mặc định"));
        p.add(legendItem(Theme.PRIMARY, "Chưa lưu"));
        return p;
    }

    private static JComponent legendItem(Color c, String text) {
        JLabel l = Theme.label(text, Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
        l.setIcon(new Icon() {
            @Override public void paintIcon(Component cmp, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(c);
                g2.fillOval(x, y + 1, 8, 8);
                g2.dispose();
            }
            @Override public int getIconWidth() { return 8; }
            @Override public int getIconHeight() { return 10; }
        });
        l.setIconTextGap(6);
        return l;
    }

    void reload() {
        int my = ++seq;
        state.showLoading("Đang tải ma trận phân quyền…");
        Async.run(svc::permissionMatrix, m -> { if (my == seq) { matrix = m; pending.clear(); setEditing(false); buildTable(); } },
                e -> { if (my == seq) state.showError(e, this::reload); });
    }

    private void setEditing(boolean on) {
        editing = on;
        editBtn.setVisible(!on);
        saveBtn.setVisible(on);
        cancelBtn.setVisible(on);
        resetBtn.setVisible(!on);
        updateStatus();
        if (dataTable != null) dataTable.table().repaint();
    }

    private void updateStatus() {
        if (!editing) status.setText("Đang xem — bấm “Chỉnh sửa” để tích / bỏ tích quyền");
        else status.setText(pending.isEmpty() ? "Đang chỉnh sửa — bấm vào ô để đổi quyền" : "Đang chỉnh sửa — " + pending.size() + " thay đổi chưa lưu");
        saveBtn.setEnabled(!pending.isEmpty());
    }

    // ------------------------------------------------------------------ dựng bảng

    private void buildTable() {
        PermissionMatrix m = matrix;
        if (m.permissions().isEmpty()) { state.showEmpty("shield", "Chưa có quyền nào trong cơ sở dữ liệu", null, null); return; }
        List<RoleInfo> roles = m.roles();
        List<String> cols = new ArrayList<>(List.of("Nhóm", "Mã quyền", "Mô tả"));
        for (RoleInfo r : roles) cols.add(UserFormDialog.roleLabel(r.roleCode()) + ("ADMIN".equals(r.roleCode()) ? " (khóa)" : ""));
        DataTable t = new DataTable(cols.toArray(new String[0]));
        dataTable = t;

        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < m.permissions().size(); i++) order.add(i);
        order.sort(Comparator.<Integer>comparingInt(i -> groupIndex(m.permissions().get(i).permissionCode()))
                .thenComparingInt(i -> enumOrder(m.permissions().get(i).permissionCode())));

        List<Object[]> rows = new ArrayList<>();
        rowPerm = new int[order.size() + 1];
        int prevGroup = -1, n = 0;
        for (int i : order) {
            PermissionInfo p = m.permissions().get(i);
            int g = groupIndex(p.permissionCode());
            Object[] r = new Object[cols.size()];
            r[0] = g != prevGroup ? GROUPS[g] : "";
            prevGroup = g;
            r[1] = p.permissionCode();
            r[2] = p.description() == null ? "" : p.description();
            for (int k = 0; k < roles.size(); k++) r[3 + k] = current(i, k);
            rows.add(r);
            rowPerm[n++] = i;
        }
        Object[] sum = new Object[cols.size()];
        sum[0] = "";
        sum[1] = "TỔNG SỐ QUYỀN";
        sum[2] = m.permissions().size() + " quyền trong hệ thống";
        for (int k = 0; k < roles.size(); k++) sum[3 + k] = 0;
        rows.add(sum);
        rowPerm[n] = -1;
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
        Renderer rd = new Renderer();
        for (int c = 0; c < jt.getColumnCount(); c++) jt.getColumnModel().getColumn(c).setCellRenderer(rd);
        jt.setPreferredScrollableViewportSize(new Dimension(900, 14 * 33));
        jt.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) { cellClicked(jt, e); }
        });
        jt.addMouseMotionListener(new MouseAdapter() {
            @Override public void mouseMoved(MouseEvent e) {
                int[] rc = hit(jt, e);
                jt.setCursor(Cursor.getPredefinedCursor(rc != null && editable(rc[1]) ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
            }
        });
        holder.removeAll();
        holder.add(t, BorderLayout.CENTER);
        holder.revalidate();
        recomputeTotals();
        updateStatus();
        state.showContent();
    }

    private void refreshView() {
        if (matrix == null || dataTable == null) return;
        DefaultTableModel model = (DefaultTableModel) dataTable.table().getModel();
        for (int row = 0; row < rowPerm.length; row++) {
            int p = rowPerm[row];
            if (p < 0) continue;
            for (int k = 0; k < matrix.roles().size(); k++) model.setValueAt(current(p, k), row, 3 + k);
        }
        recomputeTotals();
        updateStatus();
        dataTable.table().repaint();
    }

    private void recomputeTotals() {
        DefaultTableModel model = (DefaultTableModel) dataTable.table().getModel();
        int sumRow = rowPerm.length - 1;
        for (int k = 0; k < matrix.roles().size(); k++) {
            int total = 0;
            for (int p = 0; p < matrix.permissions().size(); p++) if (current(p, k)) total++;
            model.setValueAt(total, sumRow, 3 + k);
        }
    }

    private boolean current(int p, int r) {
        Boolean v = pending.get(r + "|" + p);
        return v != null ? v : matrix.granted(p, r);
    }

    private static Boolean defaultOf(PermissionMatrix m, int p, int r) {
        return PermissionService.defaultOf(m.roles().get(r).roleCode(), m.permissions().get(p).permissionCode());
    }

    // ------------------------------------------------------------------ tương tác

    private boolean editable(int role) { return editing && !"ADMIN".equals(matrix.roles().get(role).roleCode()); }

    /** @return {hàng model, chỉ số role} của ô dưới chuột, hoặc null nếu không phải ô quyền. */
    private int[] hit(JTable jt, MouseEvent e) {
        int vr = jt.rowAtPoint(e.getPoint()), vc = jt.columnAtPoint(e.getPoint());
        if (vr < 0 || vc < 3) return null;
        int mr = jt.convertRowIndexToModel(vr);
        if (mr >= rowPerm.length || rowPerm[mr] < 0) return null;
        return new int[]{mr, vc - 3};
    }

    private void cellClicked(JTable jt, MouseEvent e) {
        int[] rc = hit(jt, e);
        if (rc == null || !editable(rc[1])) return;
        int p = rowPerm[rc[0]], r = rc[1];
        boolean saved = matrix.granted(p, r), now = current(p, r);
        String key = r + "|" + p;
        if (!now == saved) pending.remove(key); else pending.put(key, !now);
        ((DefaultTableModel) jt.getModel()).setValueAt(current(p, r), rc[0], 3 + r);
        recomputeTotals();
        updateStatus();
        jt.repaint();
    }

    private List<PermissionChange> pendingChanges() {
        List<PermissionChange> out = new ArrayList<>();
        for (Map.Entry<String, Boolean> e : pending.entrySet()) {
            String[] k = e.getKey().split("\\|");
            out.add(new PermissionChange(matrix.roles().get(Integer.parseInt(k[0])).roleCode(),
                    matrix.permissions().get(Integer.parseInt(k[1])).permissionCode(), e.getValue()));
        }
        return out;
    }

    private void save() {
        if (pending.isEmpty()) return;
        String reason = Dialogs.text(this, "Lưu thay đổi phân quyền", "Lý do thay đổi (" + pending.size() + " ô)", "");
        if (reason == null) return;
        List<PermissionChange> changes = pendingChanges();
        Buttons.busy(saveBtn, true, "Đang lưu…");
        Async.run(() -> permSvc.apply(changes, reason), n -> {
            Buttons.busy(saveBtn, false, null);
            Toaster.success(this, "Đã lưu " + n + " thay đổi phân quyền.");
            onChanged.run();
            reload();
        }, e -> { Buttons.busy(saveBtn, false, null); Dialogs.error(this, e); });
    }

    private void reset() {
        if (matrix == null) return;
        List<String> opts = new ArrayList<>();
        opts.add("Tất cả vai trò");
        for (RoleInfo r : matrix.roles()) if (!"ADMIN".equals(r.roleCode())) opts.add(r.roleCode());
        Object pick = JOptionPane.showInputDialog(this, "Chọn phạm vi khôi phục về quyền gốc:", "Khôi phục mặc định",
                JOptionPane.QUESTION_MESSAGE, null, opts.toArray(), opts.get(0));
        if (pick == null) return;
        String role = opts.get(0).equals(pick) ? null : (String) pick;
        int diff = 0;
        for (int r = 0; r < matrix.roles().size(); r++) {
            if (role != null && !role.equals(matrix.roles().get(r).roleCode())) continue;
            for (int p = 0; p < matrix.permissions().size(); p++) {
                Boolean d = defaultOf(matrix, p, r);
                if (d != null && d != matrix.granted(p, r)) diff++;
            }
        }
        if (diff == 0) { Toaster.info(this, "Quyền đang đúng mặc định, không cần khôi phục."); return; }
        if (!Dialogs.confirm(this, "Khôi phục mặc định", "Khôi phục " + diff + " ô quyền của " + (role == null ? "tất cả vai trò" : role)
                + " về ma trận gốc? Thao tác được ghi vào lịch sử.", true, "Khôi phục", "Hủy")) return;
        String reason = Dialogs.text(this, "Lý do khôi phục", "Lý do", "Khôi phục quyền mặc định");
        if (reason == null) return;
        Async.run(() -> permSvc.resetToDefault(role, reason), n -> {
            Toaster.success(this, "Đã khôi phục " + n + " ô quyền về mặc định.");
            onChanged.run();
            reload();
        }, e -> Dialogs.error(this, e));
    }

    // ------------------------------------------------------------------ nhóm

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

    // ------------------------------------------------------------------ vẽ ô

    private final class Renderer implements TableCellRenderer {
        private final Cell cell = new Cell();

        @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean foc, int row, int col) {
            int mr = t.convertRowIndexToModel(row);
            cell.reset(mr, col, v);
            return cell;
        }
    }

    private final class Cell extends JComponent {
        private int mr, col;
        private Object value;
        private boolean sum, modified, changed, locked;

        void reset(int mr, int col, Object v) {
            this.mr = mr; this.col = col; this.value = v;
            sum = mr >= rowPerm.length - 1;
            modified = changed = locked = false;
            if (!sum && col >= 3 && matrix != null) {
                int p = rowPerm[mr], r = col - 3;
                Boolean def = defaultOf(matrix, p, r);
                modified = def != null && def != matrix.granted(p, r) && !pending.containsKey(r + "|" + p);
                changed = pending.containsKey(r + "|" + p);
                locked = "ADMIN".equals(matrix.roles().get(r).roleCode());
            }
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            int w = getWidth(), h = getHeight();
            Color bg = sum ? Theme.TABLE_HEADER_BG : mr % 2 == 1 ? Theme.TABLE_ZEBRA : Theme.SURFACE;
            if (changed) bg = Theme.alpha(Theme.PRIMARY, 22).equals(bg) ? bg : blend(bg, Theme.PRIMARY, 0.12f);
            else if (modified) bg = blend(bg, AMBER, 0.14f);
            g2.setColor(bg);
            g2.fillRect(0, 0, w, h);
            if (col >= 3 && !sum) {
                boolean on = Boolean.TRUE.equals(value);
                if (editing && !locked) {
                    int s = 16, x = (w - s) / 2, y = (h - s) / 2;
                    if (on) {
                        g2.setColor(Theme.PRIMARY);
                        g2.fill(new RoundRectangle2D.Float(x, y, s, s, 5, 5));
                        g2.setColor(Color.WHITE);
                        g2.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                        g2.drawPolyline(new int[]{x + 4, x + 7, x + 12}, new int[]{y + 8, y + 11, y + 5}, 3);
                    } else {
                        g2.setColor(Theme.SURFACE);
                        g2.fill(new RoundRectangle2D.Float(x, y, s, s, 5, 5));
                        g2.setColor(Theme.TEXT_DISABLED);
                        g2.setStroke(new BasicStroke(1.4f));
                        g2.draw(new RoundRectangle2D.Float(x + .7f, y + .7f, s - 1.4f, s - 1.4f, 5, 5));
                    }
                } else if (on) {
                    com.smartresident.ui.theme.Icons.get("check", 13, locked ? Theme.TEXT_DISABLED : Theme.SUCCESS)
                            .paintIcon(this, g2, (w - 13) / 2, (h - 13) / 2);
                }
                if (modified || changed) {
                    g2.setColor(changed ? Theme.PRIMARY : AMBER);
                    g2.fillOval(w - 12, 5, 7, 7);
                }
            } else {
                String text = value == null ? "" : value.toString();
                Font f = Theme.FONT_BODY;
                Color fg = Theme.TEXT;
                if (col == 0 || sum || value instanceof Integer) f = Theme.FONT_LABEL_BOLD.deriveFont(12f);
                if ((col == 1 && !sum) || col == 2) fg = Theme.TEXT_SECONDARY;
                g2.setFont(f);
                g2.setColor(fg);
                FontMetrics fm = g2.getFontMetrics();
                int x = 12;
                if (value instanceof Integer) x = (w - fm.stringWidth(text)) / 2;
                g2.drawString(text, x, (h - fm.getHeight()) / 2 + fm.getAscent());
            }
            g2.dispose();
        }

        private Color blend(Color a, Color b, float t) {
            return new Color(Math.round(a.getRed() * (1 - t) + b.getRed() * t), Math.round(a.getGreen() * (1 - t) + b.getGreen() * t),
                    Math.round(a.getBlue() * (1 - t) + b.getBlue() * t));
        }
    }
}
