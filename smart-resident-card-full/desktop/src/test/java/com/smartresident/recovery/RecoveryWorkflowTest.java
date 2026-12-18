package com.smartresident.recovery;

import com.smartresident.db.Db;
import com.smartresident.db.Page;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Session;
import com.smartresident.testsupport.PgTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import javax.crypto.Cipher;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.MGF1ParameterSpec;
import java.sql.SQLException;
import java.util.UUID;

import static com.smartresident.testsupport.CardFixtures.count;
import static com.smartresident.testsupport.CardFixtures.exec;
import static com.smartresident.testsupport.CardFixtures.scalarString;
import static org.junit.jupiter.api.Assertions.*;

/** Quy trình yêu cầu -> phê duyệt (maker-checker, TTL) -> mở MK -> đóng yêu cầu, kèm quyền theo vai trò và audit. */
@ExtendWith({PgTestSupport.class, PgTestSupport.ResetEach.class})
class RecoveryWorkflowTest {

    @TempDir Path dir;
    private RecoveryKeyStore store;
    private RecoveryKeyService keys;
    private final RecoveryRequestService requests = new RecoveryRequestService();
    private RecoveryService recovery;
    private RecoveryTestKit.CardWithEscrow card;
    private long mark;

    @BeforeEach
    void setUp() {
        store = RecoveryTestKit.store(dir);
        keys = RecoveryTestKit.adminWithKey(store);
        recovery = new RecoveryService(store);
        card = RecoveryTestKit.cardWithEscrow(keys, "Cư dân mất thẻ", "ACTIVE");
        mark = count("SELECT coalesce(max(audit_id),0) FROM audit_log");
        RecoveryTestKit.as("manager", "Demo@123");
    }

    private long audits(String where) { return count("SELECT count(*) FROM audit_log WHERE audit_id > " + mark + " AND " + where); }

    private RecoveryRequest create() { return requests.create(card.cardId(), "Mất thẻ", true, "CCCD 0790xxxx, đối chiếu ảnh"); }

    private static void asAdmin() { RecoveryTestKit.as("admin", "Admin@123"); }

    private static AppException code(Runnable r, ErrorCode c) {
        AppException e = assertThrows(AppException.class, r::run);
        assertEquals(c, e.code(), e.getMessage());
        return e;
    }

    // ---- tạo yêu cầu ---------------------------------------------------------------------------

    @Test
    void createRequiresIdentityVerificationAndRightCardState() {
        code(() -> requests.create(card.cardId(), "Mất thẻ", false, "ghi chú"), ErrorCode.VALIDATION_ERROR);
        code(() -> requests.create(card.cardId(), "Mất thẻ", true, "  "), ErrorCode.VALIDATION_ERROR);
        code(() -> requests.create(card.cardId(), " ", true, "ghi chú"), ErrorCode.VALIDATION_ERROR);
        code(() -> requests.create(UUID.randomUUID(), "Mất thẻ", true, "ghi chú"), ErrorCode.NOT_FOUND);
        assertEquals(0, count("SELECT count(*) FROM recovery_request"));

        RecoveryRequest r = create();
        assertEquals("REQUESTED", r.status());
        assertTrue(r.code().startsWith("RR-"));
        assertEquals(card.cardNumber(), r.cardNumber());
        assertEquals("manager", r.requestedByName());
        assertTrue(r.identityVerified());
        assertTrue(r.expiresAt().isAfter(r.requestedAt().plusDays(6)));
        assertEquals(1, audits("action='RECOVERY_REQUEST_CREATED' AND entity_id='" + r.code() + "' AND actor_username='manager'"));

        code(this::create, ErrorCode.CONFLICT);   // một thẻ một yêu cầu mở

        // thẻ REVOKED / không có ký quỹ
        asAdmin();
        UUID revoked = RecoveryTestKit.newCard(RecoveryTestKit.newResident("Cư dân B"), "ACTIVE");
        exec("UPDATE resident_card SET status='REVOKED' WHERE card_id = ?", revoked);
        RecoveryTestKit.as("manager", "Demo@123");
        code(() -> requests.create(revoked, "Mất thẻ", true, "ghi chú"), ErrorCode.INVALID_STATE);
        asAdmin();
        UUID noEscrow = RecoveryTestKit.newCard(RecoveryTestKit.newResident("Cư dân C"), "ACTIVE");
        RecoveryTestKit.as("manager", "Demo@123");
        code(() -> requests.create(noEscrow, "Mất thẻ", true, "ghi chú"), ErrorCode.INVALID_STATE);
    }

