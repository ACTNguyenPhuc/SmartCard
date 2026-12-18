package com.smartresident.recovery;

import com.smartresident.audit.Audit;
import com.smartresident.db.Db;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.security.Session;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Lưu bản ký quỹ khóa và bản sao BẢN MÃ dữ liệu thẻ ở backend (docs/KEY_MANAGEMENT.md mục 4). Chỉ chứa bản mã:
 * {@code W_recovery} (OAEP bằng khóa Recovery), {@code W_DEK} (GCM bằng MK), {@code raw} (GCM bằng DEK).
 * Lưu: CARD_ISSUE (luồng cấp thẻ, cùng transaction với việc đăng ký khóa thẻ). Đọc: CARD_ISSUE hoặc RECOVERY_EXECUTE.
 */
public class EscrowService {

    public static final int OBJ_INFO = 1, OBJ_PHOTO = 2;

    /** Một bản ký quỹ (status ACTIVE khi lấy từ {@link #loadEscrow}). */
    public record Escrow(UUID escrowId, UUID cardId, UUID recoveryKeyId, byte[] wRecovery, byte[] wDek, String status,
                         LocalDateTime createdAt) {}

    /** Bản sao bản mã đối tượng dữ liệu trên thẻ (obj_type 1 = thông tin, 2 = ảnh). */
    public record DataBackup(UUID cardId, int type, int len, byte[] tag8, byte[] raw, LocalDateTime updatedAt) {}

