package com.smartresident.cards;

import com.smartresident.card.CardInfo;
import com.smartresident.cardauth.CardAuthFlow;
import com.smartresident.cardauth.CardAuthResult;
import com.smartresident.cards.model.BlockReason;
import com.smartresident.cards.model.ChipOptions;
import com.smartresident.cards.model.InitialSecrets;
import com.smartresident.cards.model.IssueResult;
import com.smartresident.cards.model.IssueStep;
import com.smartresident.cards.service.IssueSession;
import com.smartresident.cards.service.PinPolicy;
import com.smartresident.crypto.Operation;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.resident.service.ResidentService;
import com.smartresident.testsupport.CardFixtures;
import com.smartresident.testsupport.IssueTestKit;
import com.smartresident.testsupport.PgTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.UUID;

import static com.smartresident.testsupport.CardFixtures.count;
import static com.smartresident.testsupport.CardFixtures.scalarString;
import static org.junit.jupiter.api.Assertions.*;

/** Luồng cấp thẻ v2: PIN mặc định (bắt buộc đổi), RSA sinh trên thẻ, ký quỹ khóa, ghi dữ liệu, tài khoản RESIDENT. */
@ExtendWith({PgTestSupport.class, PgTestSupport.ResetEach.class})
class CardIssueServiceTest {

    private final CardTestKit kit = new CardTestKit();
    private UUID resident;

    @BeforeEach
    void setUp() {
        IssueTestKit.installRecoveryKey();
        PgTestSupport.loginAs("manager", "Demo@123");
        resident = new ResidentService().eligibleForCard().get(0).id();
    }

    @Test
    void at03_issueEndToEndWithDefaultPin() {
        IssueResult res = kit.issueFull(resident);
        String id = res.cardId().toString();
        assertEquals("ACTIVE", scalarString("SELECT status FROM resident_card WHERE card_id=?::uuid", id));
        assertNotNull(scalarString("SELECT activated_at FROM resident_card WHERE card_id=?::uuid", id));
        assertNotNull(scalarString("SELECT issued_by FROM resident_card WHERE card_id=?::uuid", id));
        assertNull(scalarString("SELECT pin_changed_at FROM resident_card WHERE card_id=?::uuid", id), "PIN mặc định chưa được đổi");
        assertEquals("v2.0", scalarString("SELECT applet_version FROM resident_card WHERE card_id=?::uuid", id));
        assertEquals("ACTIVE", scalarString("SELECT status FROM card_key WHERE card_id=?::uuid", id));
        assertEquals("RSA2048-PSS-SHA256", scalarString("SELECT algorithm FROM card_key WHERE card_id=?::uuid", id));
        assertEquals("K-01", res.keyLabel());
        assertEquals("64", scalarString("SELECT length(fingerprint)::text FROM card_key WHERE card_id=?::uuid", id));
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='CARD_ISSUED' AND entity_id=?", res.cardNumber()));
        assertEquals(3, count("SELECT count(*) FROM card_status_history WHERE card_id=?::uuid", id));
        // PIN ban đầu là PIN mặc định cấu hình, không ngẫu nhiên
        assertArrayEquals(PinPolicy.defaultPin(), kit.pinInitial);
        assertEquals(12, kit.puk.length);
        // chip ACTIVE + PIN_MUST_CHANGE
        CardInfo info = kit.svc.getCardInfo();
        assertEquals(2, info.state());
        assertEquals(res.cardId(), info.cardId());
        assertTrue(info.pinMustChange());
        // ký quỹ khóa + bản sao bản mã dữ liệu trong DB (hạ tầng khôi phục mất thẻ)
        assertEquals(1, count("SELECT count(*) FROM card_key_escrow WHERE card_id=?::uuid AND status='ACTIVE'", id));
        assertEquals(1, count("SELECT count(*) FROM card_data_backup WHERE card_id=?::uuid AND obj_type=1", id));
        // public key trong DB chính là khóa trên thẻ
        assertEquals(res.fingerprint(), scalarString("SELECT fingerprint FROM card_key WHERE card_id=?::uuid", id));
        // chuỗi xác thực thẻ: PIN (mặc định, thẻ giải mã khóa riêng RSA) rồi RSA-PSS; không có PIN thì thẻ từ chối ký
        AppException noPin = assertThrows(AppException.class, () -> kit.svc.signChallenge(new byte[]{1, 1, 2, 0, 1}));
        assertEquals(ErrorCode.INVALID_STATE, noPin.code());
        CardAuthResult auth = new CardAuthFlow(kit.svc).authenticateCard(PinPolicy.defaultPin());
        assertEquals(res.cardId(), auth.cardId());
        // không có PIN/PUK trong audit
        String pukS = new String(kit.puk);
        assertEquals(0, count("SELECT count(*) FROM audit_log WHERE details::text LIKE ?", "%" + pukS + "%"));
        // kết quả giữ bí mật ban đầu, có thể xóa
        assertNotNull(res.secrets());
        res.wipe();
        for (char ch : res.secrets().puk()) assertEquals('\0', ch);
    }