    @Test
    void permissionsPerRole() {
        // RECEPTION được tạo yêu cầu nhưng không duyệt/thực hiện/quản lý khóa
        RecoveryTestKit.as("reception", "Demo@123");
        RecoveryRequest r = create();
        code(() -> requests.approve(r.id(), null), ErrorCode.PERMISSION_DENIED);
        code(() -> requests.reject(r.id(), "x"), ErrorCode.PERMISSION_DENIED);
        code(() -> recovery.openMasterKey(r.id(), RecoveryTestKit.pass()), ErrorCode.PERMISSION_DENIED);
        // MANAGER cũng không duyệt
        RecoveryTestKit.as("manager", "Demo@123");
        code(() -> requests.approve(r.id(), null), ErrorCode.PERMISSION_DENIED);
        // các vai trò khác không tạo/đọc
        for (String u : new String[]{"security", "finance", "facility", "resident01"}) {
            RecoveryTestKit.as(u, "Demo@123");
            code(() -> requests.create(card.cardId(), "Mất thẻ", true, "ghi chú"), ErrorCode.PERMISSION_DENIED);
            code(() -> requests.get(r.id()), ErrorCode.PERMISSION_DENIED);
            code(() -> requests.list(null, null, 1, 10), ErrorCode.PERMISSION_DENIED);
        }
        Session.end();
        code(this::create, ErrorCode.AUTH_REQUIRED);
    }

    // ---- maker-checker ---------------------------------------------------------------------------

    @Test
    void approverMustDifferFromRequester() {
        asAdmin();
        RecoveryRequest r = create();           // ADMIN cũng có RECOVERY_REQUEST
        code(() -> requests.approve(r.id(), "tự duyệt"), ErrorCode.SEPARATION_OF_DUTIES);
        code(() -> requests.reject(r.id(), "tự từ chối"), ErrorCode.SEPARATION_OF_DUTIES);
        assertEquals("REQUESTED", requests.get(r.id()).status());
        assertEquals(2, audits("action LIKE 'RECOVERY_REQUEST_%' AND outcome='DENIED'"), "từ chối vi phạm phải được ghi DENIED");

        RecoveryTestKit.secondAdmin();
        RecoveryTestKit.as("admin2", "Admin2@12345");
        RecoveryRequest ok = requests.approve(r.id(), "Đã đối chiếu hồ sơ");
        assertEquals("APPROVED", ok.status());
        assertEquals("admin2", ok.approvedByName());
        assertNotNull(ok.approvedAt());
        assertEquals(1, audits("action='RECOVERY_REQUEST_APPROVED' AND actor_username='admin2'"));
        code(() -> requests.approve(r.id(), null), ErrorCode.INVALID_STATE);      // không duyệt hai lần
        code(() -> requests.reject(r.id(), "muộn"), ErrorCode.INVALID_STATE);
    }

    @Test
    void databaseEnforcesMakerCheckerToo() {
        RecoveryRequest r = create();
        SQLException e = assertThrows(SQLException.class, () -> {
            try (var c = PgTestSupport.connection(); var ps = c.prepareStatement(
                    "UPDATE recovery_request SET status='APPROVED', approved_by = requested_by, approved_at = now() WHERE request_id = ?")) {
                ps.setObject(1, r.id());
                ps.executeUpdate();
            }
        });
        assertEquals("23514", e.getSQLState());
    }

    @Test
    void rejectNeedsReasonAndFreesTheCard() {
        RecoveryRequest r = create();
        asAdmin();
        code(() -> requests.reject(r.id(), " "), ErrorCode.VALIDATION_ERROR);
        RecoveryRequest rej = requests.reject(r.id(), "Hồ sơ danh tính không khớp");
        assertEquals("REJECTED", rej.status());
        assertEquals("Hồ sơ danh tính không khớp", rej.rejectReason());
        assertEquals(1, audits("action='RECOVERY_REQUEST_REJECTED'"));
        RecoveryTestKit.as("manager", "Demo@123");
        assertEquals("REQUESTED", create().status(), "sau khi bị từ chối có thể tạo yêu cầu mới");
    }

