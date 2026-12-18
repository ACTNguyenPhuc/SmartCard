package com.smartresident.recovery;

import com.smartresident.audit.Audit;
import com.smartresident.db.Db;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.security.Session;

import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Vòng đời khóa Recovery (docs/KEY_MANAGEMENT.md mục 6): tạo khóa đầu tiên, xoay khóa (mã hóa lại mọi ký quỹ ACTIVE),
 * thu hồi, liệt kê, lấy khóa công khai ACTIVE để nạp vào thẻ lúc cấp.
 *
 * <p>Private key nằm trong {@link RecoveryKeyStore} (PKCS12, mô phỏng HSM); DB chỉ có public key + alias.
 * Mọi thao tác quản lý cần RECOVERY_KEY_MANAGE và mật khẩu kho ({@code char[]}, được xóa khi trả về).
 * Thứ tự ghi an toàn: ghi khóa vào kho TRƯỚC, rồi mới ghi DB (nếu DB lỗi chỉ dư một khóa mồ côi trong kho,
 * ta cố xóa lại); không bao giờ để DB tham chiếu khóa chưa có trong kho.
 */
public class RecoveryKeyService {

    public static final String ACTIVE = "ACTIVE", RETIRED = "RETIRED", REVOKED = "REVOKED";

    private static final SecureRandom RNG = new SecureRandom();

    /** Thông tin khóa (không có private key). {@code activeEscrows}: số ký quỹ ACTIVE đang dùng khóa này. */
    public record RecoveryKeyInfo(UUID id, String alias, String fingerprint, String algorithm, String status,
                                  byte[] publicKeySpki, LocalDateTime createdAt, LocalDateTime retiredAt,
                                  LocalDateTime revokedAt, String revokeReason, int activeEscrows) {}

    /** Khóa công khai ACTIVE để nạp vào thẻ: {@code publicKeyRaw} = modulus[256] || exponent[3] (259 B). */
    public record ActiveKey(UUID keyId, String alias, String fingerprint, byte[] publicKeyRaw, byte[] publicKeySpki) {}

    private final RecoveryKeyStore storeOverride;

    public RecoveryKeyService() { this(null); }

    /** Dùng kho chỉ định (test / cấu hình đặc biệt); null = {@link RecoveryKeyStore#open()} mỗi lần gọi. */
    public RecoveryKeyService(RecoveryKeyStore store) { this.storeOverride = store; }

    private RecoveryKeyStore store() { return storeOverride != null ? storeOverride : RecoveryKeyStore.open(); }

    // ---- đọc ---------------------------------------------------------------------------------

