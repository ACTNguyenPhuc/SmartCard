package com.smartresident.recovery;

import com.smartresident.crypto.PublicKeys;
import com.smartresident.db.Db;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Session;
import com.smartresident.testsupport.PgTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.security.PrivateKey;
import java.util.List;
import java.util.UUID;

import static com.smartresident.testsupport.CardFixtures.count;
import static com.smartresident.testsupport.CardFixtures.scalarString;
import static org.junit.jupiter.api.Assertions.*;

@ExtendWith({PgTestSupport.class, PgTestSupport.ResetEach.class})
class RecoveryKeyServiceTest {

    @TempDir Path dir;
    private RecoveryKeyStore store;
    private RecoveryKeyService keys;
    private long mark;

    @BeforeEach
    void setUp() {
        store = RecoveryTestKit.store(dir);
        keys = new RecoveryKeyService(store);
        PgTestSupport.loginAdmin();
        mark = count("SELECT coalesce(max(audit_id),0) FROM audit_log");
    }

    private long audits(String where) { return count("SELECT count(*) FROM audit_log WHERE audit_id > " + mark + " AND " + where); }

    @Test
    void onlyAdminManagesKeysAndIssuersCanReadActivePublicKey() {
        Session.end();
        assertEquals(ErrorCode.AUTH_REQUIRED, assertThrows(AppException.class, () -> keys.list()).code());
        RecoveryTestKit.as("manager", "Demo@123");   // CARD_ISSUE nhưng không RECOVERY_KEY_MANAGE
        assertEquals(ErrorCode.PERMISSION_DENIED, assertThrows(AppException.class, () -> keys.generateFirstKey(RecoveryTestKit.pass())).code());
        assertEquals(ErrorCode.PERMISSION_DENIED, assertThrows(AppException.class, () -> keys.rotate(RecoveryTestKit.pass(), null)).code());
        assertEquals(ErrorCode.PERMISSION_DENIED, assertThrows(AppException.class, () -> keys.list()).code());
        RecoveryTestKit.as("admin", "Admin@123");
        keys.generateFirstKey(RecoveryTestKit.pass());
        RecoveryTestKit.as("manager", "Demo@123");
        assertEquals(259, keys.activeKey().publicKeyRaw().length);           // luồng cấp thẻ lấy khóa công khai
        RecoveryTestKit.as("reception", "Demo@123");
        assertEquals(ErrorCode.PERMISSION_DENIED, assertThrows(AppException.class, () -> keys.activeKey()).code());
    }

    @Test
    void generateFirstKeyStoresPublicKeyOnlyAndExposesRaw259() {
        assertEquals(ErrorCode.INVALID_STATE, assertThrows(AppException.class, () -> keys.activeKey()).code());
        char[] pw = RecoveryTestKit.pass();
        RecoveryKeyService.RecoveryKeyInfo k = keys.generateFirstKey(pw);
        for (char ch : pw) assertEquals('\0', ch, "mật khẩu kho phải bị xóa");
        assertEquals("ACTIVE", k.status());
        RecoveryKeyService.ActiveKey a = keys.activeKey();
        assertEquals(k.id(), a.keyId());
        assertArrayEquals(PublicKeys.spkiToRaw(k.publicKeySpki()), a.publicKeyRaw());
        assertEquals(k.fingerprint(), java.util.HexFormat.of().formatHex(PublicKeys.fingerprint(a.publicKeyRaw())));
        assertTrue(store.containsAlias(k.alias(), RecoveryTestKit.pass()));
        assertEquals(1, audits("action='RECOVERY_KEY_GENERATED' AND outcome='SUCCESS'"));
        assertEquals(0, audits("details::text ILIKE '%" + RecoveryTestKit.PASS + "%'"));
        // đã có ACTIVE: phải rotate
        assertEquals(ErrorCode.INVALID_STATE, assertThrows(AppException.class, () -> keys.generateFirstKey(RecoveryTestKit.pass())).code());
        // DB không chứa private key: chỉ có public (SPKI) - cột public_key không chứa PKCS#8
        byte[] d = ((java.security.interfaces.RSAPrivateKey) store.loadPrivateKey(k.alias(), RecoveryTestKit.pass()))
                .getPrivateExponent().toByteArray();
        byte[] probe = java.util.Arrays.copyOfRange(d, d.length - 32, d.length);
        String dbHex = scalarString("SELECT encode(public_key,'hex') FROM recovery_key WHERE recovery_key_id = ?", k.id());
        assertFalse(dbHex.contains(java.util.HexFormat.of().formatHex(probe)), "DB không được chứa phần tử bí mật của khóa riêng");
    }

