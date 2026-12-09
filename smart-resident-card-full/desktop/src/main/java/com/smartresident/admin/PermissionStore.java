package com.smartresident.admin;

import com.smartresident.db.Db;
import com.smartresident.security.Permission;
import com.smartresident.security.Role;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.EnumSet;
import java.util.Set;

/**
 * Quyền hiệu lực của vai trò = bảng role_permission trong DB (đã chỉnh sửa qua ma trận phân quyền).
 * Quyền mặc định (gốc) là enum {@link Permission}; DB không đọc được hoặc chưa seed thì dùng mặc định.
 */
public final class PermissionStore {
    private PermissionStore() {}

    static final String HISTORY_DDL = """
            CREATE TABLE IF NOT EXISTS role_permission_history (
                history_id    BIGSERIAL   PRIMARY KEY,
                role_id       UUID        NOT NULL REFERENCES app_role   (role_id)       ON DELETE RESTRICT,
                permission_id UUID        NOT NULL REFERENCES permission (permission_id) ON DELETE RESTRICT,
                action        VARCHAR(15) NOT NULL,
                reason        TEXT,
                actor_id      UUID        REFERENCES app_user (user_id) ON DELETE RESTRICT,
                event_time    TIMESTAMPTZ NOT NULL DEFAULT now(),
                CONSTRAINT ck_role_permission_history_action CHECK (action IN ('GRANTED','REVOKED','RESET_GRANTED','RESET_REVOKED'))
            )""";
    static final String HISTORY_INDEX =
            "CREATE INDEX IF NOT EXISTS ix_role_permission_history_time ON role_permission_history (event_time DESC)";

    private static volatile boolean ensured;

    /** Tạo bảng lịch sử nếu DB được dựng từ schema cũ. */
    static void ensureSchema(Connection c) throws SQLException {
        if (ensured) return;
        try (Statement st = c.createStatement()) {
            st.execute(HISTORY_DDL);
            st.execute(HISTORY_INDEX);
        }
        ensured = true;
    }

    public static boolean isDefault(Role role, Permission p) { return p.grantedTo(role); }

    /** Quyền hiệu lực của vai trò; lỗi DB / chưa có dữ liệu thì dùng mặc định. */
    public static Set<Permission> effective(Role role) {
        Set<Permission> out = EnumSet.noneOf(Permission.class);
        try (Connection c = Db.open();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT p.permission_code FROM role_permission rp JOIN app_role r ON r.role_id = rp.role_id "
                             + "JOIN permission p ON p.permission_id = rp.permission_id WHERE r.role_code = ?");
             PreparedStatement cnt = c.prepareStatement("SELECT count(*) FROM role_permission")) {
            try (ResultSet rs = cnt.executeQuery()) {
                if (!rs.next() || rs.getInt(1) == 0) return defaults(role);
            }
            ps.setString(1, role.name());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    try { out.add(Permission.valueOf(rs.getString(1))); } catch (IllegalArgumentException ignored) { /* quyền lạ */ }
                }
            }
            return out;
        } catch (Exception e) {
            return defaults(role);
        }
    }

    public static Set<Permission> defaults(Role role) {
        Set<Permission> p = EnumSet.noneOf(Permission.class);
        for (Permission x : Permission.values()) if (x.grantedTo(role)) p.add(x);
        return p;
    }
}