    @Test
    void cancelByOwnerOrApproverOnly() {
        RecoveryRequest r = create();
        RecoveryTestKit.as("reception", "Demo@123");
        code(() -> requests.cancel(r.id(), "không phải của tôi"), ErrorCode.PERMISSION_DENIED);
        RecoveryTestKit.as("manager", "Demo@123");
        code(() -> requests.cancel(r.id(), " "), ErrorCode.VALIDATION_ERROR);
        assertEquals("CANCELLED", requests.cancel(r.id(), "Cư dân tìm thấy thẻ").status());
        code(() -> requests.cancel(r.id(), "lại"), ErrorCode.INVALID_STATE);
        assertEquals(1, audits("action='RECOVERY_REQUEST_CANCELLED'"));
        // admin hủy yêu cầu đã duyệt của người khác
        RecoveryRequest r2 = create();
        asAdmin();
        requests.approve(r2.id(), null);
        assertEquals("CANCELLED", requests.cancel(r2.id(), "Hủy theo yêu cầu cư dân").status());
    }

    // ---- TTL ---------------------------------------------------------------------------------

    @Test
    void expiredRequestCannotBeApprovedAndIsCancelled() {
        RecoveryRequest r = create();
        exec("UPDATE recovery_request SET requested_at = now() - interval '10 days', expires_at = now() - interval '3 days' WHERE request_id = ?", r.id());
        assertTrue(requests.get(r.id()).expired());
        asAdmin();
        code(() -> requests.approve(r.id(), null), ErrorCode.RECOVERY_EXPIRED);
        assertEquals("CANCELLED", scalarString("SELECT status FROM recovery_request WHERE request_id = ?", r.id()));
        assertEquals(1, audits("action='RECOVERY_REQUEST_EXPIRED'"));
        // tạo mới được ngay
        RecoveryTestKit.as("manager", "Demo@123");
        assertEquals("REQUESTED", create().status());
    }

    @Test
    void staleOpenRequestIsSweptWhenCreatingNewOne() {
        RecoveryRequest r = create();
        exec("UPDATE recovery_request SET requested_at = now() - interval '10 days', expires_at = now() - interval '3 days' WHERE request_id = ?", r.id());
        RecoveryRequest r2 = create();
        assertNotEquals(r.id(), r2.id());
        assertEquals("CANCELLED", scalarString("SELECT status FROM recovery_request WHERE request_id = ?", r.id()));
    }

    @Test
    void ttlComesFromSetting() {
        exec("UPDATE app_setting SET setting_value = '2' WHERE setting_key = 'recovery.request_ttl_days'");
        com.smartresident.admin.ConfigService.clearCache();
        RecoveryRequest r = create();
        assertTrue(r.expiresAt().isBefore(r.requestedAt().plusDays(3)));
        assertTrue(r.expiresAt().isAfter(r.requestedAt().plusDays(1)));
    }

    // ---- danh sách -------------------------------------------------------------------------------

    @Test
    void listFiltersByStatusAndKeyword() {
        RecoveryRequest r = create();
        asAdmin();
        RecoveryTestKit.CardWithEscrow other = RecoveryTestKit.cardWithEscrow(keys, "Nguyễn Văn Khác", "BLOCKED");
        RecoveryTestKit.as("manager", "Demo@123");
        RecoveryRequest r2 = requests.create(other.cardId(), "Mất thẻ", true, "đối chiếu");
        asAdmin();
        requests.approve(r2.id(), null);
        Page<RecoveryRequest> all = requests.list(null, null, 1, 10);
        assertEquals(2, all.total());
        assertEquals(r2.id(), all.items().get(0).id(), "mới nhất trước");
        assertEquals(1, requests.list("APPROVED", null, 1, 10).total());
        assertEquals(1, requests.list(null, "Nguyễn Văn", 1, 10).total());
        assertEquals(1, requests.list(null, card.cardNumber(), 1, 10).total());
        assertEquals(1, requests.list(null, r.code(), 1, 10).total());
        assertEquals(0, requests.list(null, "%", 1, 10).total());
        assertEquals(1, requests.list(null, null, 2, 1).items().size());
    }

    // ---- RecoveryService.openMasterKey / markExecuted --------------------------------------------

