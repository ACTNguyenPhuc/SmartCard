package com.smartresident.recovery;

import com.smartresident.admin.ConfigService;
import com.smartresident.audit.Audit;
import com.smartresident.db.Db;
import com.smartresident.db.Page;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.security.Session;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Quy trình yêu cầu khôi phục thẻ (mất thẻ) theo maker-checker (docs/KEY_MANAGEMENT.md mục 5):
 * nhân viên tạo yêu cầu kèm xác minh danh tính (RECOVERY_REQUEST) -> ADMIN KHÁC người yêu cầu phê duyệt/từ chối
 * (RECOVERY_APPROVE) -> ADMIN thực hiện (RECOVERY_EXECUTE, xem {@link RecoveryService}). Yêu cầu có TTL
 * ({@code recovery.request_ttl_days}, mặc định 7): quá hạn thì bị hệ thống chuyển CANCELLED khi chạm tới và từ chối
 * (RECOVERY_EXPIRED). Mọi bước ghi audit_log (không chứa bí mật); từ chối vi phạm phân tách trách nhiệm ghi DENIED.
 * Ràng buộc maker-checker còn được DB bảo vệ bằng CHECK (approved_by/rejected_by &lt;&gt; requested_by).
 */
public class RecoveryRequestService {

    public static final String REQUESTED = "REQUESTED", APPROVED = "APPROVED", REJECTED = "REJECTED",
            EXECUTED = "EXECUTED", CANCELLED = "CANCELLED";

    private static final String ENTITY = "RECOVERY_REQUEST";

    private static final String SELECT =
            "SELECT r.request_id, r.request_code, r.card_id, c.card_number, r.resident_id, res.resident_code, res.full_name, "
                    + "r.reason, r.status, r.identity_verified, r.identity_note, r.requested_by, ru.username, r.requested_at, "
                    + "r.expires_at, r.approved_by, au.username, r.approved_at, r.approve_note, r.reject_reason, r.cancel_reason, "
                    + "r.executed_by, r.executed_at, r.new_card_id, (r.status IN ('REQUESTED','APPROVED') AND r.expires_at <= now()) "
                    + "FROM recovery_request r JOIN resident_card c ON c.card_id = r.card_id "
                    + "JOIN resident res ON res.resident_id = r.resident_id "
                    + "JOIN app_user ru ON ru.user_id = r.requested_by LEFT JOIN app_user au ON au.user_id = r.approved_by";

    /** Kết quả xử lý trong transaction: lỗi nghiệp vụ được ném SAU commit để audit DENIED/hết hạn không bị rollback. */
    private record Outcome(RecoveryRequest value, AppException error) {
        static Outcome ok(RecoveryRequest v) { return new Outcome(v, null); }
        static Outcome fail(AppException e) { return new Outcome(null, e); }
        RecoveryRequest get() { if (error != null) throw error; return value; }
    }

    // ---- đọc ---------------------------------------------------------------------------------

    public RecoveryRequest get(UUID requestId) {
        Guard.requireAny(Permission.RECOVERY_REQUEST, Permission.RECOVERY_APPROVE, Permission.RECOVERY_EXECUTE);
        return Db.tx(c -> load(c, requestId, false));
    }

