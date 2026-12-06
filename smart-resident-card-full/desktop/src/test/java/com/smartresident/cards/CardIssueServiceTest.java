package com.smartresident.cards;

import com.smartresident.card.CardInfo;
import com.smartresident.cards.model.BlockReason;
import com.smartresident.cards.model.ChipOptions;
import com.smartresident.cards.model.InitialSecrets;
import com.smartresident.cards.model.IssueResult;
import com.smartresident.cards.model.IssueStep;
import com.smartresident.cardauth.CardAuthFlow;
import com.smartresident.cardauth.CardAuthResult;
import com.smartresident.crypto.Operation;
import com.smartresident.cards.service.IssueSession;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.resident.model.ResidentLookup;
import com.smartresident.resident.service.ResidentService;
import com.smartresident.testsupport.PgTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.UUID;

import static com.smartresident.testsupport.CardFixtures.count;
import static com.smartresident.testsupport.CardFixtures.scalarString;
import static org.junit.jupiter.api.Assertions.*;

@ExtendWith({PgTestSupport.class, PgTestSupport.ResetEach.class})
class CardIssueServiceTest {

    private final CardTestKit kit = new CardTestKit();
    private UUID resident;

    @BeforeEach
    void setUp() {
        PgTestSupport.loginAs("manager", "Demo@123");
        ResidentLookup r = new ResidentService().eligibleForCard().get(0);
        resident = r.id();
    }

    @Test
    void at03_issueEndToEnd() {
        IssueResult res = kit.issueFull(resident);
        String id = res.cardId().toString();
        assertEquals("ACTIVE", scalarString("SELECT status FROM resident_card WHERE card_id=?::uuid", id));
        assertNotNull(scalarString("SELECT activated_at FROM resident_card WHERE card_id=?::uuid", id));
        assertNotNull(scalarString("SELECT issued_by FROM resident_card WHERE card_id=?::uuid", id));
        assertEquals("v1.0", scalarString("SELECT applet_version FROM resident_card WHERE card_id=?::uuid", id));
        assertEquals("ACTIVE", scalarString("SELECT status FROM card_key WHERE card_id=?::uuid", id));
        assertEquals("K-01", res.keyLabel());
        assertEquals("64", scalarString("SELECT length(fingerprint)::text FROM card_key WHERE card_id=?::uuid", id));
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='CARD_ISSUED' AND entity_id=?", res.cardNumber()));
        assertEquals(4, count("SELECT count(*) FROM card_status_history WHERE card_id=?::uuid", id));
        // chip ACTIVE, PIN đổi rồi, đúng card_id
        CardInfo info = kit.svc.getCardInfo();
        assertEquals(2, info.state());
        assertEquals(res.cardId(), info.cardId());
        assertFalse(info.pinMustChange());
        // chuỗi xác thực online đầy đủ qua core
        CardAuthResult auth = new CardAuthFlow(kit.svc).authenticate(Operation.CARD_AUTH, kit.pin.clone());
        assertEquals(res.cardId(), auth.cardId());
        // không có PIN/PUK trong DB, audit
        String pinS = new String(kit.pinInitial), pukS = new String(kit.puk);
        assertEquals(0, count("SELECT count(*) FROM audit_log WHERE details::text LIKE ? OR details::text LIKE ?", "%" + pinS + "%", "%" + pukS + "%"));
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
        assertEquals(6, sec.pin().length);
        assertEquals(8, sec.puk().length);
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
    }