    /**
     * Ghi ký quỹ ACTIVE cho thẻ; bản ACTIVE cũ (nếu có) -> SUPERSEDED. Khóa Recovery phải tồn tại và chưa REVOKED.
     * @return escrow_id mới
     */
    public UUID saveEscrow(Connection tx, UUID cardId, UUID recoveryKeyId, byte[] wRecovery, byte[] wDek) {
        Session s = Guard.require(Permission.CARD_ISSUE);
        if (wRecovery == null || wRecovery.length != RecoveryCrypto.W_RECOVERY_LEN) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "W_recovery phải dài " + RecoveryCrypto.W_RECOVERY_LEN + " byte.");
        }
        if (wDek == null || wDek.length != RecoveryCrypto.W_DEK_LEN) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "W_DEK phải dài " + RecoveryCrypto.W_DEK_LEN + " byte.");
        }
        try {
            String cardNumber = cardNumber(tx, cardId);
            String keyAlias, keyStatus;
            try (PreparedStatement ps = tx.prepareStatement(
                    "SELECT alias, status FROM recovery_key WHERE recovery_key_id = ? FOR SHARE")) {
                ps.setObject(1, recoveryKeyId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy khóa Recovery.");
                    keyAlias = rs.getString(1);
                    keyStatus = rs.getString(2);
                }
            }
            if (RecoveryKeyService.REVOKED.equals(keyStatus)) {
                throw new AppException(ErrorCode.INVALID_STATE, "Khóa Recovery đã bị thu hồi, không thể ký quỹ bằng khóa này.");
            }
            int superseded;
            try (PreparedStatement ps = tx.prepareStatement(
                    "UPDATE card_key_escrow SET status = 'SUPERSEDED' WHERE card_id = ? AND status = 'ACTIVE'")) {
                ps.setObject(1, cardId);
                superseded = ps.executeUpdate();
            }
            UUID id;
            try (PreparedStatement ps = tx.prepareStatement(
                    "INSERT INTO card_key_escrow(card_id, recovery_key_id, w_recovery, w_dek, created_by) VALUES (?,?,?,?,?) RETURNING escrow_id")) {
                ps.setObject(1, cardId);
                ps.setObject(2, recoveryKeyId);
                ps.setBytes(3, wRecovery);
                ps.setBytes(4, wDek);
                ps.setObject(5, s.userId());
                try (ResultSet rs = ps.executeQuery()) { rs.next(); id = rs.getObject(1, UUID.class); }
            }
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("recoveryKey", keyAlias);
            d.put("superseded", superseded);
            Audit.logCritical(tx, "CARD_ESCROW_SAVED", "CARD", cardNumber, Audit.SUCCESS, d);
            return id;
        } catch (SQLException e) {
            throw Db.translate(e);
        }
    }

    /** Upsert bản mã đối tượng dữ liệu thẻ. {@code len} = độ dài bản RÕ khai báo trên thẻ; {@code raw} = vùng lưu nguyên văn. */
    public void saveBackup(Connection tx, UUID cardId, int type, int len, byte[] tag8, byte[] raw) {
        Session s = Guard.require(Permission.CARD_ISSUE);
        if (type != OBJ_INFO && type != OBJ_PHOTO) throw new AppException(ErrorCode.VALIDATION_ERROR, "Loại đối tượng phải là 1 (thông tin) hoặc 2 (ảnh).");
        if (len < 1 || len > 4096) throw new AppException(ErrorCode.VALIDATION_ERROR, "Độ dài dữ liệu sao lưu không hợp lệ.");
        if (tag8 == null || tag8.length != 8) throw new AppException(ErrorCode.VALIDATION_ERROR, "tag8 phải dài 8 byte.");
        if (raw == null || raw.length < 1 || raw.length > 8192) throw new AppException(ErrorCode.VALIDATION_ERROR, "Bản mã sao lưu không hợp lệ (1–8192 byte).");
        try {
            String cardNumber = cardNumber(tx, cardId);
            try (PreparedStatement ps = tx.prepareStatement(
                    "INSERT INTO card_data_backup(card_id, obj_type, len, tag8, raw, updated_by) VALUES (?,?,?,?,?,?) "
                            + "ON CONFLICT (card_id, obj_type) DO UPDATE SET len = EXCLUDED.len, tag8 = EXCLUDED.tag8, "
                            + "raw = EXCLUDED.raw, updated_by = EXCLUDED.updated_by")) {
                ps.setObject(1, cardId);
                ps.setInt(2, type);
                ps.setInt(3, len);
                ps.setBytes(4, tag8);
                ps.setBytes(5, raw);
                ps.setObject(6, s.userId());
                ps.executeUpdate();
            }
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("type", type);
            d.put("len", len);
            d.put("rawBytes", raw.length);
            Audit.logCritical(tx, "CARD_BACKUP_SAVED", "CARD", cardNumber, Audit.SUCCESS, d);
        } catch (SQLException e) {
            throw Db.translate(e);
        }
    }

    /** Ký quỹ ACTIVE của thẻ, hoặc null nếu chưa có. */
    public Escrow loadEscrow(UUID cardId) {
        Guard.requireAny(Permission.CARD_ISSUE, Permission.RECOVERY_EXECUTE);
        return Db.tx(c -> loadEscrow(c, cardId));
    }

    /** Như {@link #loadEscrow(UUID)} trên transaction có sẵn (không kiểm quyền: dùng nội bộ sau khi đã Guard). */
    static Escrow loadEscrow(Connection c, UUID cardId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT escrow_id, card_id, recovery_key_id, w_recovery, w_dek, status, created_at FROM card_key_escrow "
                        + "WHERE card_id = ? AND status = 'ACTIVE'")) {
            ps.setObject(1, cardId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                return new Escrow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                        rs.getBytes(4), rs.getBytes(5), rs.getString(6), RecoveryKeyService.ts(rs.getTimestamp(7)));
            }
        }
    }

    public List<DataBackup> loadBackups(UUID cardId) {
        Guard.requireAny(Permission.CARD_ISSUE, Permission.RECOVERY_EXECUTE);
        return Db.tx(c -> {
            List<DataBackup> out = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT card_id, obj_type, len, tag8, raw, updated_at FROM card_data_backup WHERE card_id = ? ORDER BY obj_type")) {
                ps.setObject(1, cardId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(new DataBackup(rs.getObject(1, UUID.class), rs.getInt(2), rs.getInt(3), rs.getBytes(4),
                                rs.getBytes(5), RecoveryKeyService.ts(rs.getTimestamp(6))));
                    }
                }
            }
            return out;
        });
    }

    private static String cardNumber(Connection c, UUID cardId) throws SQLException {
        if (cardId == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy thẻ.");
        try (PreparedStatement ps = c.prepareStatement("SELECT card_number FROM resident_card WHERE card_id = ?")) {
            ps.setObject(1, cardId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy thẻ.");
                return rs.getString(1);
            }
        }
    }
}
