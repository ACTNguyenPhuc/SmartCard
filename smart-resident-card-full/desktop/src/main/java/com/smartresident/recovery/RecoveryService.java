package com.smartresident.recovery;

import com.smartresident.audit.Audit;
import com.smartresident.db.Db;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.security.Session;

import java.security.PrivateKey;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Recovery Service (RECOVERY_EXECUTE): mở Master Key của thẻ cũ cho một yêu cầu đã được duyệt, và đóng yêu cầu sau
 * khi đã chuyển sang thẻ mới. Luồng đầy đủ (docs/APDU_SPEC.md mục 4, KEY_MANAGEMENT.md mục 5):
 * <pre>
 *   try (MasterKeyHandle h = recovery.openMasterKey(requestId, storePassphrase)) {
 *       transportRaw = card.getTransportKey();      // sau RESTORE_BEGIN trên thẻ mới BLANK
 *       mkT = h.encryptFor(transportRaw);           // OAEP; MK không rời khỏi handle
 *       card.stage(recoveryPubRaw || mkT || h.wDek()); card.personalizeRestore(...);
 *   }                                               // close(): xóa MK khỏi RAM
 *   Db.tx(c -> { ...đăng ký khóa thẻ mới, EscrowService.saveEscrow(...), thu hồi thẻ cũ...;
 *               recovery.markExecuted(c, requestId, newCardId); });
 * </pre>
 * MK chỉ tồn tại trong RAM của tiến trình này trong lúc thực hiện. Giới hạn: kho khóa PKCS12 mô phỏng HSM (xem
 * {@link RecoveryKeyStore}); host bị chiếm khi quản trị viên nhập mật khẩu thì MK có thể bị đọc.
 */
public class RecoveryService {

    private static final String ENTITY = "RECOVERY_REQUEST";

    private final RecoveryKeyStore storeOverride;

    public RecoveryService() { this(null); }

    /** Dùng kho chỉ định (test); null = {@link RecoveryKeyStore#open()}. */
    public RecoveryService(RecoveryKeyStore store) { this.storeOverride = store; }

    private RecoveryKeyStore store() { return storeOverride != null ? storeOverride : RecoveryKeyStore.open(); }

    /** Kết quả kiểm tra: hoặc dữ liệu để giải mã, hoặc (denied, err) để ghi audit DENIED rồi ném SAU transaction. */
    private record Plan(RecoveryRequest request, EscrowService.Escrow escrow, String keyAlias, String keyStatus,
                        String denied, AppException err) {}

    /**
     * Giải {@code W_recovery} của thẻ cũ bằng khóa Recovery mà ký quỹ tham chiếu (phải có trong kho, chưa REVOKED).
     * Yêu cầu phải APPROVED và chưa quá hạn. Ghi audit RECOVERY_MK_OPENED (fail-closed: không audit được thì không mở).
     * {@code storePassphrase} bị xóa khi trả về.
     */
    public MasterKeyHandle openMasterKey(UUID requestId, char[] storePassphrase) {
        try {
            Session s = Guard.require(Permission.RECOVERY_EXECUTE);
            if (storePassphrase == null || storePassphrase.length == 0) {
                throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng nhập mật khẩu kho khóa Recovery.");
            }
            Plan plan = Db.tx(c -> plan(c, requestId));
            RecoveryRequest r = plan.request();
            if (plan.err() != null) {
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("reason", plan.denied());
                Audit.log("RECOVERY_MK_OPENED", ENTITY, r.code(), Audit.DENIED, d);
                throw plan.err();
            }
            byte[] mk = null;
            try {
                PrivateKey priv = store().loadPrivateKey(plan.keyAlias(), storePassphrase);
                mk = RecoveryCrypto.decryptMk(priv, plan.escrow().wRecovery());
                MasterKeyHandle h = new MasterKeyHandle(requestId, r.cardId(), plan.escrow().escrowId(), mk, plan.escrow().wDek());
                try {
                    Map<String, Object> d = new LinkedHashMap<>();
                    d.put("card", r.cardNumber());
                    d.put("recoveryKey", plan.keyAlias());
                    Audit.logCritical("RECOVERY_MK_OPENED", ENTITY, r.code(), Audit.SUCCESS, d);
                } catch (RuntimeException e) {
                    h.close();
                    throw e;
                }
                mk = null;   // đã chuyển quyền sở hữu cho handle
                return h;
            } catch (AppException e) {
                if (e.code() == ErrorCode.RECOVERY_KEYSTORE_ERROR) {
                    Map<String, Object> d = new LinkedHashMap<>();
                    d.put("card", r.cardNumber());
                    d.put("reason", "KEYSTORE_OR_DECRYPT");
                    Audit.log("RECOVERY_MK_OPENED", ENTITY, r.code(), Audit.FAILURE, d);
                }
                throw e;
            } finally {
                if (mk != null) Arrays.fill(mk, (byte) 0);
            }
        } finally {
            RecoveryKeyService.wipe(storePassphrase);
        }
    }