    @Test
    void rotateReEncryptsAllActiveEscrowsAtomically() throws Exception {
        RecoveryKeyService.RecoveryKeyInfo k1 = keys.generateFirstKey(RecoveryTestKit.pass());
        List<RecoveryTestKit.CardWithEscrow> cards = List.of(
                RecoveryTestKit.cardWithEscrow(keys, "Cư dân 1", "ACTIVE"),
                RecoveryTestKit.cardWithEscrow(keys, "Cư dân 2", "BLOCKED"),
                RecoveryTestKit.cardWithEscrow(keys, "Cư dân 3", "ACTIVE"));
        String before = scalarString("SELECT encode(w_recovery,'hex') FROM card_key_escrow WHERE escrow_id = ?", cards.get(0).escrowId());
        assertEquals(3, keys.list().get(0).activeEscrows());

        char[] pw = RecoveryTestKit.pass();
        RecoveryKeyService.RecoveryKeyInfo k2 = keys.rotate(pw, "Định kỳ");
        for (char ch : pw) assertEquals('\0', ch);
        assertEquals("ACTIVE", k2.status());
        assertEquals(3, k2.activeEscrows());
        assertNotEquals(k1.id(), k2.id());
        assertEquals("RETIRED", scalarString("SELECT status FROM recovery_key WHERE recovery_key_id = ?", k1.id()));
        assertNotNull(scalarString("SELECT retired_at::text FROM recovery_key WHERE recovery_key_id = ?", k1.id()));
        assertEquals(0, count("SELECT count(*) FROM card_key_escrow WHERE status = 'ACTIVE' AND recovery_key_id = ?", k1.id()));

        PrivateKey newPriv = store.loadPrivateKey(k2.alias(), RecoveryTestKit.pass());
        for (RecoveryTestKit.CardWithEscrow c : cards) {
            byte[] w = hexBytes(scalarString("SELECT encode(w_recovery,'hex') FROM card_key_escrow WHERE escrow_id = ?", c.escrowId()));
            assertArrayEquals(c.mk(), RecoveryCrypto.decryptMk(newPriv, w), "MK phải giữ nguyên sau khi xoay khóa");
            assertEquals(k2.id().toString(), scalarString("SELECT recovery_key_id::text FROM card_key_escrow WHERE escrow_id = ?", c.escrowId()));
        }
        assertNotEquals(before, scalarString("SELECT encode(w_recovery,'hex') FROM card_key_escrow WHERE escrow_id = ?", cards.get(0).escrowId()));
        // W_DEK không đổi (không phụ thuộc khóa Recovery)
        assertArrayEquals(cards.get(0).wDek(), hexBytes(scalarString("SELECT encode(w_dek,'hex') FROM card_key_escrow WHERE escrow_id = ?", cards.get(0).escrowId())));
        assertEquals(1, audits("action='RECOVERY_KEY_ROTATED' AND details->>'reencryptedEscrows' = '3'"));
        assertEquals(1, count("SELECT count(*) FROM recovery_key WHERE status='ACTIVE'"));
        assertEquals(k2.id(), keys.activeKey().keyId());
    }