    public List<RecoveryKeyInfo> list() {
        Guard.require(Permission.RECOVERY_KEY_MANAGE);
        return Db.tx(c -> {
            List<RecoveryKeyInfo> out = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(SELECT + " ORDER BY k.created_at DESC, k.alias");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(map(rs));
            }
            return out;
        });
    }

    /** Khóa Recovery ACTIVE; ném INVALID_STATE nếu chưa có (cần RECOVERY_KEY_MANAGE tạo khóa đầu tiên). */
    public ActiveKey activeKey() {
        Guard.requireAny(Permission.CARD_ISSUE, Permission.RECOVERY_KEY_MANAGE, Permission.RECOVERY_EXECUTE);
        return Db.tx(c -> {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT recovery_key_id, alias, fingerprint, public_key FROM recovery_key WHERE status = 'ACTIVE'");
                 ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new AppException(ErrorCode.INVALID_STATE,
                            "Chưa có khóa Recovery đang hoạt động. Quản trị viên cần tạo khóa Recovery trước khi cấp thẻ.");
                }
                byte[] spki = rs.getBytes(4);
                return new ActiveKey(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        RecoveryCrypto.rawPublicKey(RecoveryCrypto.fromSpki(spki)), spki);
            }
        });
    }

    /** Tiện ích: 259 B thô của khóa ACTIVE (để STAGE_WRITE vào thẻ). */
    public byte[] activePublicKeyRaw() { return activeKey().publicKeyRaw(); }

    public UUID activeKeyId() { return activeKey().keyId(); }

    // ---- ghi (RECOVERY_KEY_MANAGE) ---------------------------------------------------------------

    /** Tạo khóa Recovery ACTIVE đầu tiên (hoặc sau khi khóa cũ đã REVOKED); đã có ACTIVE thì dùng {@link #rotate}. */
    public RecoveryKeyInfo generateFirstKey(char[] storePassphrase) {
        try {
            Session s = Guard.require(Permission.RECOVERY_KEY_MANAGE);
            boolean hasActive = Db.tx(c -> {
                try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM recovery_key WHERE status = 'ACTIVE'");
                     ResultSet rs = ps.executeQuery()) { return rs.next(); }
            });
            if (hasActive) throw new AppException(ErrorCode.INVALID_STATE, "Đã có khóa Recovery đang hoạt động; hãy dùng chức năng xoay khóa.");
            RecoveryKeyStore store = store();
            String alias = newAlias();
            RecoveryKeyStore.StoredKey k = store.generate(alias, storePassphrase);   // 1) kho  2) DB
            try {
                return Db.tx(c -> {
                    UUID id = insertKey(c, alias, k.publicKey(), s.userId());
                    Map<String, Object> d = new LinkedHashMap<>();
                    d.put("alias", alias);
                    d.put("fingerprint", RecoveryCrypto.fingerprint(k.publicKey()));
                    Audit.logCritical(c, "RECOVERY_KEY_GENERATED", "RECOVERY_KEY", alias, Audit.SUCCESS, d);
                    return load(c, id);
                });
            } catch (RuntimeException e) {
                discard(store, alias, storePassphrase);
                throw e;
            }
        } finally {
            wipe(storePassphrase);
        }
    }

    /**
     * Xoay khóa: tạo khóa mới ACTIVE, khóa cũ -> RETIRED, giải mọi {@code w_recovery} ACTIVE bằng khóa của nó và mã hóa
     * lại bằng khóa mới (không cần thẻ), tất cả trong MỘT transaction. Thiếu khóa riêng trong kho cho một ký quỹ nào đó
     * -> hủy toàn bộ (không có trạng thái nửa vời).
     */
    public RecoveryKeyInfo rotate(char[] storePassphrase, String reason) {
        try {
            Session s = Guard.require(Permission.RECOVERY_KEY_MANAGE);
            RecoveryKeyStore store = store();
            store.verifyPassphrase(storePassphrase);
            String alias = newAlias();
            RecoveryKeyStore.StoredKey k = store.generate(alias, storePassphrase);
            try {
                return Db.tx(c -> {
                    UUID oldId = null;
                    String oldAlias = null;
                    try (PreparedStatement ps = c.prepareStatement(
                            "SELECT recovery_key_id, alias FROM recovery_key WHERE status = 'ACTIVE' FOR UPDATE");
                         ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) { oldId = rs.getObject(1, UUID.class); oldAlias = rs.getString(2); }
                    }
                    if (oldId == null) {
                        throw new AppException(ErrorCode.INVALID_STATE, "Chưa có khóa Recovery đang hoạt động để xoay; hãy tạo khóa đầu tiên.");
                    }
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE recovery_key SET status = 'RETIRED', retired_at = now() WHERE recovery_key_id = ?")) {
                        ps.setObject(1, oldId);
                        ps.executeUpdate();
                    }
                    UUID newId = insertKey(c, alias, k.publicKey(), s.userId());
                    int moved = reencryptAll(c, store, storePassphrase, newId, k.publicKey());
                    Map<String, Object> d = new LinkedHashMap<>();
                    d.put("from", oldAlias);
                    d.put("to", alias);
                    d.put("fingerprint", RecoveryCrypto.fingerprint(k.publicKey()));
                    d.put("reencryptedEscrows", moved);
                    if (reason != null && !reason.isBlank()) d.put("reason", reason.trim());
                    Audit.logCritical(c, "RECOVERY_KEY_ROTATED", "RECOVERY_KEY", alias, Audit.SUCCESS, d);
                    return load(c, newId);
                });
            } catch (RuntimeException e) {
                discard(store, alias, storePassphrase);
                throw e;
            }
        } finally {
            wipe(storePassphrase);
        }
    }

    /**
     * Thu hồi khóa: status REVOKED, không còn dùng để khôi phục. Còn ký quỹ ACTIVE dùng khóa này thì từ chối trừ khi
     * {@code force} (các thẻ đó sẽ không khôi phục được cho tới khi cấp lại). {@code storePassphrase} khác null -> xóa
     * luôn khóa riêng khỏi kho (không thể hoàn tác).
     */
    public void revoke(UUID keyId, String reason, boolean force, char[] storePassphrase) {
        try {
            Guard.require(Permission.RECOVERY_KEY_MANAGE);
            if (reason == null || reason.isBlank()) throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng nhập lý do thu hồi khóa.");
            String alias = Db.tx(c -> {
                RecoveryKeyInfo k = lock(c, keyId);
                if (REVOKED.equals(k.status())) throw new AppException(ErrorCode.INVALID_STATE, "Khóa đã bị thu hồi.");
                if (k.activeEscrows() > 0 && !force) {
                    throw new AppException(ErrorCode.INVALID_STATE, "Còn " + k.activeEscrows()
                            + " thẻ đang ký quỹ bằng khóa này. Hãy xoay khóa trước khi thu hồi.");
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE recovery_key SET status = 'REVOKED', revoked_at = now(), revoke_reason = ? WHERE recovery_key_id = ?")) {
                    ps.setString(1, reason.trim());
                    ps.setObject(2, keyId);
                    ps.executeUpdate();
                }
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("alias", k.alias());
                d.put("was", k.status());
                d.put("strandedEscrows", k.activeEscrows());
                d.put("forced", force);
                d.put("reason", reason.trim());
                Audit.logCritical(c, "RECOVERY_KEY_REVOKED", "RECOVERY_KEY", k.alias(), Audit.SUCCESS, d);
                return k.alias();
            });
            if (storePassphrase != null && storePassphrase.length > 0) {
                store().deleteEntry(alias, storePassphrase);
                Audit.log("RECOVERY_KEY_DESTROYED", "RECOVERY_KEY", alias, Audit.SUCCESS, new LinkedHashMap<>());
            }
        } finally {
            wipe(storePassphrase);
        }
    }

    // ---- nội bộ --------------------------------------------------------------------------------

    /** Giải/mã hóa lại mọi ký quỹ ACTIVE chưa dùng khóa mới; trả số bản ghi đã chuyển. */
    private static int reencryptAll(Connection c, RecoveryKeyStore store, char[] pass, UUID newId, PublicKey newPub) throws SQLException {
        Map<UUID, PrivateKey> keys = new HashMap<>();
        Map<UUID, String> aliasById = new HashMap<>();
        int n = 0;
        try (PreparedStatement sel = c.prepareStatement(
                "SELECT e.escrow_id, e.recovery_key_id, e.w_recovery, k.alias, k.status FROM card_key_escrow e "
                        + "JOIN recovery_key k ON k.recovery_key_id = e.recovery_key_id "
                        + "WHERE e.status = 'ACTIVE' AND e.recovery_key_id <> ? ORDER BY e.created_at FOR UPDATE OF e");
             PreparedStatement upd = c.prepareStatement(
                     "UPDATE card_key_escrow SET recovery_key_id = ?, w_recovery = ? WHERE escrow_id = ?")) {
            sel.setObject(1, newId);
            try (ResultSet rs = sel.executeQuery()) {
                while (rs.next()) {
                    UUID kid = rs.getObject(2, UUID.class);
                    String status = rs.getString(5);
                    if (REVOKED.equals(status)) {
                        throw new AppException(ErrorCode.INVALID_STATE,
                                "Có ký quỹ còn dùng khóa Recovery đã bị thu hồi (" + rs.getString(4) + "): không thể xoay khóa.");
                    }
                    PrivateKey priv = keys.get(kid);
                    if (priv == null) {
                        priv = store.loadPrivateKey(rs.getString(4), pass);
                        keys.put(kid, priv);
                        aliasById.put(kid, rs.getString(4));
                    }
                    byte[] neu = RecoveryCrypto.reEncrypt(priv, newPub, rs.getBytes(3));
                    upd.setObject(1, newId);
                    upd.setBytes(2, neu);
                    upd.setObject(3, rs.getObject(1, UUID.class));
                    upd.addBatch();
                    n++;
                }
            }
            if (n > 0) upd.executeBatch();
        }
        return n;
    }

    private static UUID insertKey(Connection c, String alias, PublicKey pub, UUID by) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO recovery_key(alias, public_key, fingerprint, status, created_by) VALUES (?,?,?,'ACTIVE',?) RETURNING recovery_key_id")) {
            ps.setString(1, alias);
            ps.setBytes(2, pub.getEncoded());
            ps.setString(3, RecoveryCrypto.fingerprint(pub));
            ps.setObject(4, by);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return rs.getObject(1, UUID.class); }
        }
    }

    private static final String SELECT =
            "SELECT k.recovery_key_id, k.alias, k.fingerprint, k.algorithm, k.status, k.public_key, k.created_at, k.retired_at, "
                    + "k.revoked_at, k.revoke_reason, (SELECT count(*) FROM card_key_escrow e WHERE e.recovery_key_id = k.recovery_key_id "
                    + "AND e.status = 'ACTIVE') FROM recovery_key k";

    private static RecoveryKeyInfo load(Connection c, UUID id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(SELECT + " WHERE k.recovery_key_id = ?")) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy khóa Recovery.");
                return map(rs);
            }
        }
    }

    private static RecoveryKeyInfo lock(Connection c, UUID id) throws SQLException {
        if (id == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy khóa Recovery.");
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM recovery_key WHERE recovery_key_id = ? FOR UPDATE")) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy khóa Recovery.");
            }
        }
        return load(c, id);
    }

    private static RecoveryKeyInfo map(ResultSet rs) throws SQLException {
        return new RecoveryKeyInfo(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getBytes(6), ts(rs.getTimestamp(7)), ts(rs.getTimestamp(8)), ts(rs.getTimestamp(9)),
                rs.getString(10), rs.getInt(11));
    }

    static LocalDateTime ts(Timestamp t) { return t == null ? null : t.toLocalDateTime(); }

    private static String newAlias() {
        byte[] r = new byte[4];
        RNG.nextBytes(r);
        return "recovery-" + LocalDate.now().toString().replace("-", "") + "-" + HexFormat.of().formatHex(r);
    }

    private static void discard(RecoveryKeyStore store, String alias, char[] pass) {
        try { store.deleteEntry(alias, pass); } catch (RuntimeException ignored) { /* khóa mồ côi vô hại: không có tham chiếu DB */ }
    }

    static void wipe(char[] a) { if (a != null) Arrays.fill(a, '\0'); }
}
