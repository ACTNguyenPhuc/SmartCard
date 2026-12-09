package com.smartresident.ui.screens;

import com.smartresident.admin.RoleInfo;
import com.smartresident.admin.UserRecord;
import com.smartresident.admin.UserService;
import com.smartresident.db.Page;
import com.smartresident.error.AppException;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.DataTable;
import com.smartresident.ui.components.Dialogs;
import com.smartresident.ui.components.PaginationBar;
import com.smartresident.ui.components.SearchBar;
import com.smartresident.ui.components.StateView;
import com.smartresident.ui.components.Toaster;
import com.smartresident.ui.shell.ScreenPanel;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * UI-12 / UI-12b — Người dùng & phân quyền (FR-24). Tab "Người dùng": tìm/lọc, bảng + phân trang, panel chi tiết với thao tác
 * (sửa, đổi vai trò, bật/tắt, mở khóa, đặt lại mật khẩu) và lịch sử thay đổi. Tab "Ma trận phân quyền": permission × role (chỉ đọc).
 * Quyền thật do {@link UserService} kiểm (USER_MANAGE); UI chỉ ẩn nút.
 */
public class UserScreen extends ScreenPanel implements UserDetailPanel.Actions {
    private static final int PAGE_SIZE = 10;

    private final UserService svc = new UserService();
    private final JTabbedPane tabs = new JTabbedPane();

    private final SearchBar search = new SearchBar("Tìm kiếm", "Tên đăng nhập, họ tên, email…");
    private JComboBox<String> roleFilter, statusFilter;
    private final DataTable table = new DataTable("ID", "Username", "Họ tên", "Vai trò", "Trạng thái", "Đăng nhập cuối", "Thao tác");
    private final PaginationBar pager = new PaginationBar().unit("tài khoản");
    private final JPanel listBody = new JPanel(new BorderLayout(0, 12));
    private final StateView state = new StateView(listBody);
    private final UserDetailPanel detail = new UserDetailPanel(this);
    private final PermissionHistoryPanel permHistory = new PermissionHistoryPanel();
    private final UserMatrixPanel matrix = new UserMatrixPanel(svc, permHistory::reload);

    private final Map<String, UserRecord> byId = new HashMap<>();
    private List<RoleInfo> roles = List.of();
    private int loadSeq, historySeq, currentPage = 1;

    public UserScreen() {
        add(buildTabs(), BorderLayout.CENTER);
    }

    @Override public String title() { return "Người dùng & phân quyền"; }

    @Override public void onShow() {
        Async.run(svc::roles, r -> roles = r, e -> { /* danh sách vai trò chỉ cần cho hộp thoại; lỗi sẽ hiện khi tải bảng */ });
        load(1, null);
        matrix.reload();
        permHistory.reload();
    }

    // ------------------------------------------------------------------------------------------ dựng UI

    private JComponent buildTabs() {
        tabs.putClientProperty("JTabbedPane.tabType", "underlined");
        tabs.putClientProperty("JTabbedPane.tabHeight", 40);
        tabs.putClientProperty("JTabbedPane.tabInsets", new Insets(0, 16, 0, 16));
        tabs.putClientProperty("JTabbedPane.tabAreaInsets", new Insets(0, 0, 0, 0));
        tabs.putClientProperty("JTabbedPane.minimumTabWidth", 60);
        tabs.putClientProperty("FlatLaf.style", "underlineColor:" + Theme.hex(Theme.PRIMARY) + ";selectedForeground:" + Theme.hex(Theme.PRIMARY)
                + ";hoverColor:" + Theme.hex(Theme.HOVER_BG) + ";tabSelectionHeight:2");
        tabs.setFont(Theme.FONT_LABEL.deriveFont(Font.PLAIN, 14f));
        tabs.setBackground(Theme.BG);
        tabs.addTab("Người dùng", buildUsersTab());
        tabs.addTab("Ma trận phân quyền", pad(matrix));
        tabs.addTab("Lịch sử phân quyền", pad(permHistory));
        return tabs;
    }

    private static JComponent pad(JComponent c) {
        JPanel p = new JPanel(new BorderLayout());
        p.setOpaque(false);
        p.setBorder(BorderFactory.createEmptyBorder(16, 0, 0, 0));
        p.add(c, BorderLayout.CENTER);
        return p;
    }