    @Test
    void openMasterKeyOnlyForApprovedAndNotExpired() {
        RecoveryRequest r = create();
        asAdmin();
        code(() -> recovery.openMasterKey(r.id(), RecoveryTestKit.pass()), ErrorCode.INVALID_STATE);   // chưa duyệt
        assertEquals(1, audits("action='RECOVERY_MK_OPENED' AND outcome='DENIED'"));
        RecoveryTestKit.secondAdmin();
        RecoveryTestKit.as("admin2", "Admin2@12345");
        requests.approve(r.id(), null);
        exec("UPDATE recovery_request SET requested_at = now() - interval '10 days', expires_at = now() - interval '1 day' WHERE request_id = ?", r.id());
        code(() -> recovery.openMasterKey(r.id(), RecoveryTestKit.pass()), ErrorCode.RECOVERY_EXPIRED);
        code(() -> recovery.openMasterKey(UUID.randomUUID(), RecoveryTestKit.pass()), ErrorCode.NOT_FOUND);
        assertEquals(0, audits("action='RECOVERY_MK_OPENED' AND outcome='SUCCESS'"));
    }

    @Test
    void fullRecoveryFlowTransfersMkWithoutLeaking() throws Exception {
        RecoveryRequest r = create();
        asAdmin();
        RecoveryTestKit.secondAdmin();
        RecoveryTestKit.as("admin2", "Admin2@12345");
        requests.approve(r.id(), "OK");
        asAdmin();

        // thẻ mới BLANK: khóa vận chuyển RSA-2048 do thẻ sinh (ở đây là test sinh)
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        KeyPair transport = g.generateKeyPair();
        byte[] transportRaw = RecoveryCrypto.rawPublicKey(transport.getPublic());

        char[] pw = RecoveryTestKit.pass();
        byte[] mkT, wDek;
        byte[] mkRef;
        MasterKeyHandle h = recovery.openMasterKey(r.id(), pw);
        for (char c : pw) assertEquals('\0', c, "mật khẩu kho phải bị xóa");
        try {
            assertEquals(r.cardId(), h.cardId());
            mkRef = h.mkRefForTest();
            assertArrayEquals(card.mk(), mkRef);
            mkT = h.encryptFor(transportRaw);
            wDek = h.wDek();
        } finally {
            h.close();
        }
        assertTrue(h.isClosed());
        for (byte b : mkRef) assertEquals(0, b, "MK phải bị xóa sau close()");
        assertEquals(ErrorCode.INVALID_STATE, assertThrows(AppException.class, () -> h.encryptFor(transportRaw)).code());
        assertArrayEquals(card.wDek(), wDek);

        // phía thẻ mới: giải mkT bằng khóa vận chuyển (OAEP-SHA256) phải ra đúng MK
        assertEquals(256, mkT.length);
        Cipher c = Cipher.getInstance("RSA/ECB/OAEPPadding");
        c.init(Cipher.DECRYPT_MODE, transport.getPrivate(),
                new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT));
        assertArrayEquals(card.mk(), c.doFinal(mkT));

        assertEquals(1, audits("action='RECOVERY_MK_OPENED' AND outcome='SUCCESS'"));
        String allAudit = scalarString("SELECT string_agg(details::text, ' ') FROM audit_log WHERE audit_id > " + mark);
        assertFalse(allAudit.contains(java.util.HexFormat.of().formatHex(card.mk())), "MK không được vào audit");
        assertFalse(allAudit.contains(RecoveryTestKit.PASS), "mật khẩu kho không được vào audit");

        // thẻ mới trong DB (cùng cư dân) + ký quỹ mới + đóng yêu cầu trong cùng transaction
        exec("UPDATE resident_card SET status='REVOKED' WHERE card_id = ?", card.cardId());
        UUID newCard = RecoveryTestKit.newCard(card.residentId(), "ACTIVE");
        RecoveryTestKit.escrowFor(keys, card.residentId(), newCard);
        Db.txVoid(tx -> recovery.markExecuted(tx, r.id(), newCard));