    /** Kiểm tra trạng thái trong transaction đọc (không ném lỗi nghiệp vụ để audit DENIED không bị rollback). */
    private Plan plan(Connection c, UUID requestId) throws SQLException {
        RecoveryRequest r = RecoveryRequestService.load(c, requestId, false);
        String denied = null;
        AppException err = null;
        if (r.expired()) { denied = "EXPIRED"; err = new AppException(ErrorCode.RECOVERY_EXPIRED); }
        else if (!RecoveryRequestService.APPROVED.equals(r.status())) {
            denied = "NOT_APPROVED";
            err = new AppException(ErrorCode.INVALID_STATE, "Yêu cầu đang ở trạng thái " + r.status() + "; chỉ yêu cầu đã được phê duyệt mới thực hiện được.");
        }
        EscrowService.Escrow esc = null;
        String alias = null, status = null;
        if (err == null) {
            esc = EscrowService.loadEscrow(c, r.cardId());
            if (esc == null) {
                denied = "NO_ESCROW";
                err = new AppException(ErrorCode.INVALID_STATE, "Thẻ không có bản ký quỹ ACTIVE để khôi phục.");
            } else {
                try (PreparedStatement ps = c.prepareStatement("SELECT alias, status FROM recovery_key WHERE recovery_key_id = ?")) {
                    ps.setObject(1, esc.recoveryKeyId());
                    try (ResultSet rs = ps.executeQuery()) { rs.next(); alias = rs.getString(1); status = rs.getString(2); }
                }
                if (RecoveryKeyService.REVOKED.equals(status)) {
                    denied = "KEY_REVOKED";
                    err = new AppException(ErrorCode.INVALID_STATE, "Khóa Recovery của ký quỹ này đã bị thu hồi; không khôi phục được.");
                }
            }
        }
        return new Plan(r, esc, alias, status, denied, err);
    }

    /**
     * Đóng yêu cầu sau khi thẻ mới đã được khôi phục và đăng ký: APPROVED -> EXECUTED (executed_by/at, new_card_id), ký quỹ
     * ACTIVE của thẻ cũ -> CONSUMED. Thẻ mới phải thuộc cùng cư dân và khác thẻ cũ. Chạy trong transaction của người gọi
     * (cùng giao dịch đăng ký khóa thẻ mới) để không có trạng thái nửa vời.
     */
    public void markExecuted(Connection tx, UUID requestId, UUID newCardId) {
        Session s = Guard.require(Permission.RECOVERY_EXECUTE);
        try {
            RecoveryRequest r = RecoveryRequestService.load(tx, requestId, true);
            if (r.expired()) throw new AppException(ErrorCode.RECOVERY_EXPIRED);
            if (!RecoveryRequestService.APPROVED.equals(r.status())) {
                throw new AppException(ErrorCode.INVALID_STATE, "Yêu cầu đang ở trạng thái " + r.status() + ", không thể đóng.");
            }
            if (newCardId == null || newCardId.equals(r.cardId())) {
                throw new AppException(ErrorCode.VALIDATION_ERROR, "Thẻ mới phải khác thẻ cũ.");
            }
            UUID newResident;
            try (PreparedStatement ps = tx.prepareStatement("SELECT resident_id FROM resident_card WHERE card_id = ?")) {
                ps.setObject(1, newCardId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy thẻ mới.");
                    newResident = rs.getObject(1, UUID.class);
                }
            }
            if (!r.residentId().equals(newResident)) {
                throw new AppException(ErrorCode.VALIDATION_ERROR, "Thẻ mới không thuộc cư dân của yêu cầu khôi phục.");
            }
            boolean newHasEscrow = EscrowService.loadEscrow(tx, newCardId) != null;
            try (PreparedStatement ps = tx.prepareStatement(
                    "UPDATE recovery_request SET status = 'EXECUTED', executed_by = ?, executed_at = now(), new_card_id = ? WHERE request_id = ?")) {
                ps.setObject(1, s.userId());
                ps.setObject(2, newCardId);
                ps.setObject(3, requestId);
                ps.executeUpdate();
            }
            int consumed;
            try (PreparedStatement ps = tx.prepareStatement(
                    "UPDATE card_key_escrow SET status = 'CONSUMED', consumed_at = now() WHERE card_id = ? AND status = 'ACTIVE'")) {
                ps.setObject(1, r.cardId());
                consumed = ps.executeUpdate();
            }
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("oldCard", r.cardNumber());
            d.put("resident", r.residentCode());
            d.put("newCardHasEscrow", newHasEscrow);
            d.put("consumedEscrows", consumed);
            Audit.logCritical(tx, "RECOVERY_EXECUTED", ENTITY, r.code(), Audit.SUCCESS, d);
        } catch (SQLException e) {
            throw Db.translate(e);
        }
    }
}
