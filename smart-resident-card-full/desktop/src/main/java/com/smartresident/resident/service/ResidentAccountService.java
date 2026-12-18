package com.smartresident.resident.service;

import com.smartresident.audit.Audit;
import com.smartresident.auth.PasswordHasher;
import com.smartresident.db.Db;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.security.Role;
import com.smartresident.security.Session;

import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Bảo đảm cư dân có tài khoản đăng nhập vai trò RESIDENT (dùng khi cấp thẻ: cư dân cần tài khoản để vào tab
 * "Xác thực thẻ" và đổi PIN). Idempotent: gọi lại cho cùng cư dân không tạo tài khoản thứ hai.
 *
 * <ul>
 *   <li>Chưa có tài khoản liên kết (app_user.resident_id): tạo mới, username suy ra từ mã cư dân (vd {@code cd-0001}),
 *       mật khẩu tạm ngẫu nhiên 12 ký tự (SecureRandom) băm bcrypt, {@code must_change_password = true}.</li>
 *   <li>Đã có nhưng thiếu role RESIDENT: gán thêm role (+ user_role_history). Không đổi mật khẩu.</li>
 *   <li>Mật khẩu tạm CHỈ trả về một lần trong {@link AccountResult} (người gọi hiển thị rồi gọi {@link AccountResult#wipe()});
 *       không bao giờ vào audit/log.</li>
 * </ul>
 * Quyền: CARD_ISSUE hoặc USER_MANAGE. Chạy trong transaction của người gọi (không tự commit).
 */
public class ResidentAccountService {

    private static final String UPPER = "ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final String LOWER = "abcdefghijkmnopqrstuvwxyz";
    private static final String DIGIT = "23456789";
    private static final String SYMBOL = "@#$%&*!?";
    private static final String ALL = UPPER + LOWER + DIGIT + SYMBOL;
    public static final int TEMP_PASSWORD_LENGTH = 12;

    private static final SecureRandom RNG = new SecureRandom();

    /**
     * Kết quả. {@code temporaryPassword} chỉ khác null khi {@code created}; người gọi PHẢI {@link #wipe()} sau khi hiển thị.
     * {@code roleAssigned}: role RESIDENT vừa được gán trong lần gọi này (true cả khi tạo mới).
     */
    public record AccountResult(UUID userId, String username, char[] temporaryPassword, boolean created, boolean roleAssigned) {
        public void wipe() { if (temporaryPassword != null) Arrays.fill(temporaryPassword, '\0'); }
        @Override public String toString() {
            return "AccountResult[userId=" + userId + ", username=" + username + ", created=" + created
                    + ", roleAssigned=" + roleAssigned + "]";   // KHÔNG in mật khẩu tạm
        }
    }

    public AccountResult ensureResidentAccount(Connection tx, UUID residentId, UUID actorUserId) {
        Guard.requireAny(Permission.CARD_ISSUE, Permission.USER_MANAGE);
        try {
            return doEnsure(tx, residentId, actorUserId);
        } catch (SQLException e) {
            throw Db.translate(e);
        }
    }

    private AccountResult doEnsure(Connection tx, UUID residentId, UUID actorUserId) throws SQLException {
        Session session = Guard.requireAny(Permission.CARD_ISSUE, Permission.USER_MANAGE);
        UUID actor = actorUserId != null ? actorUserId : session.userId();
        if (residentId == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Thiếu cư dân.");

        ResidentRow r = loadResident(tx, residentId);
        UUID userId = null;
        String username = null;
        try (PreparedStatement ps = tx.prepareStatement(
                "SELECT user_id, username FROM app_user WHERE resident_id = ? FOR UPDATE")) {
            ps.setObject(1, residentId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) { userId = rs.getObject(1, UUID.class); username = rs.getString(2); }
            }
        }

        if (userId != null) {
            boolean assigned = grantResidentRole(tx, userId, actor, "Bổ sung vai trò cư dân");
            if (assigned) {
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("resident", r.code);
                d.put("role", Role.RESIDENT.name());
                Audit.logCritical(tx, "RESIDENT_ACCOUNT_ROLE_ASSIGNED", "USER", username, Audit.SUCCESS, d);
            }
            return new AccountResult(userId, username, null, false, assigned);
        }

        username = pickUsername(tx, r.code);
        char[] pw = generateTemporaryPassword();
        try {
            String hash = PasswordHasher.hash(pw);
            try (PreparedStatement ps = tx.prepareStatement(
                    "INSERT INTO app_user(username, password_hash, full_name, email, phone, resident_id, must_change_password) "
                            + "VALUES (?,?,?,?,?,?,true) RETURNING user_id")) {
                ps.setString(1, username);
                ps.setString(2, hash);
                ps.setString(3, r.fullName);
                ps.setString(4, r.email);
                ps.setString(5, r.phone);
                ps.setObject(6, residentId);
                try (ResultSet rs = ps.executeQuery()) { rs.next(); userId = rs.getObject(1, UUID.class); }
            }
            grantResidentRole(tx, userId, actor, "Tạo tài khoản cư dân khi cấp thẻ");
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("resident", r.code);
            d.put("username", username);
            d.put("role", Role.RESIDENT.name());
            Audit.logCritical(tx, "RESIDENT_ACCOUNT_CREATED", "USER", username, Audit.SUCCESS, d);
            return new AccountResult(userId, username, pw, true, true);
        } catch (RuntimeException | SQLException e) {
            Arrays.fill(pw, '\0');
            throw e;
        }
    }

    // ---- nội bộ ------------------------------------------------------------------------------

    private record ResidentRow(String code, String fullName, String email, String phone) {}

    private static ResidentRow loadResident(Connection c, UUID id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT resident_code, full_name, email, phone FROM resident WHERE resident_id = ?")) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy cư dân.");
                return new ResidentRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4));
            }
        }
    }

    /** cd-0001, nếu trùng: cd-0001-r, cd-0001-r2, ... (tối đa 20 lần thử). */
    private static String pickUsername(Connection c, String residentCode) throws SQLException {
        String base = residentCode.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]", "");
        if (base.length() < 3) base = "cu-" + base;
        if (base.length() > 40) base = base.substring(0, 40);
        for (int i = 0; i < 20; i++) {
            String cand = i == 0 ? base : (i == 1 ? base + "-r" : base + "-r" + i);
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM app_user WHERE username = ?")) {
                ps.setString(1, cand);
                try (ResultSet rs = ps.executeQuery()) { if (!rs.next()) return cand; }
            }
        }
        throw new AppException(ErrorCode.CONFLICT, "Không tạo được tên đăng nhập duy nhất cho cư dân.");
    }

    /** @return true nếu vừa gán (trước đó chưa có). */
    private static boolean grantResidentRole(Connection c, UUID userId, UUID actor, String reason) throws SQLException {
        UUID roleId;
        try (PreparedStatement ps = c.prepareStatement("SELECT role_id FROM app_role WHERE role_code = ?")) {
            ps.setString(1, Role.RESIDENT.name());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new AppException(ErrorCode.NOT_FOUND, "Vai trò RESIDENT chưa có trong cơ sở dữ liệu (cần nâng cấp schema/seed).");
                roleId = rs.getObject(1, UUID.class);
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO user_role(user_id, role_id, assigned_by) VALUES (?,?,?) ON CONFLICT DO NOTHING")) {
            ps.setObject(1, userId); ps.setObject(2, roleId); ps.setObject(3, actor);
            if (ps.executeUpdate() == 0) return false;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO user_role_history(user_id, role_id, action, reason, actor_id) VALUES (?,?,'GRANTED',?,?)")) {
            ps.setObject(1, userId); ps.setObject(2, roleId); ps.setString(3, reason); ps.setObject(4, actor);
            ps.executeUpdate();
        }
        return true;
    }

    /** 12 ký tự: ít nhất một hoa, thường, số, ký hiệu; bỏ các ký tự dễ nhầm (0/O, 1/l/I). */
    static char[] generateTemporaryPassword() {
        char[] pw = new char[TEMP_PASSWORD_LENGTH];
        pw[0] = UPPER.charAt(RNG.nextInt(UPPER.length()));
        pw[1] = LOWER.charAt(RNG.nextInt(LOWER.length()));
        pw[2] = DIGIT.charAt(RNG.nextInt(DIGIT.length()));
        pw[3] = SYMBOL.charAt(RNG.nextInt(SYMBOL.length()));
        for (int i = 4; i < pw.length; i++) pw[i] = ALL.charAt(RNG.nextInt(ALL.length()));
        for (int i = pw.length - 1; i > 0; i--) {   // Fisher-Yates
            int j = RNG.nextInt(i + 1);
            char t = pw[i]; pw[i] = pw[j]; pw[j] = t;
        }
        return pw;
    }
}