        RecoveryRequest done = requests.get(r.id());
        assertEquals("EXECUTED", done.status());
        assertEquals(newCard, done.newCardId());
        assertEquals("admin", scalarString("SELECT u.username FROM recovery_request r JOIN app_user u ON u.user_id = r.executed_by WHERE r.request_id = ?", r.id()));
        assertEquals("CONSUMED", scalarString("SELECT status FROM card_key_escrow WHERE card_id = ?", card.cardId()));
        assertEquals(1, count("SELECT count(*) FROM card_key_escrow WHERE card_id = ? AND status='ACTIVE'", newCard));
        assertEquals(1, audits("action='RECOVERY_EXECUTED' AND details->>'newCardHasEscrow' = 'true'"));
        code(() -> Db.txVoid(tx -> recovery.markExecuted(tx, r.id(), newCard)), ErrorCode.INVALID_STATE);   // không đóng hai lần
        code(() -> recovery.openMasterKey(r.id(), RecoveryTestKit.pass()), ErrorCode.INVALID_STATE);        // đã thực hiện
    }

    @Test
    void wrongStorePassphraseFailsAndIsAudited() {
        RecoveryRequest r = create();
        asAdmin();
        RecoveryTestKit.secondAdmin();
        RecoveryTestKit.as("admin2", "Admin2@12345");
        requests.approve(r.id(), null);
        asAdmin();
        char[] bad = "Sai-mat-khau-123".toCharArray();
        code(() -> recovery.openMasterKey(r.id(), bad), ErrorCode.RECOVERY_KEYSTORE_ERROR);
        assertEquals(1, audits("action='RECOVERY_MK_OPENED' AND outcome='FAILURE'"));
        assertEquals("APPROVED", requests.get(r.id()).status(), "thất bại không đổi trạng thái");
        code(() -> recovery.openMasterKey(r.id(), new char[0]), ErrorCode.VALIDATION_ERROR);
    }

    @Test
    void rotateBetweenApprovalAndExecutionStillRecovers() {
        RecoveryRequest r = create();
        asAdmin();
        RecoveryTestKit.secondAdmin();
        RecoveryTestKit.as("admin2", "Admin2@12345");
        requests.approve(r.id(), null);
        asAdmin();
        keys.rotate(RecoveryTestKit.pass(), "Xoay khóa giữa chừng");
        try (MasterKeyHandle h = recovery.openMasterKey(r.id(), RecoveryTestKit.pass())) {
            assertArrayEquals(card.mk(), h.mkRefForTest());
        }
    }

    @Test
    void markExecutedValidatesNewCardAndRollsBackWithTransaction() {
        RecoveryRequest r = create();
        asAdmin();
        RecoveryTestKit.secondAdmin();
        RecoveryTestKit.as("admin2", "Admin2@12345");
        requests.approve(r.id(), null);
        asAdmin();
        code(() -> Db.txVoid(tx -> recovery.markExecuted(tx, r.id(), card.cardId())), ErrorCode.VALIDATION_ERROR);   // cùng thẻ cũ
        code(() -> Db.txVoid(tx -> recovery.markExecuted(tx, r.id(), null)), ErrorCode.VALIDATION_ERROR);
        code(() -> Db.txVoid(tx -> recovery.markExecuted(tx, r.id(), UUID.randomUUID())), ErrorCode.NOT_FOUND);
        UUID otherResidentCard = RecoveryTestKit.newCard(RecoveryTestKit.newResident("Cư dân khác"), "ACTIVE");
        code(() -> Db.txVoid(tx -> recovery.markExecuted(tx, r.id(), otherResidentCard)), ErrorCode.VALIDATION_ERROR);
        // thẻ mới hợp lệ nhưng transaction bị hủy -> yêu cầu vẫn APPROVED
        exec("UPDATE resident_card SET status='REVOKED' WHERE card_id = ?", card.cardId());
        UUID newCard = RecoveryTestKit.newCard(card.residentId(), "ACTIVE");
        assertThrows(IllegalStateException.class, () -> Db.txVoid(tx -> {
            recovery.markExecuted(tx, r.id(), newCard);
            throw new IllegalStateException("hủy");
        }));
        assertEquals("APPROVED", requests.get(r.id()).status());
        assertEquals("ACTIVE", scalarString("SELECT status FROM card_key_escrow WHERE card_id = ?", card.cardId()));
        // quyền
        RecoveryTestKit.as("manager", "Demo@123");
        code(() -> Db.txVoid(tx -> recovery.markExecuted(tx, r.id(), newCard)), ErrorCode.PERMISSION_DENIED);
    }

    @Test
    void revokedKeyBlocksOpening() {
        RecoveryRequest r = create();
        asAdmin();
        RecoveryTestKit.secondAdmin();
        RecoveryTestKit.as("admin2", "Admin2@12345");
        requests.approve(r.id(), null);
        asAdmin();
        keys.revoke(keys.activeKey().keyId(), "Lộ khóa", true, null);
        code(() -> recovery.openMasterKey(r.id(), RecoveryTestKit.pass()), ErrorCode.INVALID_STATE);
    }
}
