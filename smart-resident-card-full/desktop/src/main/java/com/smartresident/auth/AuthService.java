package com.smartresident.auth;

import com.smartresident.admin.ConfigService;
import com.smartresident.audit.Audit;
import com.smartresident.db.Db;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Guard;
import com.smartresident.security.Role;
import com.smartresident.security.Session;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Đăng nhập / đăng xuất nhân viên (FR-01, FR-02).
 *
 * <ul>
 *   <li>Chỉ tài khoản ACTIVE đăng nhập được. Sai mật khẩu: failed_login_count++; đạt ngưỡng
 *       (app_setting {@code auth.max_failed}, mặc định 5) -> LOCKED + locked_at.</li>
 *   <li>User không tồn tại và sai mật khẩu cùng trả AUTH_FAILED (không lộ user có tồn tại); luôn chạy một lần bcrypt
 *       (giả khi không có user) để thời gian phản hồi tương đương.</li>
 *   <li>Mảng mật khẩu luôn được xóa trước khi trả về.</li>
 * </ul>
 */
public class AuthService {

    private static final int DEFAULT_MAX_FAILED = 5;

    /** Kết quả xử lý trong transaction (để commit bộ đếm sai trước khi ném lỗi). */
    private record Outcome(UUID userId, String username, String fullName, Role role, String workstation,
                           UUID sessionId, UUID residentId, boolean mustChange, ErrorCode error, String message) {
        static Outcome fail(ErrorCode e, String m) { return new Outcome(null, null, null, null, null, null, null, false, e, m); }
    }

    public Session login(String username, char[] password) {
        try {
            String u = username == null ? "" : username.trim();
            if (u.isEmpty() || password == null || password.length == 0) {
                throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng nhập tên đăng nhập và mật khẩu.");
            }
            Outcome out = Db.tx(c -> attempt(c, u, password));
            if (out.error() != null) throw new AppException(out.error(), out.message());
            // Chỉ tạo phiên SAU khi transaction đã commit thành công
            Session s = Session.start(out.userId(), out.username(), out.fullName(), out.role(), out.workstation(),
                    out.residentId(), out.mustChange());
            s.sessionRecordId(out.sessionId());
            return s;
        } finally {
            if (password != null) Arrays.fill(password, '\0');
        }
    }

    private Outcome attempt(Connection c, String username, char[] password) throws SQLException {
        UserRow u = lockUser(c, username);
        if (u == null) {
            PasswordHasher.dummyVerify(password);
            Audit.logAs(c, null, truncate(username), "LOGIN_FAILED", "AUTH", truncate(username), Audit.FAILURE,
                    details("reason", "UNKNOWN_USER"));
            return Outcome.fail(ErrorCode.AUTH_FAILED, ErrorCode.AUTH_FAILED.defaultMessage());
        }
        boolean ok = PasswordHasher.verify(password, u.hash);   // luôn chạy bcrypt, kể cả khi tài khoản bị khóa

        if (!"ACTIVE".equals(u.status)) {
            boolean locked = "LOCKED".equals(u.status);
            Audit.logAs(c, u.id, u.username, "LOGIN_FAILED", "AUTH", u.username, Audit.DENIED,
                    details("reason", locked ? "ACCOUNT_LOCKED" : "ACCOUNT_DISABLED"));
            return locked
                    ? Outcome.fail(ErrorCode.ACCOUNT_LOCKED, ErrorCode.ACCOUNT_LOCKED.defaultMessage())
                    : Outcome.fail(ErrorCode.ACCOUNT_DISABLED, ErrorCode.ACCOUNT_DISABLED.defaultMessage());
        }

        if (!ok) {
            int max = Math.max(1, ConfigService.readInt(c, "auth.max_failed", DEFAULT_MAX_FAILED));
            int count = u.failed + 1;
            boolean lock = count >= max;
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE app_user SET failed_login_count = ?, status = ?, locked_at = CASE WHEN ? THEN now() ELSE locked_at END WHERE user_id = ?")) {
                ps.setInt(1, count);
                ps.setString(2, lock ? "LOCKED" : "ACTIVE");
                ps.setBoolean(3, lock);
                ps.setObject(4, u.id);
                ps.executeUpdate();
            }
            Map<String, Object> d = details("reason", "BAD_PASSWORD");
            d.put("failedCount", count);
            Audit.logAs(c, u.id, u.username, "LOGIN_FAILED", "AUTH", u.username, Audit.FAILURE, d);
            if (lock) {
                Map<String, Object> d2 = details("reason", "TOO_MANY_FAILURES");
                d2.put("threshold", max);
                Audit.logAs(c, u.id, u.username, "ACCOUNT_LOCKED", "USER", u.username, Audit.SUCCESS, d2);
            }
            return Outcome.fail(ErrorCode.AUTH_FAILED, ErrorCode.AUTH_FAILED.defaultMessage());
        }