    private JComponent buildUsersTab() {
        search.onSearch(s -> load(1, null));
        search.onFilterChange(() -> load(1, null));
        String[] roleOpts = new String[com.smartresident.security.Role.values().length + 1];
        roleOpts[0] = "Tất cả";
        for (int i = 0; i < com.smartresident.security.Role.values().length; i++) roleOpts[i + 1] = com.smartresident.security.Role.values()[i].name();
        roleFilter = search.addFilter("Vai trò", roleOpts);
        statusFilter = search.addFilter("Trạng thái", "Tất cả", "ACTIVE", "DISABLED", "LOCKED");
        roleFilter.setPreferredSize(new Dimension(170, Theme.CONTROL_HEIGHT));
        statusFilter.setPreferredSize(new Dimension(170, Theme.CONTROL_HEIGHT));
        if (Guard.can(Permission.USER_MANAGE)) {
            JButton add = Buttons.primary("Thêm người dùng", "plus");
            add.addActionListener(e -> addUser());
            search.addTrailing(add);
        }

        table.statusColumns(4);
        table.actionColumn(6, row -> "LOCKED".equals(row[4]) ? new String[]{"Mở khóa"} : new String[]{"Sửa"}, (row, label) -> {
            UserRecord u = byId.get(String.valueOf(row[0]));
            if (u == null) return;
            if (label.equals("Mở khóa")) unlock(u); else edit(u);
        });
        table.onSelect(row -> {
            if (row == null) { detail.clear(); return; }
            UserRecord u = byId.get(String.valueOf(row[0]));
            if (u != null) select(u);
        });
        table.table().removeColumn(table.table().getColumnModel().getColumn(0));   // cột ID ẩn (vẫn nằm trong model)
        table.columnWidths(120, 170, 100, 110, 130, 90);
        table.table().setPreferredScrollableViewportSize(new Dimension(700, (PAGE_SIZE) * (Theme.ROW_HEIGHT + 1)));

        pager.onPage(p -> load(p, null));
        listBody.setOpaque(false);
        listBody.add(table, BorderLayout.CENTER);
        listBody.add(pager, BorderLayout.SOUTH);

        JPanel center = new JPanel(new BorderLayout(16, 0));
        center.setOpaque(false);
        center.add(state, BorderLayout.CENTER);
        center.add(detail, BorderLayout.EAST);

        JPanel p = new JPanel(new BorderLayout(0, 16));
        p.setOpaque(false);
        p.setBorder(BorderFactory.createEmptyBorder(16, 0, 0, 0));
        p.add(search, BorderLayout.NORTH);
        p.add(center, BorderLayout.CENTER);
        return p;
    }

    // ------------------------------------------------------------------------------------------ nạp dữ liệu

    private void load(int page, UUID keepSelection) {
        int my = ++loadSeq;
        currentPage = page;
        String kw = search.text().isEmpty() ? null : search.text();
        String role = search.filterValue(0), status = search.filterValue(1);
        state.showLoading("Đang tải danh sách người dùng…");
        Async.run(() -> svc.list(kw, status, role, page, PAGE_SIZE), res -> {
            if (my == loadSeq) apply(res, keepSelection, kw != null || role != null || status != null);
        }, e -> {
            if (my == loadSeq) state.showError(e, () -> load(page, keepSelection));
        });
    }

    private void apply(Page<UserRecord> res, UUID keep, boolean filtered) {
        byId.clear();
        List<Object[]> rows = new ArrayList<>();
        for (UserRecord u : res.items()) {
            byId.put(u.userId().toString(), u);
            rows.add(new Object[]{u.userId().toString(), u.username(), u.fullName(), UserFormDialog.roleLabel(u.roleCode()),
                    u.status(), u.lastLoginAt() == null ? null : AuditFormat.shortTime(u.lastLoginAt()), ""});
        }
        currentPage = res.page();
        table.setRows(rows);
        pager.update(res.page(), res.pageSize(), res.total());
        detail.clear();
        if (res.total() == 0) {
            state.showEmpty("users", filtered ? "Không có tài khoản phù hợp với bộ lọc" : "Chưa có tài khoản nào", null, null);
            return;
        }
        state.showContent();
        if (keep != null) {
            for (int i = 0; i < table.rowCount(); i++) {
                if (keep.toString().equals(String.valueOf(table.rowAt(i)[0]))) {
                    int v = table.table().convertRowIndexToView(i);
                    if (v >= 0) table.table().setRowSelectionInterval(v, v);
                    break;
                }
            }
        }
    }

    private void select(UserRecord u) {
        detail.show(u);
        int my = ++historySeq;
        Async.run(() -> svc.history(u.userId(), 1, 5), page -> { if (my == historySeq) detail.setHistory(u, page.items()); },
                e -> { if (my == historySeq) detail.setHistoryError(u, "Không tải được lịch sử (" + e.correlationId() + ")"); });
    }

    private void reloadKeeping(UserRecord u) { load(currentPage, u == null ? null : u.userId()); }

    private void withRoles(Runnable then) {
        if (!roles.isEmpty()) { then.run(); return; }
        Async.run(this, svc::roles, r -> { roles = r; then.run(); });
    }

