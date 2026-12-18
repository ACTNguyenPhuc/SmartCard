package com.smartresident.cards;

import com.smartresident.card.CardManager;
import com.smartresident.cardauth.CardAuthFlow;
import com.smartresident.cardauth.CardAuthService;
import com.smartresident.cards.model.BlockReason;
import com.smartresident.cards.model.CardDetail;
import com.smartresident.cards.model.ChipMatch;
import com.smartresident.cards.model.ChipOptions;
import com.smartresident.cards.model.IssueResult;
import com.smartresident.cards.model.LifecycleResult;
import com.smartresident.cards.model.PinVerifyResult;
import com.smartresident.cards.service.CardLifecycleService;
import com.smartresident.cards.service.CardQueryService;
import com.smartresident.crypto.Operation;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.resident.service.ResidentService;
import com.smartresident.testsupport.IssueTestKit;
import com.smartresident.testsupport.PgTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static com.smartresident.testsupport.CardFixtures.count;
import static com.smartresident.testsupport.CardFixtures.scalarString;
import static org.junit.jupiter.api.Assertions.*;

@ExtendWith({PgTestSupport.class, PgTestSupport.ResetEach.class})
class CardLifecycleServiceTest {

    private final CardTestKit kit = new CardTestKit();
    private final CardLifecycleService life = new CardLifecycleService(() -> kit.svc, kit.serverStates::add);
    private final CardQueryService query = new CardQueryService(() -> kit.svc);
    private IssueResult card;

    @BeforeEach
    void setUp() {
        IssueTestKit.installRecoveryKey();
        PgTestSupport.loginAdmin();
        card = kit.issueAndChangePin(new ResidentService().eligibleForCard().get(0).id());
    }

    private AppException authDenied() {
        return assertThrows(AppException.class, () -> new CardAuthFlow(kit.svc).authenticate(Operation.CARD_AUTH, kit.pin.clone()));
    }

    @Test
    void at10_blockDeniesOnlineAuthAndLocksChipWithPuk() {
        assertDoesNotThrow(() -> new CardAuthFlow(kit.svc).authenticate(Operation.CARD_AUTH, kit.pin.clone()));
        LifecycleResult r = life.block(card.cardId(), BlockReason.LOST, "Mất ở thang máy", ChipOptions.withPuk(kit.pukBytes()));
        assertEquals("BLOCKED", r.newStatus());
        assertTrue(r.chipInReader());
        assertTrue(r.chipLocked());
        assertEquals(3, kit.sim.currentCardState());
        assertEquals("BLOCKED", scalarString("SELECT status FROM resident_card WHERE card_id=?::uuid", card.cardId().toString()));
        assertNotNull(scalarString("SELECT blocked_at FROM resident_card WHERE card_id=?::uuid", card.cardId().toString()));
        assertEquals("ACTIVE", scalarString("SELECT status FROM card_key WHERE card_id=?::uuid", card.cardId().toString()));
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='CARD_BLOCKED' AND entity_id=?", card.cardNumber()));
        assertTrue(kit.serverStates.contains(CardManager.ServerSideState.BLOCKED));
        // chip BLOCKED: luồng xác thực bị từ chối; DB BLOCKED: CardAuthService từ chối
        assertEquals(ErrorCode.CARD_BLOCKED, authDenied().code());
        assertEquals(ErrorCode.CARD_BLOCKED, assertThrows(AppException.class,
                () -> new CardAuthService().issueChallenge(card.cardId(), Operation.CARD_AUTH)).code());
        // khóa lần hai bị từ chối
        assertEquals(ErrorCode.CARD_BLOCKED, assertThrows(AppException.class, () -> life.block(card.cardId(), BlockReason.LOST, null)).code());
    }