    @Test
    void rotateRollsBackWhenOldPrivateKeyIsMissingFromStore() {
        RecoveryKeyService.RecoveryKeyInfo k1 = keys.generateFirstKey(RecoveryTestKit.pass());
        RecoveryTestKit.cardWithEscrow(keys, "Cư dân 1", "ACTIVE");
        String esc = scalarString("SELECT encode(w_recovery,'hex') FROM card_key_escrow");

        // một kho KHÁC (cùng mật khẩu) không có khóa cũ -> không giải được ký quỹ
        RecoveryKeyStore other = RecoveryTestKit.store(dir.resolve("other"));
        other.generate("recovery-other-1", RecoveryTestKit.pass());
        RecoveryKeyService wrong = new RecoveryKeyService(other);
        assertEquals(ErrorCode.RECOVERY_KEYSTORE_ERROR, assertThrows(AppException.class, () -> wrong.rotate(RecoveryTestKit.pass(), null)).code());

        assertEquals("ACTIVE", scalarString("SELECT status FROM recovery_key WHERE recovery_key_id = ?", k1.id()));
        assertEquals(1, count("SELECT count(*) FROM recovery_key"));
        assertEquals(esc, scalarString("SELECT encode(w_recovery,'hex') FROM card_key_escrow"));
        assertEquals(1, other.aliases(RecoveryTestKit.pass()).size(), "khóa mới mồ côi phải được dọn khỏi kho");
        assertEquals(0, audits("action='RECOVERY_KEY_ROTATED'"));
    }

    @Test
    void rotateWithWrongPassphraseChangesNothing() {
        keys.generateFirstKey(RecoveryTestKit.pass());
        assertEquals(ErrorCode.RECOVERY_KEYSTORE_ERROR,
                assertThrows(AppException.class, () -> keys.rotate("Sai-mat-khau-123".toCharArray(), null)).code());
        assertEquals(1, count("SELECT count(*) FROM recovery_key"));
        assertEquals(1, store.aliases(RecoveryTestKit.pass()).size());
    }

    @Test
    void rotateWithoutActiveKeyFails() {
        keys.generateFirstKey(RecoveryTestKit.pass());
        UUID id = keys.activeKey().keyId();
        keys.revoke(id, "Test", false, null);
        assertEquals(ErrorCode.INVALID_STATE, assertThrows(AppException.class, () -> keys.rotate(RecoveryTestKit.pass(), null)).code());
        // sau khi revoke có thể tạo khóa đầu tiên mới
        assertDoesNotThrow(() -> keys.generateFirstKey(RecoveryTestKit.pass()));
        assertEquals(2, count("SELECT count(*) FROM recovery_key"));
    }

