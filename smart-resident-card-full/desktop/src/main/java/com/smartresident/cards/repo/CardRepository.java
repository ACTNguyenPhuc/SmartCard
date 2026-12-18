package com.smartresident.cards.repo;

import com.smartresident.cards.model.CardRecord;
import com.smartresident.cards.model.CardRow;
import com.smartresident.cards.model.KeyRecord;
import com.smartresident.cards.model.LifecycleEvent;
import com.smartresident.resident.repo.SqlUtil;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** JDBC cho resident_card, card_key, card_status_history. Mọi lệnh ghi chạy trong transaction của người gọi. */
public class CardRepository {

    private static final String LIVE = "('PREPARING','PENDING','ACTIVE','BLOCKED')";
    private static final String CARD_COLS = "card_id, card_number, resident_id, status, block_reason, applet_version, "
            + "issued_at, activated_at, blocked_at, revoked_at";
    private static final String KEY_COLS = "key_id, card_id, key_label, public_key, algorithm, key_size, fingerprint, status";

    // ---- đọc ---------------------------------------------------------------------------------

    public CardRecord find(Connection c, UUID cardId, boolean forUpdate) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT " + CARD_COLS + " FROM resident_card WHERE card_id = ?"
                + (forUpdate ? " FOR UPDATE" : ""))) {
            ps.setObject(1, cardId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? mapCard(rs) : null; }
        }
    }

    public CardRecord liveCardOf(Connection c, UUID residentId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT " + CARD_COLS + " FROM resident_card WHERE resident_id = ? AND status IN "
                + LIVE + " ORDER BY created_at DESC LIMIT 1")) {
            ps.setObject(1, residentId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? mapCard(rs) : null; }
        }
    }

    /** Khóa đang ACTIVE, nếu không có thì khóa mới nhất; null nếu thẻ chưa có khóa. */
    public KeyRecord currentKey(Connection c, UUID cardId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT " + KEY_COLS + " FROM card_key WHERE card_id = ? "
                + "ORDER BY (status = 'ACTIVE') DESC, created_at DESC LIMIT 1")) {
            ps.setObject(1, cardId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? mapKey(rs) : null; }
        }
    }

    public KeyRecord findKey(Connection c, UUID keyId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT " + KEY_COLS + " FROM card_key WHERE key_id = ?")) {
            ps.setObject(1, keyId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? mapKey(rs) : null; }
        }
    }

    public int count(Connection c, String keyword, String status) throws SQLException {
        List<Object> args = new ArrayList<>();
        String where = where(keyword, status, args);
        try (PreparedStatement ps = c.prepareStatement("SELECT count(*) " + FROM + where)) {
            SqlUtil.bind(ps, args, 1);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return rs.getInt(1); }
        }
    }

    private static final String FROM = "FROM resident_card k JOIN resident r ON r.resident_id = k.resident_id "
            + "LEFT JOIN LATERAL (SELECT key_id, key_label FROM card_key WHERE card_id = k.card_id "
            + "ORDER BY (status = 'ACTIVE') DESC, created_at DESC LIMIT 1) ky ON true";

    public List<CardRow> search(Connection c, String keyword, String status, int limit, int offset) throws SQLException {
        List<Object> args = new ArrayList<>();
        String where = where(keyword, status, args);
        List<CardRow> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT k.card_id, k.card_number, k.resident_id, r.resident_code, r.full_name, "
                + "ky.key_id, ky.key_label, k.applet_version, k.issued_at, k.status " + FROM + where
                + " ORDER BY k.created_at DESC, k.card_number DESC LIMIT ? OFFSET ?")) {
            int i = SqlUtil.bind(ps, args, 1);
            ps.setInt(i++, limit);
            ps.setInt(i, offset);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new CardRow(SqlUtil.uuid(rs, 1), rs.getString(2), SqlUtil.uuid(rs, 3), rs.getString(4), rs.getString(5),
                            SqlUtil.uuid(rs, 6), rs.getString(7), rs.getString(8), SqlUtil.ts(rs, 9), rs.getString(10)));
                }
            }
        }
        return out;
    }

    private static String where(String keyword, String status, List<Object> args) {
        StringBuilder w = new StringBuilder(" WHERE 1=1");
        if (SqlUtil.notBlank(keyword)) {
            w.append(" AND (k.card_number ILIKE ? ESCAPE '\\' OR r.full_name ILIKE ? ESCAPE '\\' OR r.resident_code ILIKE ? ESCAPE '\\' "
                    + "OR ky.key_label ILIKE ? ESCAPE '\\' OR k.card_id::text ILIKE ? ESCAPE '\\' OR ky.key_id::text ILIKE ? ESCAPE '\\')");
            String k = SqlUtil.like(keyword);
            for (int i = 0; i < 6; i++) args.add(k);
        }
        if (SqlUtil.notBlank(status)) { w.append(" AND k.status = ?"); args.add(status.trim().toUpperCase()); }
        return w.toString();
    }

    /** Dòng mô tả cư dân/căn hộ của thẻ: {residentCode, residentName, apartmentCode} (apartmentCode có thể null). */
    public String[] residentInfo(Connection c, UUID residentId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT r.resident_code, r.full_name, a.apartment_code, r.status "
                + "FROM resident r LEFT JOIN apartment a ON a.apartment_id = r.apartment_id WHERE r.resident_id = ?")) {
            ps.setObject(1, residentId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new String[] {rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)} : null;
            }
        }
    }

    /** Chi tiết thêm của thẻ: {blockNote, failureReason}. */
    public String[] notes(Connection c, UUID cardId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT block_note, failure_reason FROM resident_card WHERE card_id = ?")) {
            ps.setObject(1, cardId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? new String[] {rs.getString(1), rs.getString(2)} : new String[2]; }
        }
    }

    /** Lịch sử vòng đời, mới nhất trước. */
    public List<LifecycleEvent> history(Connection c, UUID cardId) throws SQLException {
        List<LifecycleEvent> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT h.event_time, h.from_status, h.to_status, h.reason, u.full_name "
                + "FROM card_status_history h LEFT JOIN app_user u ON u.user_id = h.actor_id WHERE h.card_id = ? "
                + "ORDER BY h.event_time DESC, h.history_id DESC")) {
            ps.setObject(1, cardId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(new LifecycleEvent(SqlUtil.ts(rs, 1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5)));
            }
        }
        return out;
    }

    // ---- ghi ---------------------------------------------------------------------------------

    /** INSERT thẻ PREPARING; card_number do DB sinh. Trả card_number. */
    public String insertPreparing(Connection c, UUID cardId, UUID residentId, UUID issuedBy) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO resident_card(card_id, resident_id, status, issued_by) "
                + "VALUES (?, ?, 'PREPARING', ?) RETURNING card_number")) {
            ps.setObject(1, cardId);
            ps.setObject(2, residentId);
            SqlUtil.setUuid(ps, 3, issuedBy);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return rs.getString(1); }
        }
    }

    public void addHistory(Connection c, UUID cardId, String from, String to, String reason, UUID actor) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO card_status_history(card_id, from_status, to_status, reason, actor_id) "
                + "VALUES (?,?,?,?,?)")) {
            ps.setObject(1, cardId);
            SqlUtil.setString(ps, 2, from);
            ps.setString(3, to);
            SqlUtil.setString(ps, 4, reason == null ? null : (reason.length() > 255 ? reason.substring(0, 255) : reason));
            SqlUtil.setUuid(ps, 5, actor);
            ps.executeUpdate();
        }
    }

    /** Thuật toán khóa xác thực của thẻ v2 (cột card_key.algorithm). */
    public static final String KEY_ALGORITHM = "RSA2048-PSS-SHA256";

    /** Thêm khóa (algorithm = {@link #KEY_ALGORITHM}); key_label do trigger gán. Trả key_label. */
    public String insertKey(Connection c, UUID keyId, UUID cardId, byte[] spki, String fingerprintLower, String status) throws SQLException {
        return insertKey(c, keyId, cardId, spki, fingerprintLower, status, KEY_ALGORITHM);
    }

    public String insertKey(Connection c, UUID keyId, UUID cardId, byte[] spki, String fingerprintLower, String status,
                            String algorithm) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO card_key(key_id, card_id, public_key, fingerprint, status, algorithm) "
                + "VALUES (?,?,?,?,?,?) RETURNING key_label")) {
            ps.setObject(1, keyId);
            ps.setObject(2, cardId);
            ps.setBytes(3, spki);
            ps.setString(4, fingerprintLower);
            ps.setString(5, status);
            ps.setString(6, algorithm);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return rs.getString(1); }
        }
    }

    /** Đặt resident_card.pin_changed_at = now() (cư dân đã đổi PIN mặc định / đổi PIN). */
    public void markPinChanged(Connection c, UUID cardId) throws SQLException {
        exec(c, "UPDATE resident_card SET pin_changed_at = now() WHERE card_id = ?", cardId);
    }

    /** Thời điểm cư dân đổi PIN lần cuối; null nếu chưa đổi PIN mặc định. */
    public LocalDateTime pinChangedAt(Connection c, UUID cardId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT pin_changed_at FROM resident_card WHERE card_id = ?")) {
            ps.setObject(1, cardId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? SqlUtil.ts(rs, 1) : null; }
        }
    }

    /**
     * Thẻ "của cư dân" để hiển thị: thẻ sống (PREPARING/PENDING/ACTIVE/BLOCKED) nếu có, nếu không thì thẻ mới nhất không phải
     * PERSONALIZATION_FAILED (vd REVOKED). null nếu cư dân chưa từng có thẻ.
     */
    public CardRecord cardOfResident(Connection c, UUID residentId) throws SQLException {
        CardRecord live = liveCardOf(c, residentId);
        if (live != null) return live;
        try (PreparedStatement ps = c.prepareStatement("SELECT " + CARD_COLS + " FROM resident_card WHERE resident_id = ? "
                + "AND status <> 'PERSONALIZATION_FAILED' ORDER BY created_at DESC LIMIT 1")) {
            ps.setObject(1, residentId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? mapCard(rs) : null; }
        }
    }

    // ---- challenge xác minh sở hữu khóa lúc cấp thẻ (thẻ còn PENDING nên CardAuthService chưa phát challenge được)

    /** Ghi một challenge CARD_AUTH một lần (chỉ lưu SHA-256 của nonce). Trả challenge_id. */
    public UUID insertEnrollmentChallenge(Connection c, UUID cardId, UUID keyId, byte[] nonceHash, int ttlSeconds, UUID requestedBy)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO card_challenge(card_id, key_id, nonce_hash, operation, expires_at, requested_by) "
                + "VALUES (?,?,?,'CARD_AUTH', now() + make_interval(secs => ?), ?) RETURNING challenge_id")) {
            ps.setObject(1, cardId);
            ps.setObject(2, keyId);
            ps.setBytes(3, nonceHash);
            ps.setInt(4, ttlSeconds);
            SqlUtil.setUuid(ps, 5, requestedBy);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return SqlUtil.uuid(rs, 1); }
        }
    }

    /**
     * Dùng challenge đúng một lần: chỉ thành công (true) nếu challenge chưa dùng và chưa hết hạn; luôn đánh dấu đã dùng
     * kèm kết quả. false = replay/hết hạn.
     */
    public boolean consumeChallenge(Connection c, UUID challengeId, String result) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE card_challenge SET used_at = now(), result = ? "
                + "WHERE challenge_id = ? AND used_at IS NULL AND expires_at > now()")) {
            ps.setString(1, result);
            ps.setObject(2, challengeId);
            return ps.executeUpdate() == 1;
        }
    }

    public void setKeyStatus(Connection c, UUID keyId, String status) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE card_key SET status = ?, revoked_at = CASE WHEN ? = 'REVOKED' THEN now() ELSE revoked_at END "
                + "WHERE key_id = ?")) {
            ps.setString(1, status);
            ps.setString(2, status);
            ps.setObject(3, keyId);
            ps.executeUpdate();
        }
    }

    /** Thu hồi mọi khóa chưa REVOKED của thẻ; trả số khóa bị thu hồi. */
    public int revokeKeys(Connection c, UUID cardId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE card_key SET status = 'REVOKED', revoked_at = now() "
                + "WHERE card_id = ? AND status <> 'REVOKED'")) {
            ps.setObject(1, cardId);
            return ps.executeUpdate();
        }
    }

    /** PREPARING -> PENDING: đã đăng ký khóa; ghi phiên bản applet và thời điểm phát hành. */
    public void markPending(Connection c, UUID cardId, String appletVersion) throws SQLException {
        exec(c, "UPDATE resident_card SET status = 'PENDING', applet_version = ?, issued_at = now() WHERE card_id = ?", appletVersion, cardId);
    }

    public void markActive(Connection c, UUID cardId, UUID issuedBy) throws SQLException {
        exec(c, "UPDATE resident_card SET status = 'ACTIVE', activated_at = now(), issued_at = COALESCE(issued_at, now()), "
                + "issued_by = COALESCE(?, issued_by) WHERE card_id = ?", issuedBy, cardId);
    }

    public void markBlocked(Connection c, UUID cardId, String reason, String note) throws SQLException {
        exec(c, "UPDATE resident_card SET status = 'BLOCKED', blocked_at = now(), block_reason = ?, block_note = ? WHERE card_id = ?",
                reason, note, cardId);
    }

    public void markRevoked(Connection c, UUID cardId, String reason, String note) throws SQLException {
        exec(c, "UPDATE resident_card SET status = 'REVOKED', revoked_at = now(), block_reason = ?, block_note = ? WHERE card_id = ?",
                reason, note, cardId);
    }

    /** BLOCKED -> ACTIVE: xóa dấu vết khóa hiện hành (lịch sử còn trong card_status_history/audit). */
    public void markUnblocked(Connection c, UUID cardId) throws SQLException {
        exec(c, "UPDATE resident_card SET status = 'ACTIVE', blocked_at = NULL, block_reason = NULL, block_note = NULL WHERE card_id = ?", cardId);
    }

    public void markFailed(Connection c, UUID cardId, String failureReason) throws SQLException {
        exec(c, "UPDATE resident_card SET status = 'PERSONALIZATION_FAILED', failure_reason = ? WHERE card_id = ?", failureReason, cardId);
    }

    private static void exec(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                if (args[i] == null) ps.setNull(i + 1, java.sql.Types.NULL); else ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
        }
    }

    // ---- ánh xạ ------------------------------------------------------------------------------

    private static CardRecord mapCard(ResultSet rs) throws SQLException {
        return new CardRecord(SqlUtil.uuid(rs, 1), rs.getString(2), SqlUtil.uuid(rs, 3), rs.getString(4), rs.getString(5),
                rs.getString(6), SqlUtil.ts(rs, 7), SqlUtil.ts(rs, 8), SqlUtil.ts(rs, 9), SqlUtil.ts(rs, 10));
    }

    private static KeyRecord mapKey(ResultSet rs) throws SQLException {
        return new KeyRecord(SqlUtil.uuid(rs, 1), SqlUtil.uuid(rs, 2), rs.getString(3), rs.getBytes(4), rs.getString(5),
                rs.getInt(6), rs.getString(7), rs.getString(8));
    }
}