    /** Danh sách có phân trang; status/keyword null hoặc rỗng = tất cả; keyword khớp mã yêu cầu/số thẻ/mã+tên cư dân. */
    public Page<RecoveryRequest> list(String status, String keyword, int page, int pageSize) {
        Guard.requireAny(Permission.RECOVERY_REQUEST, Permission.RECOVERY_APPROVE, Permission.RECOVERY_EXECUTE);
        int size = Page.clampSize(pageSize);
        int pg = Math.max(1, page);
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (status != null && !status.isBlank()) { where.append(" AND r.status = ?"); args.add(status.trim().toUpperCase()); }
        if (keyword != null && !keyword.isBlank()) {
            where.append(" AND (r.request_code ILIKE ? ESCAPE '\\' OR c.card_number ILIKE ? ESCAPE '\\' "
                    + "OR res.resident_code ILIKE ? ESCAPE '\\' OR res.full_name ILIKE ? ESCAPE '\\')");
            String k = "%" + keyword.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            for (int i = 0; i < 4; i++) args.add(k);
        }
        return Db.tx(c -> {
            int total;
            try (PreparedStatement ps = c.prepareStatement("SELECT count(*) FROM recovery_request r "
                    + "JOIN resident_card c ON c.card_id = r.card_id JOIN resident res ON res.resident_id = r.resident_id" + where)) {
                bind(ps, args, 1);
                try (ResultSet rs = ps.executeQuery()) { rs.next(); total = rs.getInt(1); }
            }
            List<RecoveryRequest> items = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(SELECT + where + " ORDER BY r.requested_at DESC, r.request_code DESC LIMIT ? OFFSET ?")) {
                int i = bind(ps, args, 1);
                ps.setInt(i++, size);
                ps.setInt(i, Page.offset(pg, size));
                try (ResultSet rs = ps.executeQuery()) { while (rs.next()) items.add(map(rs)); }
            }
            return new Page<>(items, total, pg, size);
        });
    }

    // ---- ghi ---------------------------------------------------------------------------------

    /**
     * Tạo yêu cầu cho thẻ (ACTIVE/BLOCKED/PENDING, có ký quỹ ACTIVE). Bắt buộc {@code identityVerified = true} và ghi chú xác minh.
     * Mỗi thẻ chỉ có một yêu cầu đang mở (yêu cầu mở nhưng đã quá hạn được tự hủy trước).
     */
    public RecoveryRequest create(UUID cardId, String reason, boolean identityVerified, String identityNote) {
        Session s = Guard.require(Permission.RECOVERY_REQUEST);
        if (cardId == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng chọn thẻ cần khôi phục.");
        String rs = reason == null ? "" : reason.trim();
        if (rs.isEmpty() || rs.length() > 255) throw new AppException(ErrorCode.VALIDATION_ERROR, "Lý do khôi phục là bắt buộc (tối đa 255 ký tự).");
        if (!identityVerified) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Phải xác minh danh tính cư dân (đối chiếu giấy tờ) trước khi tạo yêu cầu.");
        }
        String note = identityNote == null ? "" : identityNote.trim();
        if (note.isEmpty() || note.length() > 1000) throw new AppException(ErrorCode.VALIDATION_ERROR, "Ghi chú xác minh danh tính là bắt buộc (tối đa 1000 ký tự).");
        return Db.tx(c -> {
            UUID residentId;
            String cardNumber, cardStatus;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT resident_id, card_number, status FROM resident_card WHERE card_id = ? FOR UPDATE")) {
                ps.setObject(1, cardId);
                try (ResultSet r = ps.executeQuery()) {
                    if (!r.next()) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy thẻ.");
                    residentId = r.getObject(1, UUID.class);
                    cardNumber = r.getString(2);
                    cardStatus = r.getString(3);
                }
            }
            if (!List.of("ACTIVE", "BLOCKED", "PENDING").contains(cardStatus)) {
                throw new AppException(ErrorCode.INVALID_STATE, "Thẻ đang ở trạng thái " + cardStatus + ", không thể tạo yêu cầu khôi phục.");
            }
            if (EscrowService.loadEscrow(c, cardId) == null) {
                throw new AppException(ErrorCode.INVALID_STATE, "Thẻ chưa có bản ký quỹ khóa ở hệ thống nên không khôi phục được.");
            }
            expireStale(c, cardId);
            int ttl = Math.max(1, Math.min(90, ConfigService.readInt(c, "recovery.request_ttl_days", 7)));
            UUID id;
            String code;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO recovery_request(card_id, resident_id, reason, identity_verified, identity_note, requested_by, expires_at) "
                            + "VALUES (?,?,?,true,?,?, now() + (? * interval '1 day')) RETURNING request_id, request_code")) {
                ps.setObject(1, cardId);
                ps.setObject(2, residentId);
                ps.setString(3, rs);
                ps.setString(4, note);
                ps.setObject(5, s.userId());
                ps.setInt(6, ttl);
                try (ResultSet r = ps.executeQuery()) { r.next(); id = r.getObject(1, UUID.class); code = r.getString(2); }
            } catch (SQLException e) {
                if ("23505".equals(e.getSQLState())) {
                    throw new AppException(ErrorCode.CONFLICT, "Thẻ này đã có một yêu cầu khôi phục đang mở.", e);
                }
                throw e;
            }
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("card", cardNumber);
            d.put("reason", rs);
            d.put("identityVerified", true);
            d.put("ttlDays", ttl);
            Audit.logCritical(c, "RECOVERY_REQUEST_CREATED", ENTITY, code, Audit.SUCCESS, d);
            return load(c, id, false);
        });
    }

    /** ADMIN khác người yêu cầu phê duyệt. Vi phạm phân tách trách nhiệm -> SEPARATION_OF_DUTIES (+ audit DENIED). */
    public RecoveryRequest approve(UUID requestId, String note) {
        Session s = Guard.require(Permission.RECOVERY_APPROVE);
        return Db.tx(c -> {
            RecoveryRequest r = load(c, requestId, true);
            Outcome guard = checkDecidable(c, r, s, "APPROVE");
            if (guard != null) return guard;
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE recovery_request SET status = 'APPROVED', approved_by = ?, approved_at = now(), approve_note = ? WHERE request_id = ?")) {
                ps.setObject(1, s.userId());
                ps.setString(2, blankToNull(note));
                ps.setObject(3, requestId);
                ps.executeUpdate();
            }
            Map<String, Object> d = detail(r);
            Audit.logCritical(c, "RECOVERY_REQUEST_APPROVED", ENTITY, r.code(), Audit.SUCCESS, d);
            return Outcome.ok(load(c, requestId, false));
        }).get();
    }

    public RecoveryRequest reject(UUID requestId, String reason) {
        Session s = Guard.require(Permission.RECOVERY_APPROVE);
        String why = reason == null ? "" : reason.trim();
        if (why.isEmpty()) throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng nhập lý do từ chối.");
        return Db.tx(c -> {
            RecoveryRequest r = load(c, requestId, true);
            Outcome guard = checkDecidable(c, r, s, "REJECT");
            if (guard != null) return guard;
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE recovery_request SET status = 'REJECTED', rejected_by = ?, rejected_at = now(), reject_reason = ? WHERE request_id = ?")) {
                ps.setObject(1, s.userId());
                ps.setString(2, why);
                ps.setObject(3, requestId);
                ps.executeUpdate();
            }
            Map<String, Object> d = detail(r);
            d.put("reason", why);
            Audit.logCritical(c, "RECOVERY_REQUEST_REJECTED", ENTITY, r.code(), Audit.SUCCESS, d);
            return Outcome.ok(load(c, requestId, false));
        }).get();
    }

    /** Hủy yêu cầu đang mở (REQUESTED/APPROVED): người yêu cầu (RECOVERY_REQUEST) hoặc người có RECOVERY_APPROVE. */
    public RecoveryRequest cancel(UUID requestId, String reason) {
        Session s = Guard.requireAny(Permission.RECOVERY_REQUEST, Permission.RECOVERY_APPROVE);
        String why = reason == null ? "" : reason.trim();
        if (why.isEmpty()) throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng nhập lý do hủy.");
        return Db.tx(c -> {
            RecoveryRequest r = load(c, requestId, true);
            boolean owner = s.userId().equals(r.requestedBy());
            if (!owner && !s.has(Permission.RECOVERY_APPROVE)) {
                Audit.log(c, "RECOVERY_REQUEST_CANCEL", ENTITY, r.code(), Audit.DENIED, Map.of("reason", "NOT_OWNER"));
                return Outcome.fail(new AppException(ErrorCode.PERMISSION_DENIED, "Chỉ người tạo yêu cầu hoặc quản trị viên được hủy yêu cầu này."));
            }
            if (!r.isOpen()) return Outcome.fail(new AppException(ErrorCode.INVALID_STATE, "Yêu cầu đang ở trạng thái " + r.status() + ", không thể hủy."));
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE recovery_request SET status = 'CANCELLED', cancelled_by = ?, cancelled_at = now(), cancel_reason = ? WHERE request_id = ?")) {
                ps.setObject(1, s.userId());
                ps.setString(2, why);
                ps.setObject(3, requestId);
                ps.executeUpdate();
            }
            Map<String, Object> d = detail(r);
            d.put("reason", why);
            Audit.logCritical(c, "RECOVERY_REQUEST_CANCELLED", ENTITY, r.code(), Audit.SUCCESS, d);
            return Outcome.ok(load(c, requestId, false));
        }).get();
    }

    // ---- nội bộ --------------------------------------------------------------------------------

    /**
     * Kiểm tra điều kiện duyệt/từ chối; trả Outcome lỗi (đã ghi audit) hoặc null nếu hợp lệ.
     * Quá hạn: hệ thống hủy yêu cầu (CANCELLED, cancelled_by NULL) ngay trong transaction này rồi báo RECOVERY_EXPIRED.
     */
    private Outcome checkDecidable(Connection c, RecoveryRequest r, Session s, String op) throws SQLException {
        if (r.expired()) {
            expireOne(c, r);
            return Outcome.fail(new AppException(ErrorCode.RECOVERY_EXPIRED));
        }
        if (!REQUESTED.equals(r.status())) {
            return Outcome.fail(new AppException(ErrorCode.INVALID_STATE, "Yêu cầu đang ở trạng thái " + r.status() + ", không thể " + (op.equals("APPROVE") ? "phê duyệt." : "từ chối.")));
        }
        if (s.userId().equals(r.requestedBy())) {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("reason", "SAME_USER");
            d.put("op", op);
            Audit.log(c, "RECOVERY_REQUEST_" + op, ENTITY, r.code(), Audit.DENIED, d);
            return Outcome.fail(new AppException(ErrorCode.SEPARATION_OF_DUTIES));
        }
        return null;
    }

    private static void expireOne(Connection c, RecoveryRequest r) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE recovery_request SET status = 'CANCELLED', cancelled_at = now(), cancel_reason = 'Hết hạn' "
                        + "WHERE request_id = ? AND status IN ('REQUESTED','APPROVED')")) {
            ps.setObject(1, r.id());
            ps.executeUpdate();
        }
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("wasStatus", r.status());
        Audit.logCritical(c, "RECOVERY_REQUEST_EXPIRED", ENTITY, r.code(), Audit.SUCCESS, d);
    }

    /** Hủy các yêu cầu mở đã quá hạn của thẻ (để chỗ cho yêu cầu mới). */
    private static void expireStale(Connection c, UUID cardId) throws SQLException {
        List<String> codes = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE recovery_request SET status = 'CANCELLED', cancelled_at = now(), cancel_reason = 'Hết hạn' "
                        + "WHERE card_id = ? AND status IN ('REQUESTED','APPROVED') AND expires_at <= now() RETURNING request_code")) {
            ps.setObject(1, cardId);
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) codes.add(rs.getString(1)); }
        }
        for (String code : codes) {
            Audit.logCritical(c, "RECOVERY_REQUEST_EXPIRED", ENTITY, code, Audit.SUCCESS, new LinkedHashMap<>());
        }
    }

    private static Map<String, Object> detail(RecoveryRequest r) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("card", r.cardNumber());
        d.put("resident", r.residentCode());
        d.put("requestedBy", r.requestedByName());
        return d;
    }

    static RecoveryRequest load(Connection c, UUID id, boolean lock) throws SQLException {
        if (id == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy yêu cầu khôi phục.");
        if (lock) {
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM recovery_request WHERE request_id = ? FOR UPDATE")) {
                ps.setObject(1, id);
                ps.executeQuery().close();
            }
        }
        try (PreparedStatement ps = c.prepareStatement(SELECT + " WHERE r.request_id = ?")) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy yêu cầu khôi phục.");
                return map(rs);
            }
        }
    }

    private static RecoveryRequest map(ResultSet rs) throws SQLException {
        return new RecoveryRequest(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class), rs.getString(4),
                rs.getObject(5, UUID.class), rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9),
                rs.getBoolean(10), rs.getString(11), rs.getObject(12, UUID.class), rs.getString(13),
                RecoveryKeyService.ts(rs.getTimestamp(14)), RecoveryKeyService.ts(rs.getTimestamp(15)),
                rs.getObject(16, UUID.class), rs.getString(17), RecoveryKeyService.ts(rs.getTimestamp(18)),
                rs.getString(19), rs.getString(20), rs.getString(21), rs.getObject(22, UUID.class),
                RecoveryKeyService.ts(rs.getTimestamp(23)), rs.getObject(24, UUID.class), rs.getBoolean(25));
    }

    private static int bind(PreparedStatement ps, List<Object> args, int start) throws SQLException {
        int i = start;
        for (Object a : args) ps.setObject(i++, a);
        return i;
    }

    private static String blankToNull(String s) { return s == null || s.isBlank() ? null : s.trim(); }
}