    @Test
    void revokeRefusedWhileEscrowsUseKeyUnlessForcedAndDeletesPrivateKey() {
        RecoveryKeyService.RecoveryKeyInfo k = keys.generateFirstKey(RecoveryTestKit.pass());
        RecoveryTestKit.cardWithEscrow(keys, "Cư dân 1", "ACTIVE");
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class, () -> keys.revoke(k.id(), " ", false, null)).code());
        assertEquals(ErrorCode.INVALID_STATE, assertThrows(AppException.class, () -> keys.revoke(k.id(), "Lộ khóa", false, null)).code());
        keys.revoke(k.id(), "Lộ khóa", true, RecoveryTestKit.pass());
        assertEquals("REVOKED", scalarString("SELECT status FROM recovery_key WHERE recovery_key_id = ?", k.id()));
        assertFalse(store.containsAlias(k.alias(), RecoveryTestKit.pass()), "khóa riêng phải bị xóa khỏi kho");
        assertEquals(1, audits("action='RECOVERY_KEY_REVOKED' AND details->>'forced' = 'true'"));
        assertEquals(1, audits("action='RECOVERY_KEY_DESTROYED'"));
        assertEquals(ErrorCode.INVALID_STATE, assertThrows(AppException.class, () -> keys.revoke(k.id(), "Lại", true, null)).code());
        // khóa REVOKED không dùng để ký quỹ mới
        UUID card = RecoveryTestKit.newCard(RecoveryTestKit.newResident("Cư dân X"), "ACTIVE");
        assertEquals(ErrorCode.INVALID_STATE, assertThrows(AppException.class,
                () -> Db.tx(c -> new EscrowService().saveEscrow(c, card, k.id(), RecoveryTestKit.random(256), RecoveryTestKit.random(60)))).code());
    }

    // ---- EscrowService -------------------------------------------------------------------------

    @Test
    void escrowSupersedesOlderAndBackupIsUpserted() {
        keys.generateFirstKey(RecoveryTestKit.pass());
        RecoveryTestKit.CardWithEscrow c = RecoveryTestKit.cardWithEscrow(keys, "Cư dân 1", "ACTIVE");
        EscrowService es = new EscrowService();
        assertEquals(c.escrowId(), es.loadEscrow(c.cardId()).escrowId());
        assertArrayEquals(c.wDek(), es.loadEscrow(c.cardId()).wDek());

        RecoveryTestKit.CardWithEscrow again = RecoveryTestKit.escrowFor(keys, c.residentId(), c.cardId());
        assertNotEquals(c.escrowId(), again.escrowId());
        assertEquals(again.escrowId(), es.loadEscrow(c.cardId()).escrowId());
        assertEquals("SUPERSEDED", scalarString("SELECT status FROM card_key_escrow WHERE escrow_id = ?", c.escrowId()));
        assertEquals(1, count("SELECT count(*) FROM card_key_escrow WHERE card_id = ? AND status='ACTIVE'", c.cardId()));

        Db.txVoid(tx -> es.saveBackup(tx, c.cardId(), 1, 120, new byte[8], RecoveryTestKit.random(200)));
        byte[] raw2 = RecoveryTestKit.random(300);
        Db.txVoid(tx -> es.saveBackup(tx, c.cardId(), 2, 3000, RecoveryTestKit.random(8), RecoveryTestKit.random(900)));
        Db.txVoid(tx -> es.saveBackup(tx, c.cardId(), 1, 130, new byte[8], raw2));   // upsert
        List<EscrowService.DataBackup> b = es.loadBackups(c.cardId());
        assertEquals(2, b.size());
        assertEquals(1, b.get(0).type());
        assertEquals(130, b.get(0).len());
        assertArrayEquals(raw2, b.get(0).raw());
        assertEquals(2, b.get(1).type());
        assertEquals(0, audits("details::text LIKE '%" + java.util.HexFormat.of().formatHex(raw2).substring(0, 20) + "%'"), "bản mã không vào audit");
        assertEquals(3, audits("action='CARD_BACKUP_SAVED'"));
    }

    @Test
    void escrowValidationAndGuard() {
        keys.generateFirstKey(RecoveryTestKit.pass());
        UUID keyId = keys.activeKey().keyId();
        UUID card = RecoveryTestKit.newCard(RecoveryTestKit.newResident("Cư dân 1"), "ACTIVE");
        EscrowService es = new EscrowService();
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class,
                () -> Db.tx(c -> es.saveEscrow(c, card, keyId, new byte[255], new byte[60]))).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class,
                () -> Db.tx(c -> es.saveEscrow(c, card, keyId, new byte[256], new byte[59]))).code());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(AppException.class,
                () -> Db.tx(c -> es.saveEscrow(c, UUID.randomUUID(), keyId, new byte[256], new byte[60]))).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class,
                () -> Db.txVoid(c -> es.saveBackup(c, card, 3, 10, new byte[8], new byte[10]))).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class,
                () -> Db.txVoid(c -> es.saveBackup(c, card, 1, 10, new byte[7], new byte[10]))).code());
        assertNull(es.loadEscrow(card));
        RecoveryTestKit.as("reception", "Demo@123");   // không CARD_ISSUE / RECOVERY_EXECUTE
        assertEquals(ErrorCode.PERMISSION_DENIED, assertThrows(AppException.class,
                () -> Db.tx(c -> es.saveEscrow(c, card, keyId, new byte[256], new byte[60]))).code());
        assertEquals(ErrorCode.PERMISSION_DENIED, assertThrows(AppException.class, () -> es.loadEscrow(card)).code());
        assertEquals(ErrorCode.PERMISSION_DENIED, assertThrows(AppException.class, () -> es.loadBackups(card)).code());
    }

    private static byte[] hexBytes(String h) { return java.util.HexFormat.of().parseHex(h); }
}
