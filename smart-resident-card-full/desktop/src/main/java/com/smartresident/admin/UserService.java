package com.smartresident.admin;

import com.smartresident.audit.Audit;
import com.smartresident.auth.PasswordHasher;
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
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Quản lý tài khoản nhân viên và phân quyền (FR-24). Mọi phương thức yêu cầu USER_MANAGE.
 * Không có thao tác xóa vật lý; không cho vô hiệu hóa / đổi vai trò admin ACTIVE cuối cùng.
 */
public class UserService {

    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9._-]{3,50}");
    private static final Pattern EMAIL = Pattern.compile("[^@\\s]+@[^@\\s]+\\.[^@\\s]+");
    private static final Pattern PHONE = Pattern.compile("[0-9+()\\-\\s.]{8,20}");

    private static final String ROLE_ORDER = "array_position(ARRAY['ADMIN','MANAGER','RECEPTION','SECURITY','FINANCE','FACILITY','RESIDENT'], r.role_code::text)";
    private static final String SELECT_USER =
            "SELECT u.user_id, u.username, u.full_name, u.email, u.phone, u.status, pr.role_code, pr.role_name, "
                    + "u.failed_login_count, u.locked_at, u.last_login_at, u.created_at FROM app_user u "
                    + "LEFT JOIN LATERAL (SELECT r.role_code, r.role_name FROM user_role ur JOIN app_role r ON r.role_id = ur.role_id "
                    + "WHERE ur.user_id = u.user_id ORDER BY " + ROLE_ORDER + " LIMIT 1) pr ON true";

    // ---- đọc ---------------------------------------------------------------------------------

    /** Danh sách có phân trang; keyword khớp username/họ tên/email; status, roleCode null = tất cả. */
    public Page<UserRecord> list(String keyword, String status, String roleCode, int page, int pageSize) {
        Guard.require(Permission.USER_MANAGE);
        int size = Page.clampSize(pageSize);
        int pg = Math.max(1, page);
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (AuditQueryService.notBlank(keyword)) {
            where.append(" AND (u.username ILIKE ? ESCAPE '\\' OR u.full_name ILIKE ? ESCAPE '\\' OR u.email ILIKE ? ESCAPE '\\')");
            String k = AuditQueryService.like(keyword);
            args.add(k); args.add(k); args.add(k);
        }
        if (AuditQueryService.notBlank(status)) { where.append(" AND u.status = ?"); args.add(status.trim().toUpperCase()); }
        if (AuditQueryService.notBlank(roleCode)) {
            where.append(" AND EXISTS (SELECT 1 FROM user_role x JOIN app_role xr ON xr.role_id = x.role_id "
                    + "WHERE x.user_id = u.user_id AND xr.role_code = ?)");
            args.add(roleCode.trim().toUpperCase());
        }
        return Db.tx(c -> {
            int total;
            try (PreparedStatement ps = c.prepareStatement("SELECT count(*) FROM app_user u" + where)) {
                AuditQueryService.bind(ps, args, 1);
                try (ResultSet rs = ps.executeQuery()) { rs.next(); total = rs.getInt(1); }
            }
            List<UserRecord> items = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(SELECT_USER + where + " ORDER BY u.username LIMIT ? OFFSET ?")) {
                int i = AuditQueryService.bind(ps, args, 1);
                ps.setInt(i++, size);
                ps.setInt(i, Page.offset(pg, size));
                try (ResultSet rs = ps.executeQuery()) { while (rs.next()) items.add(map(rs)); }
            }
            return new Page<>(items, total, pg, size);
        });
    }

    public UserRecord get(UUID userId) {
        Guard.require(Permission.USER_MANAGE);
        return Db.tx(c -> load(c, userId, false));
    }

    public List<RoleInfo> roles() {
        Guard.require(Permission.USER_MANAGE);
        return Db.tx(UserService::loadRoles);
    }

    /** Ma trận role x permission đọc từ role_permission (UI-12b). */
    public PermissionMatrix permissionMatrix() {
        Guard.require(Permission.USER_MANAGE);
        return Db.tx(this::permissionMatrixTx);
    }

    PermissionMatrix permissionMatrixTx(Connection c) throws SQLException {
        {
            List<RoleInfo> roles = loadRoles(c);
            List<PermissionInfo> perms = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT permission_id, permission_code, description FROM permission ORDER BY permission_code");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) perms.add(new PermissionInfo(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)));
            }
            Map<UUID, Integer> ri = new LinkedHashMap<>();
            Map<UUID, Integer> pi = new LinkedHashMap<>();
            for (int i = 0; i < roles.size(); i++) ri.put(roles.get(i).roleId(), i);
            for (int i = 0; i < perms.size(); i++) pi.put(perms.get(i).permissionId(), i);
            boolean[][] g = new boolean[perms.size()][roles.size()];
            try (PreparedStatement ps = c.prepareStatement("SELECT role_id, permission_id FROM role_permission");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Integer r = ri.get(rs.getObject(1, UUID.class));
                    Integer p = pi.get(rs.getObject(2, UUID.class));
                    if (r != null && p != null) g[p][r] = true;
                }
            }
            return new PermissionMatrix(roles, perms, g);
        }
    }

    /** Lịch sử thay đổi của một user (audit_log theo entity USER = username), mới nhất trước. */
    public Page<AuditEntry> history(UUID userId, int page, int pageSize) {
        Guard.require(Permission.USER_MANAGE);
        int size = Page.clampSize(pageSize);
        int pg = Math.max(1, page);
        return Db.tx(c -> {
            String username = load(c, userId, false).username();
            int total;
            try (PreparedStatement ps = c.prepareStatement("SELECT count(*) FROM audit_log a WHERE a.entity_type = 'USER' AND a.entity_id = ?")) {
                ps.setString(1, username);
                try (ResultSet rs = ps.executeQuery()) { rs.next(); total = rs.getInt(1); }
            }
            List<AuditEntry> items = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT " + AuditQueryService.columns() + " FROM audit_log a "
                    + "WHERE a.entity_type = 'USER' AND a.entity_id = ? ORDER BY a.event_time DESC, a.audit_id DESC LIMIT ? OFFSET ?")) {
                ps.setString(1, username);
                ps.setInt(2, size);
                ps.setInt(3, Page.offset(pg, size));
                try (ResultSet rs = ps.executeQuery()) { while (rs.next()) items.add(AuditQueryService.map(rs)); }
            }
            return new Page<>(items, total, pg, size);
        });
    }

    // ---- ghi ---------------------------------------------------------------------------------

    public UserRecord create(String username, String fullName, String email, String phone, Role role, char[] password) {
        try {
            Session s = Guard.require(Permission.USER_MANAGE);
            String u = username == null ? "" : username.trim();
            if (!USERNAME.matcher(u).matches()) {
                throw new AppException(ErrorCode.VALIDATION_ERROR, "Tên đăng nhập gồm 3–50 ký tự chữ, số, '.', '_' hoặc '-'.");
            }
            String fn = requireName(fullName);
            String em = optionalEmail(email);
            String ph = optionalPhone(phone);
            if (role == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng chọn vai trò.");
            rejectResidentRole(role);
            String hash = PasswordHasher.hash(password);   // kiểm chính sách mật khẩu + băm
            return Db.tx(c -> {
                UUID id;
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO app_user(username, password_hash, full_name, email, phone) VALUES (?,?,?,?,?) RETURNING user_id")) {
                    ps.setString(1, u);
                    ps.setString(2, hash);
                    ps.setString(3, fn);
                    ps.setString(4, em);
                    ps.setString(5, ph);
                    try (ResultSet rs = ps.executeQuery()) { rs.next(); id = rs.getObject(1, UUID.class); }
                } catch (SQLException e) {
                    if ("23505".equals(e.getSQLState())) {
                        throw new AppException(ErrorCode.CONFLICT, "Tên đăng nhập đã tồn tại.", e);
                    }
                    throw e;
                }
                grant(c, id, role, s.userId(), "Tạo tài khoản");
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("username", u);
                d.put("role", role.name());
                Audit.logCritical(c, "USER_CREATED", "USER", u, Audit.SUCCESS, d);
                return load(c, id, false);
            });
        } finally {
            if (password != null) Arrays.fill(password, '\0');
        }
    }

    public UserRecord create(String username, String fullName, String email, String phone, String roleCode, char[] password) {
        return create(username, fullName, email, phone, parseRole(roleCode), password);
    }

    /** Cập nhật họ tên, email, phone (username không đổi). */
    public UserRecord update(UUID userId, String fullName, String email, String phone) {
        Guard.require(Permission.USER_MANAGE);
        String fn = requireName(fullName);
        String em = optionalEmail(email);
        String ph = optionalPhone(phone);
        return Db.tx(c -> {
            UserRecord old = load(c, userId, true);
            try (PreparedStatement ps = c.prepareStatement("UPDATE app_user SET full_name=?, email=?, phone=? WHERE user_id=?")) {
                ps.setString(1, fn);
                ps.setString(2, em);
                ps.setString(3, ph);
                ps.setObject(4, userId);
                ps.executeUpdate();
            }
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("before", Map.of("fullName", nz(old.fullName()), "email", nz(old.email()), "phone", nz(old.phone())));
            d.put("after", Map.of("fullName", fn, "email", nz(em), "phone", nz(ph)));
            Audit.logCritical(c, "USER_UPDATED", "USER", old.username(), Audit.SUCCESS, d);
            return load(c, userId, false);
        });
    }

    /** Đặt MỘT vai trò chính cho user (thay thế các vai trò cũ). Ghi audit USER_ROLE_CHANGED (trước/sau). */
    public UserRecord assignRole(UUID userId, Role role) {
        Session s = Guard.require(Permission.USER_MANAGE);
        if (role == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng chọn vai trò.");
        rejectResidentRole(role);
        return Db.tx(c -> {
            UserRecord old = load(c, userId, true);
            if (isResidentAccount(c, userId)) {
                throw new AppException(ErrorCode.INVALID_STATE, "Tài khoản cư dân (liên kết hồ sơ cư dân) không đổi vai trò ở đây.");
            }
            List<String> current = currentRoles(c, userId);
            if (current.size() == 1 && current.get(0).equals(role.name())) return old;   // không đổi
            if (isActiveAdmin(old, current) && role != Role.ADMIN) ensureOtherActiveAdmin(c, userId);
            revokeAll(c, userId, s.userId(), "Đổi vai trò");
            grant(c, userId, role, s.userId(), "Đổi vai trò");
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("from", current.isEmpty() ? null : current.get(0));
            d.put("fromAll", current);
            d.put("to", role.name());
            Audit.logCritical(c, "USER_ROLE_CHANGED", "USER", old.username(), Audit.SUCCESS, d);
            return load(c, userId, false);
        });
    }

    public UserRecord assignRole(UUID userId, String roleCode) { return assignRole(userId, parseRole(roleCode)); }

    /** Chuyển ACTIVE / DISABLED. (LOCKED chỉ do hệ thống đặt hoặc {@link #unlock}). */
    public UserRecord setStatus(UUID userId, String status) {
        Session s = Guard.require(Permission.USER_MANAGE);
        String st = status == null ? "" : status.trim().toUpperCase();
        if (!st.equals("ACTIVE") && !st.equals("DISABLED")) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Trạng thái chỉ có thể là ACTIVE hoặc DISABLED.");
        }
        return Db.tx(c -> {
            UserRecord old = load(c, userId, true);
            if (old.status().equals(st)) return old;
            if (st.equals("DISABLED")) {
                if (userId.equals(s.userId())) {
                    throw new AppException(ErrorCode.INVALID_STATE, "Không thể tự vô hiệu hóa tài khoản đang đăng nhập.");
                }
                if (isActiveAdmin(old, currentRoles(c, userId))) ensureOtherActiveAdmin(c, userId);
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE app_user SET status = ?, failed_login_count = CASE WHEN ? = 'ACTIVE' THEN 0 ELSE failed_login_count END, "
                            + "locked_at = CASE WHEN ? = 'ACTIVE' THEN NULL ELSE locked_at END WHERE user_id = ?")) {
                ps.setString(1, st); ps.setString(2, st); ps.setString(3, st); ps.setObject(4, userId);
                ps.executeUpdate();
            }
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("from", old.status());
            d.put("to", st);
            Audit.logCritical(c, "USER_STATUS_CHANGED", "USER", old.username(), Audit.SUCCESS, d);
            return load(c, userId, false);
        });
    }

    /** LOCKED -> ACTIVE, đặt lại bộ đếm đăng nhập sai. */
    public UserRecord unlock(UUID userId) {
        Guard.require(Permission.USER_MANAGE);
        return Db.tx(c -> {
            UserRecord old = load(c, userId, true);
            if (!"LOCKED".equals(old.status())) {
                throw new AppException(ErrorCode.INVALID_STATE, "Tài khoản không ở trạng thái LOCKED.");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE app_user SET status='ACTIVE', failed_login_count=0, locked_at=NULL WHERE user_id=?")) {
                ps.setObject(1, userId);
                ps.executeUpdate();
            }
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("from", "LOCKED");
            d.put("to", "ACTIVE");
            Audit.logCritical(c, "USER_UNLOCKED", "USER", old.username(), Audit.SUCCESS, d);
            return load(c, userId, false);
        });
    }

    /** Đặt lại mật khẩu (Admin). Mật khẩu không bao giờ vào audit. */
    public void resetPassword(UUID userId, char[] newPassword) {
        try {
            Guard.require(Permission.USER_MANAGE);
            String hash = PasswordHasher.hash(newPassword);
            Db.txVoid(c -> {
                UserRecord old = load(c, userId, true);
                boolean resident = isResidentAccount(c, userId);
                // Admin biết mật khẩu vừa đặt: tài khoản cư dân bắt buộc đổi lại ở lần đăng nhập sau
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE app_user SET password_hash = ?, failed_login_count = 0, "
                                + "must_change_password = (must_change_password OR resident_id IS NOT NULL) WHERE user_id = ?")) {
                    ps.setString(1, hash);
                    ps.setObject(2, userId);
                    ps.executeUpdate();
                }
                Map<String, Object> rd = new LinkedHashMap<>();
                if (resident) rd.put("mustChange", true);
                Audit.logCritical(c, "USER_PASSWORD_RESET", "USER", old.username(), Audit.SUCCESS, rd);
            });
        } finally {
            if (newPassword != null) Arrays.fill(newPassword, '\0');
        }
    }

    // ---- nội bộ ------------------------------------------------------------------------------

    /** Vai trò RESIDENT chỉ được cấp cùng liên kết cư dân (ResidentAccountService), không qua màn quản lý nhân viên. */
    private static void rejectResidentRole(Role role) {
        if (role == Role.RESIDENT) {
            throw new AppException(ErrorCode.VALIDATION_ERROR,
                    "Vai trò Cư dân chỉ được cấp tự động khi cấp thẻ (tài khoản gắn với hồ sơ cư dân).");
        }
    }

    private static boolean isResidentAccount(Connection c, UUID userId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT resident_id IS NOT NULL FROM app_user WHERE user_id = ?")) {
            ps.setObject(1, userId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() && rs.getBoolean(1); }
        }
    }

    private static UserRecord load(Connection c, UUID id, boolean lock) throws SQLException {
        if (id == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy người dùng.");
        if (lock) {
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM app_user WHERE user_id = ? FOR UPDATE")) {
                ps.setObject(1, id);
                ps.executeQuery().close();
            }
        }
        try (PreparedStatement ps = c.prepareStatement(SELECT_USER + " WHERE u.user_id = ?")) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy người dùng.");
                return map(rs);
            }
        }
    }

    private static UserRecord map(ResultSet rs) throws SQLException {
        Timestamp lk = rs.getTimestamp(10), ll = rs.getTimestamp(11), ca = rs.getTimestamp(12);
        return new UserRecord(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getString(6), rs.getString(7), rs.getString(8), rs.getInt(9),
                lk == null ? null : lk.toLocalDateTime(), ll == null ? null : ll.toLocalDateTime(),
                ca == null ? null : ca.toLocalDateTime());
    }

    private static List<RoleInfo> loadRoles(Connection c) throws SQLException {
        List<RoleInfo> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT r.role_id, r.role_code, r.role_name, r.description FROM app_role r ORDER BY " + ROLE_ORDER);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) out.add(new RoleInfo(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4)));
        }
        return out;
    }

    private static List<String> currentRoles(Connection c, UUID userId) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT r.role_code FROM user_role ur JOIN app_role r ON r.role_id = ur.role_id WHERE ur.user_id = ? ORDER BY " + ROLE_ORDER)) {
            ps.setObject(1, userId);
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) out.add(rs.getString(1)); }
        }
        return out;
    }

    private static boolean isActiveAdmin(UserRecord u, List<String> roles) {
        return "ACTIVE".equals(u.status()) && roles.contains("ADMIN");
    }

    /** Ném INVALID_STATE nếu không còn admin ACTIVE nào khác {@code except}. Khóa các hàng admin để chống race. */
    private static void ensureOtherActiveAdmin(Connection c, UUID except) throws SQLException {
        int others = 0;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT u.user_id FROM app_user u WHERE u.status = 'ACTIVE' AND u.user_id <> ? AND EXISTS ("
                        + "SELECT 1 FROM user_role ur JOIN app_role r ON r.role_id = ur.role_id "
                        + "WHERE ur.user_id = u.user_id AND r.role_code = 'ADMIN') FOR UPDATE OF u")) {
            ps.setObject(1, except);
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) others++; }
        }
        if (others == 0) {
            throw new AppException(ErrorCode.INVALID_STATE, "Không thể thực hiện: đây là quản trị viên (ADMIN) đang hoạt động cuối cùng.");
        }
    }

    private static void grant(Connection c, UUID userId, Role role, UUID actor, String reason) throws SQLException {
        UUID roleId = roleId(c, role);
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO user_role(user_id, role_id, assigned_by) VALUES (?,?,?)")) {
            ps.setObject(1, userId); ps.setObject(2, roleId); ps.setObject(3, actor);
            ps.executeUpdate();
        }
        history(c, userId, roleId, "GRANTED", reason, actor);
    }

    private static void revokeAll(Connection c, UUID userId, UUID actor, String reason) throws SQLException {
        List<UUID> ids = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT role_id FROM user_role WHERE user_id = ?")) {
            ps.setObject(1, userId);
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) ids.add(rs.getObject(1, UUID.class)); }
        }
        for (UUID rid : ids) history(c, userId, rid, "REVOKED", reason, actor);
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM user_role WHERE user_id = ?")) {
            ps.setObject(1, userId);
            ps.executeUpdate();
        }
    }

    private static void history(Connection c, UUID userId, UUID roleId, String action, String reason, UUID actor) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO user_role_history(user_id, role_id, action, reason, actor_id) VALUES (?,?,?,?,?)")) {
            ps.setObject(1, userId); ps.setObject(2, roleId); ps.setString(3, action); ps.setString(4, reason); ps.setObject(5, actor);
            ps.executeUpdate();
        }
    }

    private static UUID roleId(Connection c, Role role) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT role_id FROM app_role WHERE role_code = ?")) {
            ps.setString(1, role.name());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new AppException(ErrorCode.NOT_FOUND, "Vai trò " + role.name() + " chưa có trong cơ sở dữ liệu.");
                return rs.getObject(1, UUID.class);
            }
        }
    }

    private static Role parseRole(String code) {
        try { return Role.fromCode(code); }
        catch (RuntimeException e) { throw new AppException(ErrorCode.VALIDATION_ERROR, "Vai trò không hợp lệ."); }
    }

    private static String requireName(String s) {
        String t = s == null ? "" : s.trim();
        if (t.isEmpty()) throw new AppException(ErrorCode.VALIDATION_ERROR, "Họ tên không được để trống.");
        if (t.length() > 150) throw new AppException(ErrorCode.VALIDATION_ERROR, "Họ tên tối đa 150 ký tự.");
        return t;
    }

    private static String optionalEmail(String s) {
        if (s == null || s.isBlank()) return null;
        String t = s.trim();
        if (t.length() > 150 || !EMAIL.matcher(t).matches()) throw new AppException(ErrorCode.VALIDATION_ERROR, "Email không hợp lệ.");
        return t;
    }

    private static String optionalPhone(String s) {
        if (s == null || s.isBlank()) return null;
        String t = s.trim();
        if (!PHONE.matcher(t).matches()) throw new AppException(ErrorCode.VALIDATION_ERROR, "Số điện thoại không hợp lệ.");
        return t;
    }

    private static String nz(String s) { return s == null ? "" : s; }
}
