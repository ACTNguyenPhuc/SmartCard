package com.smartresident.admin;

import com.smartresident.audit.Audit;
import com.smartresident.db.Db;
import com.smartresident.db.Page;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.security.Role;
import com.smartresident.security.Session;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Chỉnh sửa ma trận phân quyền (FR-24): lưu thay đổi, khôi phục mặc định, đọc lịch sử. Yêu cầu USER_MANAGE.
 * Vai trò ADMIN bị khóa (không sửa được) để tránh tự khóa hệ thống. Mỗi thay đổi ghi role_permission_history (bất biến)
 * + audit_log trong cùng transaction.
 */
public class PermissionService {

    /** Lưu các thay đổi ô; trả số thay đổi thực sự được áp dụng. */
    public int apply(List<PermissionChange> changes, String reason) {
        Guard.require(Permission.USER_MANAGE);
        if (changes == null || changes.isEmpty()) return 0;
        return Db.tx(c -> applyTx(c, changes, reason, false));
    }

    /** Khôi phục quyền gốc cho một vai trò ({@code roleCode} null = tất cả); trả số ô đã thay đổi. */
    public int resetToDefault(String roleCode, String reason) {
        Guard.require(Permission.USER_MANAGE);
        return Db.tx(c -> {
            PermissionMatrix m = matrixTx(c);
            List<PermissionChange> diff = new ArrayList<>();
            for (int r = 0; r < m.roles().size(); r++) {
                String rc = m.roles().get(r).roleCode();
                if (roleCode != null && !roleCode.equals(rc)) continue;
                for (int p = 0; p < m.permissions().size(); p++) {
                    Boolean def = defaultOf(rc, m.permissions().get(p).permissionCode());
                    if (def != null && def != m.granted(p, r)) diff.add(new PermissionChange(rc, m.permissions().get(p).permissionCode(), def));
                }
            }
            return applyTx(c, diff, reason, true);
        });
    }

    /** Quyền mặc định của ô; null nếu mã không có trong enum. */
    public static Boolean defaultOf(String roleCode, String permissionCode) {
        try { return Permission.valueOf(permissionCode).grantedTo(Role.fromCode(roleCode)); }
        catch (IllegalArgumentException e) { return null; }
    }

    public Page<PermissionHistoryEntry> history(int page, int pageSize) {
        Guard.require(Permission.USER_MANAGE);
        int size = Page.clampSize(pageSize);
        int pg = Math.max(1, page);
        return Db.tx(c -> {
            PermissionStore.ensureSchema(c);
            int total;
            try (PreparedStatement ps = c.prepareStatement("SELECT count(*) FROM role_permission_history");
                 ResultSet rs = ps.executeQuery()) { rs.next(); total = rs.getInt(1); }
            List<PermissionHistoryEntry> items = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT h.history_id, h.event_time, u.username, r.role_code, p.permission_code, h.action, h.reason "
                            + "FROM role_permission_history h JOIN app_role r ON r.role_id = h.role_id "
                            + "JOIN permission p ON p.permission_id = h.permission_id LEFT JOIN app_user u ON u.user_id = h.actor_id "
                            + "ORDER BY h.event_time DESC, h.history_id DESC LIMIT ? OFFSET ?")) {
                ps.setInt(1, size);
                ps.setInt(2, Page.offset(pg, size));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Timestamp t = rs.getTimestamp(2);
                        items.add(new PermissionHistoryEntry(rs.getLong(1), t == null ? null : t.toLocalDateTime(),
                                rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7)));
                    }
                }
            }
            return new Page<>(items, total, pg, size);
        });
    }

    // ------------------------------------------------------------------ nội bộ

    private int applyTx(Connection c, List<PermissionChange> changes, String reason, boolean reset) throws SQLException {
        PermissionStore.ensureSchema(c);
        Map<String, UUID> roleIds = ids(c, "SELECT role_code, role_id FROM app_role");
        Map<String, UUID> permIds = ids(c, "SELECT permission_code, permission_id FROM permission");
        Session s = Guard.session();
        String note = reason == null || reason.isBlank() ? null : reason.trim();
        int applied = 0;
        Map<String, List<String>> perRole = new LinkedHashMap<>();
        for (PermissionChange ch : changes) {
            if ("ADMIN".equals(ch.roleCode())) {
                throw new AppException(ErrorCode.VALIDATION_ERROR, "Quyền của vai trò ADMIN được khóa, không thể chỉnh sửa.");
            }
            UUID rid = roleIds.get(ch.roleCode());
            UUID pid = permIds.get(ch.permissionCode());
            if (rid == null || pid == null) continue;
            int n;
            if (ch.grant()) {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO role_permission (role_id, permission_id) VALUES (?, ?) ON CONFLICT DO NOTHING")) {
                    ps.setObject(1, rid); ps.setObject(2, pid);
                    n = ps.executeUpdate();
                }
            } else {
                try (PreparedStatement ps = c.prepareStatement("DELETE FROM role_permission WHERE role_id = ? AND permission_id = ?")) {
                    ps.setObject(1, rid); ps.setObject(2, pid);
                    n = ps.executeUpdate();
                }
            }
            if (n == 0) continue;   // đã đúng trạng thái
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO role_permission_history (role_id, permission_id, action, reason, actor_id) VALUES (?,?,?,?,?)")) {
                ps.setObject(1, rid);
                ps.setObject(2, pid);
                ps.setString(3, (reset ? "RESET_" : "") + (ch.grant() ? "GRANTED" : "REVOKED"));
                ps.setString(4, note);
                ps.setObject(5, s.userId());
                ps.executeUpdate();
            }
            perRole.computeIfAbsent(ch.roleCode(), k -> new ArrayList<>()).add((ch.grant() ? "+" : "-") + ch.permissionCode());
            applied++;
        }
        if (applied > 0) {
            for (Map.Entry<String, List<String>> e : perRole.entrySet()) {
                Audit.logCritical(c, reset ? "ROLE_PERMISSION_RESET" : "ROLE_PERMISSION_CHANGE", "ROLE", e.getKey(), Audit.SUCCESS,
                        Map.of("changes", String.join(", ", e.getValue()), "reason", note == null ? "" : note));
            }
            refreshOwnSession();
        }
        return applied;
    }

    /** Nếu vai trò của chính người đang đăng nhập vừa đổi quyền thì áp dụng ngay (không cần đăng nhập lại). */
    private static void refreshOwnSession() {
        Session s = Session.current();
        if (s != null) s.refreshPermissions(PermissionStore.effective(s.role()));
    }

    private static PermissionMatrix matrixTx(Connection c) throws SQLException {
        return new UserService().permissionMatrixTx(c);
    }

    private static Map<String, UUID> ids(Connection c, String sql) throws SQLException {
        Map<String, UUID> m = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) m.put(rs.getString(1), rs.getObject(2, UUID.class));
        }
        return m;
    }
}