    @Test
    void residentAccountCreatedOnceWithRole() {
        IssueResult res = kit.issueFull(resident);
        assertNotNull(res.account());
        assertTrue(res.account().created());
        assertNotNull(res.account().temporaryPassword());
        UUID uid = res.account().userId();
        assertEquals(1, count("SELECT count(*) FROM app_user WHERE resident_id=?", resident));
        assertEquals(1, count("SELECT count(*) FROM user_role ur JOIN app_role r ON r.role_id=ur.role_id WHERE ur.user_id=? AND r.role_code='RESIDENT'", uid));
        assertEquals(0, count("SELECT count(*) FROM audit_log WHERE details::text LIKE ?", "%" + new String(res.account().temporaryPassword()) + "%"));
        // cấp lại thẻ cho cùng cư dân: không tạo tài khoản thứ hai, không lộ mật khẩu tạm lần nữa
        kit.sim.insertBlankCard();
        IssueSession s = kit.issue.reissue(res.cardId(), BlockReason.LOST, "Mất thẻ", ChipOptions.NONE);
        IssueResult second = kit.runIssue(s);
        assertEquals(1, count("SELECT count(*) FROM app_user WHERE resident_id=?", resident));
        assertFalse(second.account().created());
        assertNull(second.account().temporaryPassword());
    }

    @Test
    void noActiveRecoveryKeyGivesClearError() {
        CardFixtures.exec("UPDATE recovery_key SET status='RETIRED', retired_at=now()");
        AppException e = assertThrows(AppException.class, () -> kit.issue.begin(resident));
        assertEquals(ErrorCode.INVALID_STATE, e.code());
        assertTrue(e.getMessage().contains("Recovery"), e.getMessage());
        assertEquals(0, count("SELECT count(*) FROM resident_card WHERE resident_id=?", resident));
    }

    @Test
    void kdfIterationsBelowMinimumRefusedUnlessTestHook() {
        IssueSession.setKdfIterationsForTests(0);   // bỏ hook: dùng cấu hình DB, thử hạ ngưỡng
        try {
            CardFixtures.exec("UPDATE app_setting SET setting_value='1000' WHERE setting_key='card.kdf_iterations'");
            com.smartresident.admin.ConfigService.clearCache();
            IssueSession s = kit.issue.begin(resident);
            s.connectCard(); s.confirmApplet(); s.createRecord();
            s.prepareInitialSecrets().wipe();
            AppException e = assertThrows(AppException.class, s::generateKey);
            assertEquals(ErrorCode.INVALID_STATE, e.code());
            s.cancel("test");
        } finally {
            com.smartresident.admin.ConfigService.clearCache();
            IssueSession.setKdfIterationsForTests(com.smartresident.testsupport.CardTestSupport.KDF_ITER);
        }
    }

    @Test
    void stepsMustRunInOrderAndSecretsOnce() {
        IssueSession s = kit.issue.begin(resident);
        assertEquals(IssueStep.CONNECT_CARD, s.step());
        assertEquals(ErrorCode.INVALID_STATE, assertThrows(AppException.class, s::createRecord).code());
        s.connectCard();
        s.confirmApplet();
        s.createRecord();
        assertTrue(s.cardNumber().startsWith("SRC-"));
        assertEquals("PREPARING", scalarString("SELECT status FROM resident_card WHERE card_id=?::uuid", s.cardId().toString()));
        InitialSecrets sec = s.prepareInitialSecrets();
        assertArrayEquals(PinPolicy.defaultPin(), sec.pin());
        assertEquals(12, sec.puk().length);
        assertEquals(IssueStep.GENERATE_KEY, s.step());
        assertEquals(ErrorCode.INVALID_STATE, assertThrows(AppException.class, s::prepareInitialSecrets).code());
        sec.wipe();
        // cư dân có thẻ sống: không begin được lần hai
        assertEquals(ErrorCode.CONFLICT, assertThrows(AppException.class, () -> kit.issue.begin(resident)).code());
        s.cancel("test");
    }

    @Test
    void nonBlankCardRejectedAtStep3() {
        kit.issueFull(resident);
        IssueSession s = kit.issue.begin(new ResidentService().eligibleForCard().get(0).id());
        s.connectCard();
        AppException e = assertThrows(AppException.class, s::confirmApplet);
        assertEquals(ErrorCode.INVALID_STATE, e.code());
        assertEquals(IssueStep.CONFIRM_APPLET, s.step());
        kit.sim.insertBlankCard();
        assertDoesNotThrow(s::confirmApplet);
        s.cancel("test");
    }

