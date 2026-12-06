package com.smartresident.audit;

import com.smartresident.db.Db;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Session;

import java.net.InetAddress;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Types;
import java.util.Map;
import java.util.UUID;

/**
 * Ghi audit_log (FR-26). Actor lấy từ {@link Session#current()} (null nếu chưa đăng nhập: dùng
 * {@code actorUsername} trong details nếu cần). details tự dựng JSON, khóa nhạy cảm (pin, password, puk,
 * privateKey, nonce, secret...) bị loại bỏ tự động bởi {@link AuditJson}.
 *
 * <ul>
 *   <li>{@code log(...)}: best-effort — lỗi ghi audit chỉ in cảnh báo (không có bí mật) ra stderr, KHÔNG ném.</li>
 *   <li>{@code logCritical(...)}: fail-closed — lỗi ghi audit ném {@link AppException} (TRANSACTION_FAILED).</li>
 * </ul>
 * Biến thể có {@link Connection}: ghi trong CÙNG transaction của người gọi (dùng savepoint để một lỗi audit
 * không làm hỏng cả transaction ở chế độ best-effort).
 */
public final class Audit {
    private Audit() {}

    public static final String SUCCESS = "SUCCESS";
    public static final String DENIED = "DENIED";
    public static final String FAILURE = "FAILURE";

    private static final String INSERT =
            "INSERT INTO audit_log(actor_id, actor_username, action, entity_type, entity_id, outcome, correlation_id, workstation, details) "
                    + "VALUES (?,?,?,?,?,?,?,?,?::jsonb)";

    private static volatile String hostName;

    // ---- best-effort -------------------------------------------------------------------------

    public static void log(String action, String entityType, String entityId, String outcome, Map<String, Object> details) {
        String corr = AppException.newCorrelationId();
        try (Connection c = Db.open()) {
            insert(c, action, entityType, entityId, outcome, details, corr);
        } catch (AppException | SQLException e) {
            warn(action, corr, e);
        }
    }

    public static void log(Connection sameTx, String action, String entityType, String entityId, String outcome, Map<String, Object> details) {
        String corr = AppException.newCorrelationId();
        Savepoint sp = null;
        try {
            if (!sameTx.getAutoCommit()) sp = sameTx.setSavepoint();
            insert(sameTx, action, entityType, entityId, outcome, details, corr);
            if (sp != null) sameTx.releaseSavepoint(sp);
        } catch (SQLException e) {
            if (sp != null) {
                try { sameTx.rollback(sp); } catch (SQLException ignored) { /* kết nối hỏng: người gọi sẽ gặp lỗi riêng */ }
            }
            warn(action, corr, e);
        }
    }

    /**
     * Ghi audit với actor chỉ định tường minh (đăng nhập/đăng xuất, khi chưa/không còn Session) trong cùng
     * transaction, best-effort (savepoint). {@code actorId} có thể null (user không tồn tại).
     */
    public static void logAs(Connection sameTx, UUID actorId, String actorUsername, String action, String entityType,
                             String entityId, String outcome, Map<String, Object> details) {
        String corr = AppException.newCorrelationId();
        Savepoint sp = null;
        try {
            if (!sameTx.getAutoCommit()) sp = sameTx.setSavepoint();
            insert(sameTx, actorId, actorUsername, action, entityType, entityId, outcome, details, corr);
            if (sp != null) sameTx.releaseSavepoint(sp);
        } catch (SQLException e) {
            if (sp != null) {
                try { sameTx.rollback(sp); } catch (SQLException ignored) { /* nothing */ }
            }
            warn(action, corr, e);
        }
    }

    // ---- fail-closed -------------------------------------------------------------------------

    public static void logCritical(String action, String entityType, String entityId, String outcome, Map<String, Object> details) {
        String corr = AppException.newCorrelationId();
        try (Connection c = Db.open()) {
            insert(c, action, entityType, entityId, outcome, details, corr);
        } catch (AppException e) {
            throw e;
        } catch (SQLException e) {
            throw critical(action, corr, e);
        }
    }

    /** Ghi trong cùng transaction; lỗi -> ném AppException (người gọi nên để transaction rollback). */
    public static void logCritical(Connection sameTx, String action, String entityType, String entityId, String outcome, Map<String, Object> details) {
        String corr = AppException.newCorrelationId();
        try {
            insert(sameTx, action, entityType, entityId, outcome, details, corr);
        } catch (SQLException e) {
            throw critical(action, corr, e);
        }
    }

    // ---- nội bộ ------------------------------------------------------------------------------

    private static void insert(Connection c, String action, String entityType, String entityId, String outcome,
                               Map<String, Object> details, String corr) throws SQLException {
        Session s = Session.current();
        UUID actor = s == null ? null : s.userId();
        String uname = s != null ? s.username()
                : (details != null && details.get("actorUsername") != null ? String.valueOf(details.get("actorUsername")) : null);
        insert(c, actor, uname, action, entityType, entityId, outcome, details, corr);
    }

    private static void insert(Connection c, UUID actorId, String actorUsername, String action, String entityType,
                               String entityId, String outcome, Map<String, Object> details, String corr) throws SQLException {
        if (action == null || action.isBlank()) throw new IllegalArgumentException("action");
        String oc = outcome == null ? SUCCESS : outcome;
        Session s = Session.current();
        String json = AuditJson.toJson(details);
        try (PreparedStatement ps = c.prepareStatement(INSERT)) {
            if (actorId != null) ps.setObject(1, actorId); else ps.setNull(1, Types.OTHER);
            ps.setString(2, truncate(actorUsername, 50));
            ps.setString(3, truncate(action, 60));
            ps.setString(4, truncate(entityType, 40));
            ps.setString(5, truncate(entityId, 100));
            ps.setString(6, oc);
            ps.setString(7, corr);
            ps.setString(8, truncate(s != null && s.workstation() != null ? s.workstation() : workstation(), 100));
            ps.setString(9, json);
            ps.executeUpdate();
        }
    }

    /** Tên máy trạm (hostname), cache. */
    public static String workstation() {
        String h = hostName;
        if (h == null) {
            try { h = InetAddress.getLocalHost().getHostName(); } catch (Exception e) { h = "unknown"; }
            hostName = h;
        }
        return h;
    }

    private static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }

    private static AppException critical(String action, String corr, SQLException e) {
        System.err.println("[AUDIT][" + corr + "] KHÔNG ghi được audit " + action + " SQLState=" + e.getSQLState());
        return new AppException(ErrorCode.TRANSACTION_FAILED,
                "Không ghi được nhật ký audit nên thao tác bị từ chối (fail-closed).", e);
    }

    private static void warn(String action, String corr, Exception e) {
        String st = e instanceof SQLException se ? " SQLState=" + se.getSQLState() : "";
        System.err.println("[AUDIT][" + corr + "] Cảnh báo: không ghi được audit " + action + st);
    }

    /** Tiện ích dựng UUID -> chuỗi entity id. */
    public static String id(UUID u) { return u == null ? null : u.toString(); }
}
