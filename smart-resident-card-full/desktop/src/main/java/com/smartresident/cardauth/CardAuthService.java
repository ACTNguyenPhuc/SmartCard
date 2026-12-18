package com.smartresident.cardauth;

import com.smartresident.admin.ConfigService;
import com.smartresident.audit.Audit;
import com.smartresident.crypto.CanonicalPayload;
import com.smartresident.crypto.Operation;
import com.smartresident.crypto.SignatureVerifier;
import com.smartresident.db.Db;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.security.Session;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Verifier phía server cho xác thực thẻ bằng challenge–response (FR-12) và chữ ký giao dịch (FR-13).
 *
 * <ul>
 *   <li>Challenge: nonce SecureRandom 32 byte, DB chỉ lưu SHA-256(nonce); dùng MỘT lần, có expires_at
 *       (app_setting {@code card.challenge_ttl_seconds}, mặc định 45), gắn card_id + operation + key_id.</li>
 *   <li>Verify (trong MỘT transaction, challenge bị khóa dòng): replay -> REPLAY_DETECTED; hết hạn -> CHALLENGE_EXPIRED;
 *       thẻ BLOCKED/REVOKED -> CARD_BLOCKED/CARD_REVOKED; key không ACTIVE -> từ chối; payload không khớp
 *       operation/card/key/challenge/nonce hoặc chữ ký RSA sai -> SIGNATURE_INVALID. Chữ ký sai/thẻ-khóa "đốt" challenge.</li>
 *   <li>Mọi kết quả (VERIFIED/REJECTED) ghi signature_record (payload + payload_hash) và audit; từ chối được COMMIT
 *       trước khi ném AppException.</li>
 * </ul>
 */
public class CardAuthService {

    public static final int DEFAULT_TTL_SECONDS = 45;
    public static final int DEFAULT_VALID_SECONDS = 60;
    public static final int NONCE_BYTES = 32;

    private static final SecureRandom RNG = new SecureRandom();

    // ------------------------------------------------------------------------------ issue

    public Challenge issueChallenge(UUID cardId, Operation op) { return issueChallenge(cardId, op, null); }