    @Test
    void customPukValidatedAndUsed() {
        IssueSession s = kit.issue.begin(resident);
        s.connectCard(); s.confirmApplet(); s.createRecord();
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class, () -> s.prepareInitialSecrets("12345678".toCharArray())).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class, () -> s.prepareInitialSecrets("1234".toCharArray())).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class, () -> s.prepareInitialSecrets("12345678901234567".toCharArray())).code());
        assertEquals(IssueStep.PREPARE_SECRETS, s.step());
        InitialSecrets sec = s.prepareInitialSecrets("5820394716".toCharArray());   // 10 chữ số
        assertArrayEquals("5820394716".toCharArray(), sec.puk());
        sec.wipe();
        s.generateKey(); s.registerPublicKey(); s.verifyKeyOwnership(); s.writeCardData();
        IssueResult res = s.activate();
        assertEquals("ACTIVE", scalarString("SELECT status FROM resident_card WHERE card_id=?::uuid", res.cardId().toString()));
        assertEquals(0, count("SELECT count(*) FROM audit_log WHERE details::text LIKE ?", "%5820394716%"));
    }

    @Test
    void failureMidwayNeverLeavesActive() {
        IssueSession s = kit.issue.begin(resident);
        s.connectCard(); s.confirmApplet(); s.createRecord();
        s.prepareInitialSecrets().wipe();
        s.generateKey();
        s.registerPublicKey();
        UUID cardId = s.cardId();
        kit.sim.removeCard();
        AppException e = assertThrows(AppException.class, s::verifyKeyOwnership);
        assertEquals(ErrorCode.CARD_NOT_PRESENT, e.code());
        assertEquals(IssueSession.State.IN_PROGRESS, s.state());   // lỗi tạm thời: phiên giữ nguyên để thử lại
        kit.sim.insertCard();
        s.cancel("Hủy giữa chừng");
        assertEquals(IssueSession.State.CANCELLED, s.state());
        assertEquals("PERSONALIZATION_FAILED", scalarString("SELECT status FROM resident_card WHERE card_id=?::uuid", cardId.toString()));
        assertEquals("REVOKED", scalarString("SELECT status FROM card_key WHERE card_id=?::uuid", cardId.toString()));
        assertEquals(3, kit.sim.currentCardState());
        assertEquals(0, count("SELECT count(*) FROM resident_card WHERE status='ACTIVE' AND card_id=?::uuid", cardId));
        assertDoesNotThrow(() -> kit.issue.begin(resident));
    }

    @Test
    void dbFailureAtActivationBlocksChip() {
        IssueSession s = kit.runUntilActivate(resident);
        UUID cardId = s.cardId();
        assertEquals(2, kit.sim.currentCardState());   // chip đã ACTIVE trước bước 10
        CardFixtures.exec("UPDATE card_key SET status='REVOKED' WHERE card_id=?", cardId);
        assertThrows(AppException.class, s::activate);
        assertEquals(IssueSession.State.FAILED, s.state());
        assertEquals("PERSONALIZATION_FAILED", scalarString("SELECT status FROM resident_card WHERE card_id=?::uuid", cardId.toString()));
        assertEquals(3, kit.sim.currentCardState(), "chip phải bị khóa lại");
        assertEquals(0, count("SELECT count(*) FROM audit_log WHERE action='CARD_ISSUED' AND entity_id=(SELECT card_number FROM resident_card WHERE card_id=?::uuid)", cardId.toString()));
        assertEquals(0, count("SELECT count(*) FROM app_user WHERE resident_id=?", resident), "tài khoản chỉ tạo khi kích hoạt thành công");
    }

    @Test
    void permissionDeniedForReception() {
        PgTestSupport.loginAs("reception", "Demo@123");
        assertEquals(ErrorCode.PERMISSION_DENIED, assertThrows(AppException.class, () -> kit.issue.begin(resident)).code());
    }

    @Test
    void reissueRevokesOldAndUsesNewIds() {
        IssueResult first = kit.issueFull(resident);
        kit.sim.insertBlankCard();
        IssueSession s = kit.issue.reissue(first.cardId(), BlockReason.LOST, "Mất thẻ", ChipOptions.NONE);
        assertEquals("REVOKED", scalarString("SELECT status FROM resident_card WHERE card_id=?::uuid", first.cardId().toString()));
        assertEquals("REVOKED", scalarString("SELECT status FROM card_key WHERE card_id=?::uuid", first.cardId().toString()));
        assertEquals(1, count("SELECT count(*) FROM card_key_escrow WHERE card_id=?::uuid", first.cardId().toString()), "thu hồi không xóa ký quỹ");
        assertNotEquals(first.cardId(), s.cardId());
        assertNotEquals(first.keyId(), s.keyId());
        assertNotNull(s.previousRevocation());
        IssueResult second = kit.runIssue(s);
        assertEquals("ACTIVE", scalarString("SELECT status FROM resident_card WHERE card_id=?::uuid", second.cardId().toString()));
        assertNotEquals(first.fingerprint(), second.fingerprint());
    }

    @Test
    void exportAuditRecordsEventWithoutSecrets() {
        IssueSession s = kit.issue.begin(resident);
        s.connectCard(); s.confirmApplet(); s.createRecord();
        s.prepareInitialSecrets("58203947".toCharArray()).wipe();
        s.auditSecretsExported();
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='CARD_SECRETS_EXPORTED'"));
        assertEquals(0, count("SELECT count(*) FROM audit_log WHERE details::text LIKE ?", "%58203947%"));
        s.cancel("test");
    }
}
