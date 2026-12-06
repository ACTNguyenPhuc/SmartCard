package com.smartresident.cardauth;

import com.smartresident.card.Apdu;
import com.smartresident.card.CardService;
import com.smartresident.card.SimulatedCardTransport;
import com.smartresident.crypto.CanonicalPayload;
import com.smartresident.crypto.Operation;
import com.smartresident.crypto.SignatureVerifier;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Session;
import com.smartresident.testsupport.CardFixtures;
import com.smartresident.testsupport.CardFixtures.TestCard;
import com.smartresident.testsupport.PgTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.UUID;

import static com.smartresident.testsupport.CardFixtures.count;
import static com.smartresident.testsupport.CardFixtures.exec;
import static com.smartresident.testsupport.CardFixtures.scalarString;
import static org.junit.jupiter.api.Assertions.*;

/** CardAuthFlow chạy với thẻ ảo (SimulatedCardTransport) + PostgreSQL nhúng: PIN -> challenge -> ký -> verify. */
@ExtendWith({PgTestSupport.class, PgTestSupport.ResetEach.class})
class CardAuthFlowTest {

    static final byte[] PUK = "87654321".getBytes(StandardCharsets.US_ASCII);

    private SimulatedCardTransport sim;
    private CardService card;
    private CardAuthFlow flow;
    private TestCard reg;
    private UUID cardId;
    private UUID keyId;

    private static char[] pin() { return "123456".toCharArray(); }

    @BeforeEach
    void setUp() {
        PgTestSupport.loginAs("security", "Demo@123");
        sim = new SimulatedCardTransport((Path) null);
        sim.insertBlankCard();
        card = new CardService(sim);
        cardId = UUID.randomUUID();
        keyId = UUID.randomUUID();
        card.personalize(cardId, keyId, pin(), PUK.clone());
        card.setCardState(Apdu.STATE_ACTIVE, PUK.clone());
        reg = CardFixtures.registerCard(cardId, keyId, card.getPublicKey());
        flow = new CardAuthFlow(card);
    }

    private static AppException fails(ErrorCode code, Runnable r) {
        AppException e = assertThrows(AppException.class, r::run);
        assertEquals(code, e.code(), e.getMessage());
        return e;
    }

    @Test
    void authenticateWithCorrectPin() {
        char[] p = pin();
        CardAuthResult r = flow.authenticate(Operation.CARD_AUTH, p);
        for (char c : p) assertEquals('\0', c, "PIN phải bị xóa");
        assertEquals(cardId, r.cardId());
        assertEquals(keyId, r.keyId());
        assertEquals(reg.residentId(), r.residentId());
        assertEquals(reg.cardNumber(), r.cardNumber());
        assertEquals("CARD_AUTHENTICATED", r.resultName());
        assertTrue(r.isValidNow());
        assertEquals(1, count("SELECT count(*) FROM card_challenge WHERE card_id = ? AND used_at IS NOT NULL AND result='CARD_AUTHENTICATED'", cardId));
        assertEquals(1, count("SELECT count(*) FROM signature_record WHERE card_id = ? AND verify_status='VERIFIED' AND operation='CARD_AUTH'", cardId));
        assertEquals(0, count("SELECT count(*) FROM audit_log WHERE details::text LIKE '%123456%'"));
        // PIN đã bị reset trên thẻ sau luồng (không để phiên PIN mở)
        fails(ErrorCode.INVALID_STATE, () -> card.signChallenge(new byte[]{1, 1, 0}));
    }

    @Test
    void wrongPinStopsBeforeSigningAndCountsDownOnCard() {
        AppException e = assertThrows(AppException.class, () -> flow.authenticate(Operation.CARD_AUTH, "000000".toCharArray()));
        assertEquals(ErrorCode.PIN_INVALID, e.code());
        assertEquals(2, e.retriesLeft());
        assertEquals(0, count("SELECT count(*) FROM card_challenge WHERE card_id = ?", cardId), "không phát challenge khi PIN sai");
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='CARD_PIN_FAILED' AND outcome='DENIED' AND entity_id = ?", cardId.toString()));
        assertEquals(2, card.getCardInfo().pinTriesLeft());
        // đúng PIN vẫn xác thực, bộ đếm thẻ về lại 3
        assertNotNull(flow.authenticate(Operation.CARD_AUTH, pin()));
        assertEquals(3, card.getCardInfo().pinTriesLeft());
    }

    @Test
    void pinBlockedAfterThreeFailures() {
        for (int i = 0; i < 2; i++) fails(ErrorCode.PIN_INVALID, () -> flow.authenticate(Operation.CARD_AUTH, "000000".toCharArray()));
        fails(ErrorCode.PIN_BLOCKED, () -> flow.authenticate(Operation.CARD_AUTH, "000000".toCharArray()));
        fails(ErrorCode.PIN_BLOCKED, () -> flow.authenticate(Operation.CARD_AUTH, pin()));   // ngay cả PIN đúng cũng không gửi
        assertEquals(0, count("SELECT count(*) FROM card_challenge WHERE card_id = ?", cardId));
    }