    /**
     * @param expectedKeyId nếu khác null: key ACTIVE trong DB phải đúng key này (thẻ đang cắm khớp DB), ngược lại CARD_MISMATCH
     */
    public Challenge issueChallenge(UUID cardId, Operation op, UUID expectedKeyId) {
        Session who = Guard.requireAny(Permission.CARD_VERIFY, Permission.CARD_SELF);
        if (!who.has(Permission.CARD_VERIFY) && op != Operation.CARD_AUTH) {
            // cư dân tự xác thực thẻ của mình (CARD_SELF) chỉ được phát challenge xác thực thẻ, không phải giao dịch
            throw new AppException(ErrorCode.PERMISSION_DENIED, "Bạn chỉ được xác thực thẻ (CARD_AUTH), không phải giao dịch.");
        }
        if (cardId == null || op == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Thiếu thẻ hoặc loại thao tác.");
        Out<Challenge> out = Db.tx(c -> issue(c, cardId, op, expectedKeyId, true));
        return out.get();
    }

    /** Kiểm tra thẻ dùng được (ACTIVE + có key ACTIVE khớp) mà không phát hành challenge; từ chối thì audit rồi ném. */
    public void ensureCardUsable(UUID cardId, UUID expectedKeyId) {
        Guard.requireAny(Permission.CARD_VERIFY, Permission.CARD_SELF);
        if (cardId == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Thiếu thẻ.");
        Db.tx(c -> issue(c, cardId, Operation.CARD_AUTH, expectedKeyId, false)).get();
    }

    private Out<Challenge> issue(Connection c, UUID cardId, Operation op, UUID expectedKeyId, boolean create) throws SQLException {
        CardRow card = loadCard(c, cardId);
        if (card == null) throw new AppException(ErrorCode.NOT_FOUND, "Thẻ không có trong hệ thống.");
        AppException deny = cardDenial(card);
        KeyRow key = deny == null ? activeKey(c, cardId) : null;
        String reason = deny != null ? "CARD_" + card.status : null;
        if (deny == null && key == null) {
            deny = new AppException(ErrorCode.INVALID_STATE, "Thẻ chưa có khóa số ACTIVE.");
            reason = "NO_ACTIVE_KEY";
        }
        if (deny == null && expectedKeyId != null && !expectedKeyId.equals(key.keyId)) {
            deny = new AppException(ErrorCode.CARD_MISMATCH, "Khóa trên thẻ không khớp khóa đã đăng ký trong hệ thống.");
            reason = "KEY_MISMATCH";
        }
        if (deny != null) {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("reason", reason);
            d.put("operation", op.name());
            d.put("errorCode", deny.code().name());
            d.put("correlationRef", deny.correlationId());
            Audit.logCritical(c, "CHALLENGE_DENIED", "CARD", card.number, Audit.DENIED, d);
            return Out.fail(deny);
        }
        if (!create) return Out.ok(null);

        byte[] nonce = new byte[NONCE_BYTES];
        RNG.nextBytes(nonce);
        int ttl = clamp(ConfigService.readInt(c, "card.challenge_ttl_seconds", DEFAULT_TTL_SECONDS), 10, 300);
        UUID id;
        Instant created, expires;
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO card_challenge(card_id, key_id, nonce_hash, operation, expires_at, requested_by) "
                        + "VALUES (?,?,?,?, now() + make_interval(secs => ?), ?) RETURNING challenge_id, created_at, expires_at")) {
            ps.setObject(1, cardId);
            ps.setObject(2, key.keyId);
            ps.setBytes(3, sha256(nonce));
            ps.setString(4, op.name());
            ps.setInt(5, ttl);
            Session s = Session.current();
            if (s != null) ps.setObject(6, s.userId()); else ps.setNull(6, Types.OTHER);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                id = rs.getObject(1, UUID.class);
                created = rs.getTimestamp(2).toInstant();
                expires = rs.getTimestamp(3).toInstant();
            }
        }
        return Out.ok(new Challenge(id, cardId, key.keyId, op, nonce, created, expires));
    }

    /**
     * Ghi nhận kiểm tra HIỆN DIỆN thẻ (không PIN, không chữ ký): thẻ ACTIVE và key ACTIVE khớp {@code observedKeyId}.
     * Kết quả mang operation CARD_PRESENCE (tên riêng CARD_PRESENCE_CHECK) — KHÔNG khẳng định đã xác thực chủ thẻ
     * hay thẻ nắm giữ private key.
     */
    public CardAuthResult recordPresence(UUID cardId, UUID observedKeyId) {
        Guard.require(Permission.CARD_VERIFY);
        if (cardId == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Thiếu thẻ.");
        Out<CardAuthResult> out = Db.tx(c -> {
            Out<Challenge> chk = issue(c, cardId, Operation.CARD_PRESENCE, observedKeyId, false);
            if (chk.error != null) return Out.<CardAuthResult>fail(chk.error);
            CardRow card = loadCard(c, cardId);
            KeyRow key = activeKey(c, cardId);
            int valid = clamp(ConfigService.readInt(c, "card.authenticated_ttl_seconds", DEFAULT_VALID_SECONDS), 10, 600);
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("operation", Operation.CARD_PRESENCE.name());
            d.put("keyId", key.keyId.toString());
            d.put("note", "Chỉ kiểm tra hiện diện, không xác thực chủ thẻ");
            Audit.logCritical(c, "CARD_PRESENCE_CHECK", "CARD", card.number, Audit.SUCCESS, d);
            Instant now = Instant.now();
            return Out.ok(new CardAuthResult(card.id, card.residentId, card.number, key.keyId, now,
                    now.plusSeconds(valid), Operation.CARD_PRESENCE));
        });
        return out.get();
    }

    /** Hủy challenge chưa dùng (reader mất kết nối / người dùng hủy). Không ném nếu đã dùng. */
    public void cancelChallenge(UUID challengeId) {
        Guard.requireAny(Permission.CARD_VERIFY, Permission.CARD_SELF);
        if (challengeId == null) return;
        Db.txVoid(c -> {
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE card_challenge SET used_at = now(), result = 'CANCELLED' WHERE challenge_id = ? AND used_at IS NULL")) {
                ps.setObject(1, challengeId);
                ps.executeUpdate();
            }
        });
    }

    // ------------------------------------------------------------------------------ verify

    /** Xác thực challenge–response (FR-12). Thành công = CARD_AUTHENTICATED (hoặc CARD_PRESENCE_CHECK nếu operation là CARD_PRESENCE). */
    public CardAuthResult verifyChallenge(UUID challengeId, byte[] payload, byte[] signature) {
        Guard.requireAny(Permission.CARD_VERIFY, Permission.CARD_SELF);
        if (challengeId == null || payload == null || signature == null) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Thiếu challenge, payload hoặc chữ ký.");
        }
        Core r = Db.tx(c -> core(c, false, challengeId, null, payload, signature, null, null));
        if (r.error != null) throw r.error;
        Instant now = Instant.now();
        return new CardAuthResult(r.card.id, r.card.residentId, r.card.number, r.keyId, now,
                now.plusSeconds(r.validSeconds), r.op);
    }

    /** FR-13 không đối chiếu dữ liệu ghi sổ (chỉ kiểm card_id/transaction_id khớp payload). Ưu tiên overload có {@code expected}. */
    public SignatureResult verifyTransactionSignature(UUID cardId, byte[] payload, byte[] signature, UUID transactionId) {
        return verifyTransactionSignature(cardId, payload, signature, transactionId, null);
    }

    /**
     * FR-13: kiểm chữ ký giao dịch. Payload phải chứa challenge_id + nonce của MỘT challenge chưa dùng (chống replay),
     * và {@code expected} (dữ liệu ghi sổ do người gọi cung cấp: transaction_id, amount_minor, currency, merchant, reference,
     * operation) phải khớp từng trường với payload đã ký. Trả về chỉ khi VERIFIED; từ chối được lưu REJECTED rồi ném
     * AppException (SIGNATURE_INVALID / REPLAY_DETECTED / CHALLENGE_EXPIRED / CARD_BLOCKED / CARD_REVOKED ...).
     */
    public SignatureResult verifyTransactionSignature(UUID cardId, byte[] payload, byte[] signature, UUID transactionId,
                                                      CanonicalPayload expected) {
        Guard.require(Permission.CARD_VERIFY);
        if (cardId == null || payload == null || signature == null) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Thiếu thẻ, payload hoặc chữ ký.");
        }
        Core r = Db.tx(c -> core(c, true, null, cardId, payload, signature, transactionId, expected));
        if (r.error != null) throw r.error;
        return new SignatureResult(r.signatureId, r.card.id, r.keyId, r.challengeId, r.txId, r.op,
                SignatureResult.VERIFIED, r.hash, r.verifiedAt);
    }

    // ------------------------------------------------------------------------------ lõi

    private static final class Core {
        AppException error;
        CardRow card;
        UUID keyId, signatureId, challengeId, txId;
        Operation op;
        byte[] hash;
        Instant verifiedAt;
        int validSeconds = DEFAULT_VALID_SECONDS;
        boolean challengeRow;
    }

    private Core core(Connection c, boolean txMode, UUID challengeIdArg, UUID cardIdArg, byte[] payload, byte[] sig,
                      UUID txIdArg, CanonicalPayload expected) throws SQLException {
        Core r = new Core();
        r.hash = sha256(payload);
        CanonicalPayload p = null;
        try { p = CanonicalPayload.parse(payload); } catch (AppException ignored) { /* xử lý bên dưới */ }

        UUID chId = txMode ? (p == null ? null : p.getChallengeId()) : challengeIdArg;
        r.challengeId = chId;
        r.txId = txIdArg != null ? txIdArg : (p == null ? null : p.getTransactionId());

        CardRow card = cardIdArg == null ? null : loadCard(c, cardIdArg);
        if (cardIdArg != null && card == null) throw new AppException(ErrorCode.NOT_FOUND, "Thẻ không có trong hệ thống.");
        ChRow ch = chId == null ? null : loadChallenge(c, chId);
        if (card == null && ch != null) card = loadCard(c, ch.cardId);
        if (card == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy challenge.");
        r.card = card;
        if (ch != null) { r.challengeRow = true; r.keyId = ch.keyId; r.op = Operation.valueOf(ch.operation); }
        else if (p != null) r.op = p.getOperation();
        if (r.op == null) r.op = Operation.CARD_AUTH;

        if (ch == null) {
            return reject(c, r, txMode, sig, payload, ErrorCode.SIGNATURE_INVALID, "CHALLENGE_NOT_FOUND",
                    "Payload không gắn với challenge hợp lệ.", false, null);
        }
        if (!ch.cardId.equals(card.id)) {
            return reject(c, r, txMode, sig, payload, ErrorCode.CARD_MISMATCH, "CARD_MISMATCH",
                    "Challenge không thuộc thẻ này.", true, "CARD_MISMATCH");
        }
        if (ch.used) {
            return reject(c, r, txMode, sig, payload, ErrorCode.REPLAY_DETECTED, "REPLAY_DETECTED",
                    ErrorCode.REPLAY_DETECTED.defaultMessage(), false, null);
        }
        if (ch.expired) {
            return reject(c, r, txMode, sig, payload, ErrorCode.CHALLENGE_EXPIRED, "CHALLENGE_EXPIRED",
                    ErrorCode.CHALLENGE_EXPIRED.defaultMessage(), false, "EXPIRED");
        }
        AppException denial = cardDenial(card);
        if (denial != null) {
            return reject(c, r, txMode, sig, payload, denial.code(), "CARD_" + card.status, denial.getMessage(), true, "CARD_" + card.status);
        }
        KeyRow key = ch.keyId == null ? null : loadKey(c, ch.keyId);
        if (key == null || !key.cardId.equals(card.id)) {
            return reject(c, r, txMode, sig, payload, ErrorCode.INVALID_STATE, "KEY_NOT_FOUND",
                    "Không tìm thấy khóa số của thẻ.", true, "KEY_NOT_FOUND");
        }
        if ("REVOKED".equals(key.status)) {
            return reject(c, r, txMode, sig, payload, ErrorCode.CARD_REVOKED, "KEY_REVOKED",
                    "Khóa số của thẻ đã bị thu hồi. Yêu cầu bị từ chối.", true, "KEY_REVOKED");
        }
        if (!"ACTIVE".equals(key.status) || !key.validNow) {
            return reject(c, r, txMode, sig, payload, ErrorCode.INVALID_STATE, "KEY_NOT_ACTIVE",
                    "Khóa số của thẻ không còn hiệu lực.", true, "KEY_NOT_ACTIVE");
        }
        if (p == null) {
            return reject(c, r, txMode, sig, payload, ErrorCode.SIGNATURE_INVALID, "PAYLOAD_MALFORMED",
                    "Payload ký không đúng định dạng.", true, "SIGNATURE_INVALID");
        }
        boolean ctxOk = p.getOperation() == Operation.valueOf(ch.operation)
                && card.id.equals(p.getCardId())
                && ch.keyId.equals(p.getKeyId())
                && chId.equals(p.getChallengeId())
                && p.getNonce() != null
                && MessageDigest.isEqual(sha256(p.getNonce()), ch.nonceHash);
        if (!ctxOk) {
            return reject(c, r, txMode, sig, payload, ErrorCode.SIGNATURE_INVALID, "PAYLOAD_MISMATCH",
                    "Nội dung đã ký không khớp challenge (thao tác/thẻ/khóa/nonce).", true, "SIGNATURE_INVALID");
        }
        if (txMode) {
            if (p.getTransactionId() == null || (txIdArg != null && !txIdArg.equals(p.getTransactionId()))) {
                return reject(c, r, true, sig, payload, ErrorCode.SIGNATURE_INVALID, "TRANSACTION_MISMATCH",
                        "Mã giao dịch trong payload không khớp.", true, "SIGNATURE_INVALID");
            }
            if (expected != null && !sameBusiness(p, expected)) {
                return reject(c, r, true, sig, payload, ErrorCode.SIGNATURE_INVALID, "PAYLOAD_MISMATCH",
                        "Nội dung đã ký không khớp dữ liệu ghi sổ.", true, "SIGNATURE_INVALID");
            }
            CanonicalPayload prev = previousVerified(c, p.getTransactionId());
            if (prev != null && !sameBusiness(p, prev)) {
                return reject(c, r, true, sig, payload, ErrorCode.SIGNATURE_INVALID, "PAYLOAD_CHANGED",
                        "Giao dịch đã được ký với nội dung khác; không được sửa sau khi ký.", true, "SIGNATURE_INVALID");
            }
        }
        if (!SignatureVerifier.verify(key.spki, payload, sig)) {
            return reject(c, r, txMode, sig, payload, ErrorCode.SIGNATURE_INVALID, "SIGNATURE_INVALID",
                    ErrorCode.SIGNATURE_INVALID.defaultMessage(), true, "SIGNATURE_INVALID");
        }

        // --- thành công: dùng challenge + ghi bằng chứng trong CÙNG transaction ---
        String result = txMode ? "SIGNATURE_VERIFIED"
                : (r.op == Operation.CARD_PRESENCE ? "CARD_PRESENCE_CHECK" : "CARD_AUTHENTICATED");
        int updated;
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE card_challenge SET used_at = now(), result = ? WHERE challenge_id = ? AND used_at IS NULL")) {
            ps.setString(1, result);
            ps.setObject(2, chId);
            updated = ps.executeUpdate();
        }
        if (updated != 1) {   // phòng thủ: đã bị dùng bởi tiến trình khác
            return reject(c, r, txMode, sig, payload, ErrorCode.REPLAY_DETECTED, "REPLAY_DETECTED",
                    ErrorCode.REPLAY_DETECTED.defaultMessage(), false, null);
        }
        r.signatureId = insertSignature(c, r, sig, payload, "VERIFIED", null);
        r.verifiedAt = Instant.now();
        r.validSeconds = clamp(ConfigService.readInt(c, "card.authenticated_ttl_seconds", DEFAULT_VALID_SECONDS), 10, 600);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("operation", r.op.name());
        d.put("challengeId", chId.toString());
        d.put("keyId", key.keyId.toString());
        d.put("signatureId", r.signatureId.toString());
        if (r.txId != null) d.put("transactionId", r.txId.toString());
        Audit.logCritical(c, txMode ? "TRANSACTION_SIGNATURE_VERIFIED" : result, "CARD", card.number, Audit.SUCCESS, d);
        return r;
    }

    /** Ghi nhận từ chối (signature_record REJECTED + audit + cập nhật challenge) rồi trả Core lỗi để ném SAU khi commit. */
    private Core reject(Connection c, Core r, boolean txMode, byte[] sig, byte[] payload, ErrorCode code, String reason,
                        String message, boolean burn, String challengeResult) throws SQLException {
        if (r.challengeId != null && challengeResult != null) {
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE card_challenge SET result = ?, used_at = CASE WHEN ? THEN now() ELSE used_at END "
                            + "WHERE challenge_id = ? AND used_at IS NULL")) {
                ps.setString(1, challengeResult);
                ps.setBoolean(2, burn);
                ps.setObject(3, r.challengeId);
                ps.executeUpdate();
            }
        }
        insertSignature(c, r, sig, payload, "REJECTED", reason);
        AppException ex = new AppException(code, message);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("reason", reason);
        d.put("operation", r.op == null ? null : r.op.name());
        d.put("challengeId", r.challengeId == null ? null : r.challengeId.toString());
        d.put("errorCode", code.name());
        d.put("correlationRef", ex.correlationId());
        Audit.logCritical(c, txMode ? "TRANSACTION_SIGNATURE_REJECTED" : "CARD_AUTH_REJECTED", "CARD", r.card.number,
                Audit.DENIED, d);
        r.error = ex;
        return r;
    }

    private UUID insertSignature(Connection c, Core r, byte[] sig, byte[] payload, String status, String reason) throws SQLException {
        Session s = Session.current();
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO signature_record(card_id, key_id, challenge_id, operation, payload, payload_hash, signature, "
                        + "verify_status, reject_reason, verified_at, transaction_id, verified_by, correlation_id) "
                        + "VALUES (?,?,?,?,?,?,?,?,?, now(), ?,?,?) RETURNING signature_id")) {
            ps.setObject(1, r.card.id);
            if (r.keyId != null) ps.setObject(2, r.keyId); else ps.setNull(2, Types.OTHER);
            if (r.challengeRow && r.challengeId != null) ps.setObject(3, r.challengeId); else ps.setNull(3, Types.OTHER);
            ps.setString(4, r.op.name());
            ps.setBytes(5, payload);
            ps.setBytes(6, r.hash);
            ps.setBytes(7, sig);
            ps.setString(8, status);
            ps.setString(9, reason);
            if (r.txId != null) ps.setObject(10, r.txId); else ps.setNull(10, Types.OTHER);
            if (s != null) ps.setObject(11, s.userId()); else ps.setNull(11, Types.OTHER);
            ps.setString(12, com.smartresident.error.AppException.newCorrelationId());
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getObject(1, UUID.class);
            }
        }
    }

    // ------------------------------------------------------------------------------ truy vấn

    private record CardRow(UUID id, String number, UUID residentId, String status) {}

    private record KeyRow(UUID keyId, UUID cardId, byte[] spki, String status, boolean validNow) {}

    private record ChRow(UUID cardId, UUID keyId, byte[] nonceHash, String operation, boolean expired, boolean used) {}

    private static CardRow loadCard(Connection c, UUID cardId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT card_id, card_number, resident_id, status FROM resident_card WHERE card_id = ?")) {
            ps.setObject(1, cardId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new CardRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class), rs.getString(4)) : null;
            }
        }
    }

    private static KeyRow activeKey(Connection c, UUID cardId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT key_id, card_id, public_key, status, (valid_from <= now() AND (valid_to IS NULL OR valid_to > now())) "
                        + "FROM card_key WHERE card_id = ? AND status = 'ACTIVE'")) {
            ps.setObject(1, cardId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? keyRow(rs) : null;
            }
        }
    }

    private static KeyRow loadKey(Connection c, UUID keyId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT key_id, card_id, public_key, status, (valid_from <= now() AND (valid_to IS NULL OR valid_to > now())) "
                        + "FROM card_key WHERE key_id = ?")) {
            ps.setObject(1, keyId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? keyRow(rs) : null;
            }
        }
    }

    private static KeyRow keyRow(ResultSet rs) throws SQLException {
        return new KeyRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getBytes(3), rs.getString(4), rs.getBoolean(5));
    }

    private static ChRow loadChallenge(Connection c, UUID id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT card_id, key_id, nonce_hash, operation, expires_at <= now(), used_at IS NOT NULL "
                        + "FROM card_challenge WHERE challenge_id = ? FOR UPDATE")) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new ChRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getBytes(3),
                        rs.getString(4), rs.getBoolean(5), rs.getBoolean(6)) : null;
            }
        }
    }

    private static CanonicalPayload previousVerified(Connection c, UUID txId) throws SQLException {
        if (txId == null) return null;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT payload FROM signature_record WHERE transaction_id = ? AND verify_status = 'VERIFIED' "
                        + "AND payload IS NOT NULL ORDER BY created_at DESC LIMIT 1")) {
            ps.setObject(1, txId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                try { return CanonicalPayload.parse(rs.getBytes(1)); } catch (AppException e) { return null; }
            }
        }
    }

    // ------------------------------------------------------------------------------ tiện ích

    /** Thẻ không dùng được -> AppException tương ứng, ACTIVE -> null. */
    private static AppException cardDenial(CardRow card) {
        return switch (card.status) {
            case "ACTIVE" -> null;
            case "BLOCKED" -> new AppException(ErrorCode.CARD_BLOCKED);
            case "REVOKED" -> new AppException(ErrorCode.CARD_REVOKED);
            default -> new AppException(ErrorCode.INVALID_STATE, "Thẻ chưa ở trạng thái ACTIVE (" + card.status + ").");
        };
    }

    /** Các trường nghiệp vụ phải bất biến sau khi ký: operation, transaction_id, amount, currency, merchant, reference. */
    private static boolean sameBusiness(CanonicalPayload a, CanonicalPayload b) {
        if (b.getOperation() != null && a.getOperation() != b.getOperation()) return false;
        return Objects.equals(a.getTransactionId(), b.getTransactionId())
                && Objects.equals(a.getAmountMinor(), b.getAmountMinor())
                && Objects.equals(a.getCurrency(), b.getCurrency())
                && Arrays.equals(a.getMerchantOrServiceIdRaw(), b.getMerchantOrServiceIdRaw())
                && Objects.equals(a.getReference(), b.getReference());
    }

    static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new AppException(ErrorCode.INTERNAL_ERROR, ErrorCode.INTERNAL_ERROR.defaultMessage(), e);
        }
    }

    private static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }

    /** Kết quả trong transaction: giá trị hoặc lỗi cần ném SAU khi commit (để audit/record từ chối được lưu). */
    private static final class Out<T> {
        private final T value;
        private final AppException error;
        private Out(T v, AppException e) { value = v; error = e; }
        static <T> Out<T> ok(T v) { return new Out<>(v, null); }
        static <T> Out<T> fail(AppException e) { return new Out<>(null, e); }
        T get() { if (error != null) throw error; return value; }
    }

}