        Role role = primaryRole(c, u.id);
        if (role == null) {
            Audit.logAs(c, u.id, u.username, "LOGIN_FAILED", "AUTH", u.username, Audit.DENIED, details("reason", "NO_ROLE"));
            return Outcome.fail(ErrorCode.PERMISSION_DENIED, "Tài khoản chưa được gán vai trò. Liên hệ quản trị viên.");
        }

        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE app_user SET failed_login_count = 0, last_login_at = now() WHERE user_id = ?")) {
            ps.setObject(1, u.id);
            ps.executeUpdate();
        }
        String ws = Audit.workstation();
        UUID sessionId;
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO user_session(user_id, workstation) VALUES (?, ?) RETURNING session_id")) {
            ps.setObject(1, u.id);
            ps.setString(2, ws);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                sessionId = rs.getObject(1, UUID.class);
            }
        }
        Map<String, Object> d = details("role", role.name());
        if (u.mustChange) d.put("mustChange", true);
        Audit.logAs(c, u.id, u.username, "LOGIN_SUCCESS", "AUTH", u.username, Audit.SUCCESS, d);
        return new Outcome(u.id, u.username, u.fullName, role, ws, sessionId, u.residentId, u.mustChange, null, null);
    }

    /** Đăng xuất: audit LOGOUT + ghi logout_at; Session.end() LUÔN được gọi. */
    public void logout() {
        Session s = Session.current();
        if (s == null) return;
        try {
            Db.txVoid(c -> {
                if (s.sessionRecordId() != null) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE user_session SET logout_at = now() WHERE session_id = ? AND logout_at IS NULL")) {
                        ps.setObject(1, s.sessionRecordId());
                        ps.executeUpdate();
                    }
                }
                Audit.logAs(c, s.userId(), s.username(), "LOGOUT", "AUTH", s.username(), Audit.SUCCESS, new LinkedHashMap<>());
            });
        } catch (RuntimeException e) {
            // FR-02: lỗi ghi audit/DB vẫn phải hủy phiên; chi tiết đã được Db/Audit ghi stderr kèm mã tham chiếu
            System.err.println("[AUTH] Không ghi được LOGOUT: " + e.getClass().getSimpleName());
        } finally {
            Session.end();
        }
    }

    /**
     * Đổi mật khẩu của người dùng đang đăng nhập (mọi vai trò; không cần quyền riêng, nhưng cần có phiên).
     * Bắt buộc với tài khoản có {@code must_change_password}: xong thì {@link Session#mustChangePassword()} = false.
     * Mật khẩu hiện tại sai bị tính như đăng nhập sai (tăng failed_login_count, vượt ngưỡng -> LOCKED + hủy phiên).
     * Mật khẩu mới theo {@link PasswordHasher#checkPolicy} và phải khác mật khẩu cũ. Cả hai mảng đều bị xóa khi trả về.
     * Mật khẩu không bao giờ vào audit.
     */
    public void changePassword(char[] oldPassword, char[] newPassword) {
        try {
            Session s = Guard.session();
            if (oldPassword == null || oldPassword.length == 0) {
                throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng nhập mật khẩu hiện tại.");
            }
            PasswordHasher.checkPolicy(newPassword);
            if (Arrays.equals(oldPassword, newPassword)) {
                throw new AppException(ErrorCode.VALIDATION_ERROR, "Mật khẩu mới phải khác mật khẩu hiện tại.");
            }
            String newHash = PasswordHasher.hash(newPassword);
            ErrorCode failure = Db.tx(c -> {
                UserRow u = lockUserById(c, s.userId());
                if (u == null) return ErrorCode.AUTH_REQUIRED;
                if (!"ACTIVE".equals(u.status)) {
                    return "LOCKED".equals(u.status) ? ErrorCode.ACCOUNT_LOCKED : ErrorCode.ACCOUNT_DISABLED;
                }
                if (!PasswordHasher.verify(oldPassword, u.hash)) {
                    int max = Math.max(1, ConfigService.readInt(c, "auth.max_failed", DEFAULT_MAX_FAILED));
                    int count = u.failed + 1;
                    boolean lock = count >= max;
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE app_user SET failed_login_count = ?, status = ?, locked_at = CASE WHEN ? THEN now() ELSE locked_at END WHERE user_id = ?")) {
                        ps.setInt(1, count);
                        ps.setString(2, lock ? "LOCKED" : "ACTIVE");
                        ps.setBoolean(3, lock);
                        ps.setObject(4, u.id);
                        ps.executeUpdate();
                    }
                    Map<String, Object> d = details("reason", "BAD_OLD_PASSWORD");
                    d.put("failedCount", count);
                    Audit.logAs(c, u.id, u.username, "PASSWORD_CHANGE_FAILED", "USER", u.username, Audit.FAILURE, d);
                    if (lock) {
                        Audit.logAs(c, u.id, u.username, "ACCOUNT_LOCKED", "USER", u.username, Audit.SUCCESS,
                                details("reason", "TOO_MANY_FAILURES"));
                        return ErrorCode.ACCOUNT_LOCKED;
                    }
                    return ErrorCode.AUTH_FAILED;
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE app_user SET password_hash = ?, must_change_password = false, failed_login_count = 0 WHERE user_id = ?")) {
                    ps.setString(1, newHash);
                    ps.setObject(2, u.id);
                    ps.executeUpdate();
                }
                Map<String, Object> d = details("wasTemporary", u.mustChange);
                Audit.logCritical(c, "PASSWORD_CHANGED", "USER", u.username, Audit.SUCCESS, d);
                return null;
            });
            if (failure == ErrorCode.AUTH_FAILED) {
                throw new AppException(failure, "Mật khẩu hiện tại không đúng.");
            }
            if (failure != null) {
                if (failure == ErrorCode.ACCOUNT_LOCKED) Session.end();   // đã bị khóa (do sai quá số lần): hủy phiên
                throw new AppException(failure);
            }
            s.clearMustChangePassword();
        } finally {
            if (oldPassword != null) Arrays.fill(oldPassword, '\0');
            if (newPassword != null) Arrays.fill(newPassword, '\0');
        }
    }

    // ---- nội bộ ------------------------------------------------------------------------------

    private static UserRow lockUserById(Connection c, UUID id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT user_id, username, full_name, password_hash, status, failed_login_count, resident_id, must_change_password "
                        + "FROM app_user WHERE user_id = ? FOR UPDATE")) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                return new UserRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getInt(6), rs.getObject(7, UUID.class), rs.getBoolean(8));
            }
        }
    }

    private record UserRow(UUID id, String username, String fullName, String hash, String status, int failed,
                           UUID residentId, boolean mustChange) {}

    private static UserRow lockUser(Connection c, String username) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT user_id, username, full_name, password_hash, status, failed_login_count, resident_id, must_change_password "
                        + "FROM app_user WHERE username = ? FOR UPDATE")) {
            ps.setString(1, username);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                return new UserRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getInt(6), rs.getObject(7, UUID.class), rs.getBoolean(8));
            }
        }
    }

    /** Vai trò có quyền cao nhất (thứ tự khai báo của {@link Role}) nếu user có nhiều role. */
    private static Role primaryRole(Connection c, UUID userId) throws SQLException {
        Role best = null;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT r.role_code FROM user_role ur JOIN app_role r ON r.role_id = ur.role_id WHERE ur.user_id = ?")) {
            ps.setObject(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Role r;
                    try { r = Role.fromCode(rs.getString(1)); } catch (IllegalArgumentException e) { continue; }
                    if (best == null || r.ordinal() < best.ordinal()) best = r;
                }
            }
        }
        return best;
    }

    private static Map<String, Object> details(String k, Object v) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put(k, v);
        return m;
    }

    private static String truncate(String s) { return s.length() <= 50 ? s : s.substring(0, 50); }
}