    @Test
    void blockWithoutPukOnlyWarnsAndDbStillLocked() {
        LifecycleResult r = life.block(card.cardId(), BlockReason.STOLEN, null);
        assertTrue(r.chipInReader());
        assertFalse(r.chipSynced());
        assertFalse(r.warnings().isEmpty());
        assertEquals(2, kit.sim.currentCardState(), "chip vẫn ACTIVE vì không có PUK");
        assertEquals(ErrorCode.CARD_BLOCKED, assertThrows(AppException.class,
                () -> new CardAuthService().issueChallenge(card.cardId(), Operation.CARD_AUTH)).code());
        // PUK sai: DB vẫn khóa (đã khóa từ trước), lỗi chip không ném
        LifecycleResult bad = life.unblockCard(card.cardId(), "Tìm lại được thẻ", ChipOptions.withPuk("00000000".getBytes()));
        assertEquals("ACTIVE", bad.newStatus());
        assertFalse(bad.warnings().isEmpty() && kit.sim.currentCardState() == 3);
        assertDoesNotThrow(() -> new CardAuthService().issueChallenge(card.cardId(), Operation.CARD_AUTH));
    }

    @Test
    void blockAndUnblockWithPukRestoresChip() {
        life.block(card.cardId(), BlockReason.OTHER, "Tạm khóa", ChipOptions.withPuk(kit.pukBytes()));
        assertEquals(3, kit.sim.currentCardState());
        LifecycleResult r = life.unblockCard(card.cardId(), "Cư dân xuất trình giấy tờ", ChipOptions.withPuk(kit.pukBytes()));
        assertTrue(r.chipSynced());
        assertEquals(2, kit.sim.currentCardState());
        assertDoesNotThrow(() -> new CardAuthFlow(kit.svc).authenticate(Operation.CARD_AUTH, kit.pin.clone()));
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='CARD_UNBLOCKED'"));
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class, () -> life.unblockCard(card.cardId(), " ", ChipOptions.NONE)).code());
    }

    @Test
    void at10_revokeRevokesKeysAndCannotUnblock() {
        LifecycleResult r = life.revoke(card.cardId(), BlockReason.LOST, "Báo mất", ChipOptions.withPuk(kit.pukBytes()));
        assertEquals("REVOKED", r.newStatus());
        assertEquals("REVOKED", scalarString("SELECT status FROM card_key WHERE card_id=?::uuid", card.cardId().toString()));
        assertNotNull(scalarString("SELECT revoked_at FROM card_key WHERE card_id=?::uuid", card.cardId().toString()));
        assertNotNull(scalarString("SELECT revoked_at FROM resident_card WHERE card_id=?::uuid", card.cardId().toString()));
        assertTrue(kit.serverStates.contains(CardManager.ServerSideState.REVOKED));
        assertEquals(ErrorCode.CARD_REVOKED, assertThrows(AppException.class,
                () -> new CardAuthService().issueChallenge(card.cardId(), Operation.CARD_AUTH)).code());
        assertEquals(ErrorCode.CARD_REVOKED, assertThrows(AppException.class,
                () -> life.unblockCard(card.cardId(), "thử", ChipOptions.NONE)).code());
        assertEquals(1, count("SELECT count(*) FROM card_status_history WHERE card_id=?::uuid AND to_status='REVOKED'", card.cardId().toString()));
        // cư dân có thể được cấp thẻ mới
        assertTrue(new ResidentService().eligibleForCard().stream().anyMatch(x -> x.code().equals(card.residentCode())));
    }

    @Test
    void lostCardNotInReaderStillBlocked() {
        kit.sim.removeCard();
        LifecycleResult r = life.block(card.cardId(), BlockReason.LOST, null, ChipOptions.withPuk(kit.pukBytes()));
        assertFalse(r.chipInReader());
        assertEquals("BLOCKED", r.newStatus());
        assertEquals(ErrorCode.CARD_BLOCKED, assertThrows(AppException.class,
                () -> new CardAuthService().issueChallenge(card.cardId(), Operation.CARD_AUTH)).code());
    }

    @Test
    void at05_wrongPinDecrementsThenBlocksAndUnblockPinWorks() {
        PinVerifyResult ok = life.verifyPinOnly(kit.pin.clone());
        assertEquals(3, ok.retriesLeft());
        AppException e1 = assertThrows(AppException.class, () -> life.verifyPinOnly("111222".toCharArray()));
        assertEquals(ErrorCode.PIN_INVALID, e1.code());
        assertEquals(2, e1.retriesLeft());
        assertEquals(2, kit.svc.getCardInfo().pinTriesLeft());
        assertEquals(1, assertThrows(AppException.class, () -> life.verifyPinOnly("111222".toCharArray())).retriesLeft());
        assertEquals(ErrorCode.PIN_BLOCKED, assertThrows(AppException.class, () -> life.verifyPinOnly("111222".toCharArray())).code());
        assertEquals(0, kit.svc.getCardInfo().pinTriesLeft());
        assertEquals(2, count("SELECT count(*) FROM audit_log WHERE action='PIN_INVALID' AND entity_id=?", card.cardNumber()));
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='PIN_BLOCKED' AND entity_id=?", card.cardNumber()));
        assertEquals(0, count("SELECT count(*) FROM audit_log WHERE details::text LIKE '%111222%'"));
        // đúng PIN cũng không vào được
        assertEquals(ErrorCode.PIN_BLOCKED, assertThrows(AppException.class, () -> life.verifyPinOnly(kit.pin.clone())).code());

        // FR-11: cần CARD_UNBLOCK (chỉ ADMIN) + xác minh danh tính + lý do
        PgTestSupport.loginAs("manager", "Demo@123");
        assertEquals(ErrorCode.PERMISSION_DENIED, assertThrows(AppException.class,
                () -> life.unblockPin(card.cardId(), kit.pukBytes(), "739204".toCharArray(), "quên PIN", true)).code());
        PgTestSupport.loginAdmin();
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class,
                () -> life.unblockPin(card.cardId(), kit.pukBytes(), "739204".toCharArray(), "quên PIN", false)).code());
        byte[] wrong = "99999999".getBytes();
        AppException bad = assertThrows(AppException.class, () -> life.unblockPin(card.cardId(), wrong, "739204".toCharArray(), "quên PIN", true));
        assertEquals(ErrorCode.PIN_INVALID, bad.code());
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='CARD_PIN_UNBLOCK_FAILED'"));
        char[] np = "739204".toCharArray();
        life.unblockPin(card.cardId(), kit.pukBytes(), np, "Cư dân quên PIN, đã xuất trình CCCD", true);
        for (char ch : np) assertEquals('\0', ch);
        assertEquals(3, kit.svc.getCardInfo().pinTriesLeft());
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='CARD_PIN_UNBLOCKED' AND actor_username='admin'"));
        kit.pin = "739204".toCharArray();
        assertEquals(3, life.verifyPinOnly(kit.pin.clone()).retriesLeft());
    }

    @Test
    void changePinAndPolicy() {
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class,
                () -> life.changePin(kit.pin.clone(), "654321".toCharArray())).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class,
                () -> life.changePin(kit.pin.clone(), kit.pin.clone())).code());
        assertEquals(ErrorCode.PIN_INVALID, assertThrows(AppException.class,
                () -> life.changePin("000111".toCharArray(), "739204".toCharArray())).code());
        life.changePin(kit.pin.clone(), "739204".toCharArray());
        assertEquals(3, life.verifyPinOnly("739204".toCharArray()).retriesLeft());
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='CARD_PIN_CHANGED'"));
    }

    @Test
    void queryDetailSearchAndChipComparison() {
        var page = query.search(card.cardNumber(), null, 1, 10);
        assertEquals(1, page.total());
        assertEquals("K-01", page.items().get(0).keyLabel());
        assertEquals("v2.0", page.items().get(0).appletVersion());
        assertEquals(1, query.search("K-01", "ACTIVE", 1, 100).items().stream().filter(c -> c.cardId().equals(card.cardId())).count());
        CardDetail d = query.detail(card.cardId());
        assertEquals(259 * 3 - 1, d.publicKeyHex().length());   // modulus 256 byte + exponent 3 byte, hex cách nhau
        assertEquals(3, d.history().size());
        assertEquals("ACTIVE", d.history().get(0).toStatus());
        assertEquals(ChipMatch.Status.MATCH, query.compareWithChip(card.cardId()).status());
        // thẻ seed không khớp chip ảo -> MISMATCH
        String seedId = scalarString("SELECT card_id::text FROM resident_card WHERE card_number='SRC-000101'");
        ChipMatch mm = query.compareWithChip(java.util.UUID.fromString(seedId));
        assertEquals(ChipMatch.Status.MISMATCH, mm.status());
        assertTrue(mm.blocksSensitiveOperations());
        AppException e = assertThrows(AppException.class, () -> life.block(java.util.UUID.fromString(seedId), BlockReason.LOST, null, ChipOptions.strict(null)));
        assertEquals(ErrorCode.INVALID_STATE, e.code());
        assertEquals("ACTIVE", scalarString("SELECT status FROM resident_card WHERE card_number='SRC-000101'"));
        // rút thẻ -> NOT_READ, không lỗi
        kit.sim.removeCard();
        assertEquals(ChipMatch.Status.NOT_READ, query.compareWithChip(card.cardId()).status());
    }

    @Test
    void firstPinChangeFromDefaultStampsPinChangedAndIsAudited() {
        // thẻ khác: cấp xong còn PIN mặc định (PIN_MUST_CHANGE)
        PgTestSupport.loginAdmin();
        kit.sim.insertBlankCard();
        var second = kit.issueFull(new ResidentService().eligibleForCard().get(0).id());
        assertNull(scalarString("SELECT pin_changed_at FROM resident_card WHERE card_id=?::uuid", second.cardId().toString()));
        // PIN mới trùng PIN mặc định bị từ chối
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class,
                () -> life.changePin(kit.pinInitial.clone(), kit.pinInitial.clone())).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class,
                () -> life.changePin(kit.pinInitial.clone(), "123456".toCharArray())).code());
        life.changePin(kit.pinInitial.clone(), "739204".toCharArray());
        assertNotNull(scalarString("SELECT pin_changed_at FROM resident_card WHERE card_id=?::uuid", second.cardId().toString()));
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='CARD_PIN_CHANGED' AND entity_id=?", second.cardNumber()));
        assertEquals(0, count("SELECT count(*) FROM audit_log WHERE details::text LIKE '%739204%'"));
        assertFalse(kit.svc.getCardInfo().pinMustChange());
    }

    @Test
    void unblockPinAcceptsLongPukAndRejectsDefaultPin() {
        for (int i = 0; i < 4; i++) {
            try { life.verifyPinOnly("111222".toCharArray()); } catch (AppException ignored) { /* đếm sai tới khi khóa */ }
        }
        assertEquals(0, kit.svc.getCardInfo().pinTriesLeft());
        // PIN mới = PIN mặc định: bị từ chối, PUK không bị tiêu
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class,
                () -> life.unblockPin(card.cardId(), kit.pukBytes(), "123456".toCharArray(), "quên PIN", true)).code());
        // PUK ngắn hơn 8 hoặc dài hơn 16 chữ số: sai định dạng
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class,
                () -> life.unblockPin(card.cardId(), "1234567".getBytes(), "739204".toCharArray(), "quên PIN", true)).code());
        life.unblockPin(card.cardId(), kit.pukBytes(), "739204".toCharArray(), "Cư dân quên PIN", true);   // PUK 12 chữ số
        assertEquals(3, kit.svc.getCardInfo().pinTriesLeft());
        assertNotNull(scalarString("SELECT pin_changed_at FROM resident_card WHERE card_id=?::uuid", card.cardId().toString()));
    }

    @Test
    void revokeKeepsEscrowForLostCardRestore() {
        assertEquals(1, count("SELECT count(*) FROM card_key_escrow WHERE card_id=?::uuid AND status='ACTIVE'", card.cardId().toString()));
        life.revoke(card.cardId(), BlockReason.LOST, "Báo mất", ChipOptions.NONE);
        assertEquals(1, count("SELECT count(*) FROM card_key_escrow WHERE card_id=?::uuid AND status='ACTIVE'", card.cardId().toString()));
        assertEquals(1, count("SELECT count(*) FROM card_data_backup WHERE card_id=?::uuid", card.cardId().toString()));
    }

    @Test
    void permissionsAtLifecycle() {
        PgTestSupport.loginAs("finance", "Demo@123");
        assertEquals(ErrorCode.PERMISSION_DENIED, assertThrows(AppException.class, () -> life.block(card.cardId(), BlockReason.LOST, null)).code());
        assertEquals(ErrorCode.PERMISSION_DENIED, assertThrows(AppException.class, () -> query.search(null, null, 1, 10)).code());
        PgTestSupport.loginAs("security", "Demo@123");
        assertDoesNotThrow(() -> query.search(null, null, 1, 10));
        assertEquals("BLOCKED", life.block(card.cardId(), BlockReason.LOST, null).newStatus());
    }
}