    // ------------------------------------------------------------------------------------------ thao tác

    private void addUser() {
        withRoles(() -> new UserFormDialog(this, svc, roles, saved -> {
            Toaster.success(this, "Đã tạo tài khoản " + saved.username());
            search.reset();
            load(1, saved.userId());
        }).showDialog());
    }

    @Override public void edit(UserRecord u) {
        new UserFormDialog(this, svc, u, saved -> {
            Toaster.success(this, "Đã cập nhật " + saved.username());
            reloadKeeping(saved);
        }).showDialog();
    }

    @Override public void changeRole(UserRecord u) {
        withRoles(() -> new UserFormDialog.RoleDialog(this, svc, roles, u, saved -> {
            Toaster.success(this, "Đã đổi vai trò của " + saved.username() + " thành " + UserFormDialog.roleLabel(saved.roleCode()));
            reloadKeeping(saved);
        }).showDialog());
    }

    @Override public void toggleStatus(UserRecord u) {
        boolean disable = !"DISABLED".equals(u.status());
        String msg = disable
                ? "Vô hiệu hóa tài khoản " + u.username() + " (" + u.fullName() + ")? Người dùng sẽ không đăng nhập được cho tới khi được kích hoạt lại."
                : "Kích hoạt lại tài khoản " + u.username() + " (" + u.fullName() + ")?";
        if (!Dialogs.confirm(this, disable ? "Vô hiệu hóa tài khoản" : "Kích hoạt tài khoản", msg, disable,
                disable ? "Vô hiệu hóa" : "Kích hoạt", "Hủy")) return;
        String target = disable ? "DISABLED" : "ACTIVE";
        Async.run(this, () -> svc.setStatus(u.userId(), target), saved -> {
            Toaster.success(this, disable ? "Đã vô hiệu hóa " + saved.username() : "Đã kích hoạt " + saved.username());
            reloadKeeping(saved);
        });
    }

    @Override public void unlock(UserRecord u) {
        if (!Dialogs.confirm(this, "Mở khóa tài khoản", "Mở khóa tài khoản " + u.username() + " (" + u.fullName()
                + ")? Bộ đếm đăng nhập sai sẽ được đặt lại.", false, "Mở khóa", "Hủy")) return;
        Async.run(this, () -> svc.unlock(u.userId()), saved -> {
            Toaster.success(this, "Đã mở khóa " + saved.username());
            reloadKeeping(saved);
        });
    }

    @Override public void resetPassword(UserRecord u) {
        new UserFormDialog.PasswordDialog(this, svc, u, () -> {
            Toaster.success(this, "Đã đặt lại mật khẩu cho " + u.username());
            reloadKeeping(u);
        }).showDialog();
    }

    // ------------------------------------------------------------------------------------------ chụp ảnh (DemoMain)

    /**
     * Biến thể cho tools/demo.sh --screens "User#...": {@code users} | {@code matrix} | {@code select-<username>} |
     * {@code add-dialog} | {@code add-dialog-invalid} | {@code edit-dialog} | {@code role-dialog} | {@code password-dialog}.
     * Trả {@link Window} nếu là hộp thoại (đã prepare, chưa hiện), ngược lại null.
     */
    public Object shotVariant(String v) {
        if (v.equals("users")) { tabs.setSelectedIndex(0); return null; }
        if (v.equals("matrix")) { tabs.setSelectedIndex(1); return null; }
        if (v.startsWith("select-")) { tabs.setSelectedIndex(0); selectByUsername(v.substring(7)); return null; }
        tabs.setSelectedIndex(0);
        UserRecord u = detail.current() != null ? detail.current() : first();
        switch (v) {
            case "add-dialog": return new UserFormDialog(this, svc, roles, s -> {}).prepare();
            case "add-dialog-invalid": {
                UserFormDialog d = new UserFormDialog(this, svc, roles, s -> {});
                d.prepare();
                d.previewValidation();
                return d;
            }
            case "edit-dialog": return new UserFormDialog(this, svc, u, s -> {}).prepare();
            case "role-dialog": return new UserFormDialog.RoleDialog(this, svc, roles, u, s -> {}).prepare();
            case "password-dialog": return new UserFormDialog.PasswordDialog(this, svc, u, () -> {}).prepare();
            default: return null;
        }
    }

    private UserRecord first() { return byId.values().stream().findFirst().orElse(null); }

    private void selectByUsername(String name) {
        for (int i = 0; i < table.rowCount(); i++) {
            if (name.equals(String.valueOf(table.rowAt(i)[1]))) {
                int v = table.table().convertRowIndexToView(i);
                if (v >= 0) table.table().setRowSelectionInterval(v, v);
                return;
            }
        }
    }
}