    @Test
    void weakNewPinRejectedWithoutFailingSession() {
        IssueSession s = kit.issue.begin(resident);
        s.connectCard(); s.confirmApplet(); s.createRecord();
        InitialSecrets sec = s.prepareInitialSecrets();
        sec.wipe();
        s.generateKey(); s.registerPublicKey();
        assertEquals("PENDING", scalarString("SELECT status FROM resident_card WHERE card_id=?::uuid", s.cardId().toString()));
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class, () -> s.changeInitialPin("123456".toCharArray())).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class, () -> s.changeInitialPin("12ab56".toCharArray())).code());
        assertEquals(IssueSession.State.IN_PROGRESS, s.state());
        assertDoesNotThrow(() -> s.changeInitialPin("739204".toCharArray()));
        s.cancel("dừng");
    }

    @Test
    void failureMidwayNeverLeavesActive() {
        IssueSession s = kit.issue.begin(resident);
        s.connectCard(); s.confirmApplet(); s.createRecord();
        s.prepareInitialSecrets().wipe();
        s.generateKey();
        s.registerPublicKey();
        // thẻ bị thay bằng thẻ khác (không rút) => lỗi tạm thời, phiên giữ nguyên
        UUID cardId = s.cardId();
        kit.sim.removeCard();
        AppException e = assertThrows(AppException.class, () -> s.changeInitialPin("739204".toCharArray()));
        assertEquals(ErrorCode.CARD_NOT_PRESENT, e.code());
        assertEquals(IssueSession.State.IN_PROGRESS, s.state());
        kit.sim.insertCard();
        // nhân viên hủy: thẻ PERSONALIZATION_FAILED, khóa REVOKED, chip BLOCKED (PUK của phiên)
        s.cancel("Hủy giữa chừng");
        assertEquals(IssueSession.State.CANCELLED, s.state());
        assertEquals("PERSONALIZATION_FAILED", scalarString("SELECT status FROM resident_card WHERE card_id=?::uuid", cardId.toString()));
        assertEquals("REVOKED", scalarString("SELECT status FROM card_key WHERE card_id=?::uuid", cardId.toString()));
        assertEquals(3, kit.sim.currentCardState());
        assertEquals(0, count("SELECT count(*) FROM resident_card WHERE status='ACTIVE' AND card_id=?::uuid", cardId));
        // sau hủy có thể cấp lại cho cư dân
        assertDoesNotThrow(() -> kit.issue.begin(resident));
    }

    @Test
    void dbFailureAtActivationBlocksChip() {
        IssueSession s = kit.runUntilActivate(resident);
        UUID cardId = s.cardId();
        assertEquals(2, kit.sim.currentCardState());   // chip đã ACTIVE trước bước 10
        // phá DB: xóa khóa đã đăng ký -> bước 10 phải lỗi
        com.smartresident.testsupport.CardFixtures.exec("UPDATE card_key SET status='REVOKED' WHERE card_id=?", cardId);
        assertThrows(AppException.class, s::activate);
        assertEquals(IssueSession.State.FAILED, s.state());
        assertEquals("PERSONALIZATION_FAILED", scalarString("SELECT status FROM resident_card WHERE card_id=?::uuid", cardId.toString()));
        assertEquals(3, kit.sim.currentCardState(), "chip phải bị khóa lại");
        assertEquals(0, count("SELECT count(*) FROM audit_log WHERE action='CARD_ISSUED' AND entity_id=(SELECT card_number FROM resident_card WHERE card_id=?::uuid)", cardId.toString()));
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
        CardTestKit k2 = kit;   // cùng reader ảo
        IssueSession s = k2.issue.reissue(first.cardId(), BlockReason.LOST, "Mất thẻ", ChipOptions.NONE);
        assertEquals("REVOKED", scalarString("SELECT status FROM resident_card WHERE card_id=?::uuid", first.cardId().toString()));
        assertEquals("REVOKED", scalarString("SELECT status FROM card_key WHERE card_id=?::uuid", first.cardId().toString()));
        assertNotEquals(first.cardId(), s.cardId());
        assertNotEquals(first.keyId(), s.keyId());
        assertNotNull(s.previousRevocation());
        k2.pin = "908172".toCharArray();
        s.connectCard(); s.confirmApplet(); s.createRecord();
        s.prepareInitialSecrets().wipe();
        s.generateKey(); s.registerPublicKey();
        s.changeInitialPin(k2.pin.clone());
        s.verifyKeyOwnership();
        IssueResult second = s.activate();
        assertEquals("ACTIVE", scalarString("SELECT status FROM resident_card WHERE card_id=?::uuid", second.cardId().toString()));
        assertNotEquals(first.fingerprint(), second.fingerprint());
    }

    @Test
    void customPinAndPukAreUsedOnChip() {
        IssueSession s = kit.issue.begin(resident);
        s.connectCard(); s.confirmApplet(); s.createRecord();
        // PIN/PUK tự nhập quá dễ đoán bị từ chối, phiên vẫn ở bước 5 và có thể nhập lại
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class,
                () -> s.prepareInitialSecrets("111111".toCharArray(), null)).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class,
                () -> s.prepareInitialSecrets(null, "12345678".toCharArray())).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class,
                () -> s.prepareInitialSecrets(null, "1234".toCharArray())).code());
        assertEquals(IssueStep.INITIAL_PIN, s.step());
        InitialSecrets sec = s.prepareInitialSecrets("704913".toCharArray(), "58203947".toCharArray());
        assertArrayEquals("704913".toCharArray(), sec.pin());
        assertArrayEquals("58203947".toCharArray(), sec.puk());
        sec.wipe();
        s.generateKey(); s.registerPublicKey();
        // PIN ban đầu tự nhập phải là PIN thật trên chip (changeInitialPin VERIFY nó trước), PUK tự nhập dùng để ACTIVE
        s.changeInitialPin("739204".toCharArray());
        s.verifyKeyOwnership();
        IssueResult res = s.activate();
        assertEquals("ACTIVE", scalarString("SELECT status FROM resident_card WHERE card_id=?::uuid", res.cardId().toString()));
        // PIN/PUK tự nhập không lọt vào audit
        assertEquals(0, count("SELECT count(*) FROM audit_log WHERE details::text LIKE ? OR details::text LIKE ?", "%704913%", "%58203947%"));
    }

    @Test
    void exportAuditRecordsEventWithoutSecrets() {
        IssueSession s = kit.issue.begin(resident);
        s.connectCard(); s.confirmApplet(); s.createRecord();
        s.prepareInitialSecrets("704913".toCharArray(), "58203947".toCharArray()).wipe();
        s.auditSecretsExported();
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='CARD_SECRETS_EXPORTED'"));
        assertEquals(0, count("SELECT count(*) FROM audit_log WHERE details::text LIKE ? OR details::text LIKE ?", "%704913%", "%58203947%"));
        s.cancel("test");
    }
}