    @Test
    void serverSideBlockedOrRevokedStopsBeforePinIsSent() {
        exec("UPDATE resident_card SET status='BLOCKED' WHERE card_id = ?", cardId);
        fails(ErrorCode.CARD_BLOCKED, () -> flow.authenticate(Operation.CARD_AUTH, pin()));
        assertEquals(3, card.getCardInfo().pinTriesLeft(), "không được gửi PIN tới thẻ bị khóa trên server");
        exec("UPDATE resident_card SET status='REVOKED' WHERE card_id = ?", cardId);
        fails(ErrorCode.CARD_REVOKED, () -> flow.authenticate(Operation.CARD_AUTH, pin()));
        fails(ErrorCode.CARD_REVOKED, () -> flow.presenceCheck());
        assertEquals(3, card.getCardInfo().pinTriesLeft());
    }

    @Test
    void cardNotRegisteredInDatabase() {
        exec("DELETE FROM card_key WHERE card_id = ?", cardId);
        exec("DELETE FROM resident_card WHERE card_id = ?", cardId);
        fails(ErrorCode.NOT_FOUND, () -> flow.authenticate(Operation.CARD_AUTH, pin()));
    }

    @Test
    void keyOnCardDifferentFromRegisteredKeyIsMismatch() {
        exec("UPDATE card_key SET key_id = gen_random_uuid() WHERE key_id = ?", keyId);
        fails(ErrorCode.CARD_MISMATCH, () -> flow.authenticate(Operation.CARD_AUTH, pin()));
    }

    @Test
    void chipStatesAreChecked() {
        card.setCardState(Apdu.STATE_BLOCKED, PUK.clone());
        fails(ErrorCode.CARD_BLOCKED, () -> flow.authenticate(Operation.CARD_AUTH, pin()));
        sim.insertBlankCard();
        fails(ErrorCode.CARD_ERROR, () -> flow.authenticate(Operation.CARD_AUTH, pin()));
        sim.removeCard();
        fails(ErrorCode.CARD_NOT_PRESENT, () -> flow.authenticate(Operation.CARD_AUTH, pin()));
    }

    @Test
    void presenceCheckDoesNotClaimHolderAuthentication() {
        CardAuthResult r = flow.presenceCheck();
        assertEquals(Operation.CARD_PRESENCE, r.operation());
        assertEquals("CARD_PRESENCE_CHECK", r.resultName());
        assertFalse(r.holderAuthenticated());
        assertEquals(0, count("SELECT count(*) FROM card_challenge WHERE card_id = ?", cardId));
        assertEquals(3, card.getCardInfo().pinTriesLeft());
        fails(ErrorCode.VALIDATION_ERROR, () -> flow.authenticate(Operation.CARD_PRESENCE, pin()));
    }

    @Test
    void signTransactionProducesVerifiedStoredSignature() {
        UUID tx = UUID.randomUUID();
        CanonicalPayload biz = new CanonicalPayload().transactionId(tx).amountMinor(250_000).currency("VND")
                .merchantOrServiceId("HOBOI-01").reference("TX-20931");
        char[] p = pin();
        SignedPayment sp = flow.signTransaction(Operation.PAYMENT, biz, p);
        for (char c : p) assertEquals('\0', c);
        assertEquals(cardId, sp.cardId());
        assertEquals(keyId, sp.keyId());
        assertEquals(tx, sp.transactionId());
        assertEquals(Operation.PAYMENT, sp.operation());
        assertTrue(SignatureVerifier.verify(reg.spki(), sp.payload(), sp.signature()));
        CanonicalPayload parsed = CanonicalPayload.parse(sp.payload());
        assertEquals(250_000L, parsed.getAmountMinor());
        assertEquals("VND", parsed.getCurrency());
        assertEquals(tx, parsed.getTransactionId());
        assertEquals(1, count("SELECT count(*) FROM signature_record WHERE signature_id = ? AND verify_status='VERIFIED' AND transaction_id = ? AND payload = ?",
                sp.signatureId(), tx, sp.payload()));
        assertEquals("SIGNATURE_VERIFIED", scalarString("SELECT result FROM card_challenge WHERE card_id = ?", cardId));
    }

    @Test
    void signTransactionValidatesInputs() {
        UUID tx = UUID.randomUUID();
        CanonicalPayload noTx = new CanonicalPayload().amountMinor(1).currency("VND");
        fails(ErrorCode.VALIDATION_ERROR, () -> flow.signTransaction(Operation.PAYMENT, noTx, pin()));
        CanonicalPayload other = new CanonicalPayload().transactionId(tx).cardId(UUID.randomUUID()).amountMinor(1).currency("VND");
        fails(ErrorCode.CARD_MISMATCH, () -> flow.signTransaction(Operation.PAYMENT, other, pin()));
        fails(ErrorCode.VALIDATION_ERROR, () -> flow.signTransaction(Operation.CARD_AUTH, new CanonicalPayload().transactionId(tx), pin()));
        assertEquals(3, card.getCardInfo().pinTriesLeft(), "PIN không được gửi khi dữ liệu đầu vào sai");
        fails(ErrorCode.PIN_INVALID, () -> flow.signTransaction(Operation.PAYMENT,
                new CanonicalPayload().transactionId(tx).amountMinor(5).currency("VND"), "111111".toCharArray()));
        assertEquals(0, count("SELECT count(*) FROM signature_record WHERE card_id = ?", cardId));
    }

    @Test
    void requiresSessionAndPermission() {
        Session.end();
        fails(ErrorCode.AUTH_REQUIRED, () -> flow.authenticate(Operation.CARD_AUTH, pin()));
        fails(ErrorCode.AUTH_REQUIRED, () -> flow.presenceCheck());
    }
}
