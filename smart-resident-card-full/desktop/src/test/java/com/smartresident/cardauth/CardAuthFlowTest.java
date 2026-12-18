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
import com.smartresident.testsupport.CardTestSupport;
import com.smartresident.testsupport.PgTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static com.smartresident.testsupport.CardFixtures.count;
import static com.smartresident.testsupport.CardFixtures.exec;
import static com.smartresident.testsupport.CardFixtures.scalarString;
import static org.junit.jupiter.api.Assertions.*;

/**
 * CardAuthFlow chạy với thẻ ảo (SimulatedCardTransport) + PostgreSQL nhúng. Khóa riêng RSA trên thẻ chỉ mở được sau PIN: xác thực THẺ
 * (CARD_AUTH) = PIN -> challenge -> SIGN_CHALLENGE (RSA-PSS) -> verify; xác thực CHỦ THẺ = PIN -> challenge -> SIGN_TRANSACTION -> verify.
 * kdfIter test = 1000.
 */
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
        CardTestSupport.personalizeWithPinChanged(card, cardId, keyId, pin(), PUK.clone());   // cư dân đã đổi PIN mặc định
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
        CardAuthResult r = flow.authenticate(Operation.FACILITY_CHECKIN, p);
        for (char c : p) assertEquals('\0', c, "PIN phải bị xóa");
        assertEquals(cardId, r.cardId());
        assertEquals(keyId, r.keyId());
        assertEquals(reg.residentId(), r.residentId());
        assertEquals(reg.cardNumber(), r.cardNumber());
        assertEquals("CARD_AUTHENTICATED", r.resultName());
        assertTrue(r.isValidNow());
        assertEquals(1, count("SELECT count(*) FROM card_challenge WHERE card_id = ? AND used_at IS NOT NULL AND result='CARD_AUTHENTICATED'", cardId));
        assertEquals(1, count("SELECT count(*) FROM signature_record WHERE card_id = ? AND verify_status='VERIFIED' AND operation='FACILITY_CHECKIN'", cardId));
        assertEquals(0, count("SELECT count(*) FROM audit_log WHERE details::text LIKE '%123456%'"));
        // PIN đã bị reset trên thẻ sau luồng (không để phiên PIN mở)
        fails(ErrorCode.INVALID_STATE, () -> card.signTransaction(new byte[]{1, 1, 2, 0, 3}));
    }

    @Test
    void authenticateCardSendsPinFirstThenSignsAndWipesPin() {
        List<String> trace = new ArrayList<>();
        card.setTrace(trace::add);
        char[] p = pin();
        CardAuthResult r = flow.authenticateCard(p);
        for (char c : p) assertEquals('\0', c, "PIN phải bị xóa");
        assertEquals(cardId, r.cardId());
        assertEquals(keyId, r.keyId());
        assertEquals(Operation.CARD_AUTH, r.operation());
        assertEquals("CARD_AUTHENTICATED", r.resultName());
        assertTrue(r.isValidNow());
        assertEquals(1, count("SELECT count(*) FROM signature_record WHERE card_id = ? AND verify_status='VERIFIED' AND operation='CARD_AUTH'", cardId));
        int iPin = indexOf(trace, "VERIFY_PIN"), iSign = indexOf(trace, "SIGN_CHALLENGE");
        assertTrue(iPin >= 0 && iSign > iPin, "PIN phải đi trước SIGN_CHALLENGE: " + trace);
        assertEquals(3, card.getCardInfo().pinTriesLeft());
        // phiên PIN bị hủy sau xác thực thẻ
        fails(ErrorCode.INVALID_STATE, () -> card.signChallenge(new byte[]{1, 1, 2, 0, 1}));
        assertEquals(0, count("SELECT count(*) FROM audit_log WHERE details::text LIKE '%123456%'"));
    }

    private static int indexOf(List<String> trace, String what) {
        for (int i = 0; i < trace.size(); i++) if (trace.get(i).contains(what)) return i;
        return -1;
    }

    @Test
    void cardAuthWithoutPinOnChipIsRefused_signChallengeNeedsVerifiedPin() {
        // ở mức APDU: không PIN -> thẻ từ chối ký (khóa riêng chưa giải mã)
        fails(ErrorCode.INVALID_STATE, () -> card.signChallenge(new byte[]{1, 1, 2, 0, 1}));
        assertEquals(0, count("SELECT count(*) FROM card_challenge WHERE card_id = ?", cardId));
    }

    @Test
    void verifyPinThenCardAuthKeepsPinSessionOpenForDataAccess() {
        CardAuthResult r = flow.verifyPinThenCardAuth(pin());
        assertEquals("CARD_AUTHENTICATED", r.resultName());
        assertNotNull(card.signTransaction(new byte[]{1, 1, 2, 0, 3}), "phiên PIN còn mở cho người gọi đọc/ghi dữ liệu");
        card.resetSession();
        assertEquals("CARD_AUTHENTICATED", CardAuthFlow.verifyPinThenCardAuth(card, pin()).resultName());
    }

    @Test
    void authenticateCardWrongPinIsInvalidAndIssuesNoChallenge() {
        char[] wrong = "000000".toCharArray();
        AppException e = assertThrows(AppException.class, () -> flow.authenticateCard(wrong));
        assertEquals(ErrorCode.PIN_INVALID, e.code());
        assertEquals(2, e.retriesLeft());
        for (char c : wrong) assertEquals('\0', c, "PIN sai vẫn phải bị xóa");
        assertEquals(0, count("SELECT count(*) FROM card_challenge WHERE card_id = ?", cardId), "PIN sai: không phát challenge");
        assertEquals(0, count("SELECT count(*) FROM signature_record WHERE card_id = ?", cardId));
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='CARD_PIN_FAILED' AND outcome='DENIED' AND entity_id = ?", cardId.toString()));
        assertEquals(2, card.getCardInfo().pinTriesLeft());
        assertEquals("CARD_AUTHENTICATED", flow.authenticateCard(pin()).resultName());
        assertEquals(3, card.getCardInfo().pinTriesLeft());
    }

    @Test
    void authenticateCardNullPinIsRejected() {
        assertThrows(AppException.class, () -> flow.authenticateCard(null));
        assertEquals(0, count("SELECT count(*) FROM card_challenge WHERE card_id = ?", cardId));
    }

    @Test
    void authenticateOperationCardAuthDelegatesToPinThenRsa() {
        char[] wrong = "000000".toCharArray();
        fails(ErrorCode.PIN_INVALID, () -> flow.authenticate(Operation.CARD_AUTH, wrong));   // CARD_AUTH cũng cần PIN đúng
        for (char c : wrong) assertEquals('\0', c, "PIN vẫn phải bị xóa");
        assertEquals(2, card.getCardInfo().pinTriesLeft());
        CardAuthResult r = flow.authenticate(Operation.CARD_AUTH, pin());
        assertEquals("CARD_AUTHENTICATED", r.resultName());
        assertEquals(Operation.CARD_AUTH, r.operation());
    }

    @Test
    void rsaFailureAfterPinResetsSessionAndThrows() {
        // server từ chối chữ ký (DB: khóa đăng ký khác khóa trên thẻ) -> sau PIN đúng mà RSA hỏng thì phiên PIN phải bị hủy
        byte[] other = CardTestSupport.newRsa().getPublic().getEncoded();
        exec("UPDATE card_key SET public_key = ? WHERE card_id = ?", other, cardId);
        AppException e = assertThrows(AppException.class, () -> flow.verifyPinThenCardAuth(pin()));
        assertEquals(ErrorCode.SIGNATURE_INVALID, e.code(), e.getMessage());
        fails(ErrorCode.INVALID_STATE, () -> card.signTransaction(new byte[]{1, 1, 2, 0, 3}));   // phiên PIN đã bị reset: không đọc/ghi được gì
        assertEquals(3, card.getCardInfo().pinTriesLeft(), "PIN đúng nên bộ đếm đã về 3");
    }

    @Test
    void wrongPinStopsBeforeSigningAndCountsDownOnCard() {
        AppException e = assertThrows(AppException.class, () -> flow.authenticate(Operation.FACILITY_CHECKIN, "000000".toCharArray()));
        assertEquals(ErrorCode.PIN_INVALID, e.code());
        assertEquals(2, e.retriesLeft());
        assertEquals(0, count("SELECT count(*) FROM card_challenge WHERE card_id = ?", cardId), "không phát challenge khi PIN sai");
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='CARD_PIN_FAILED' AND outcome='DENIED' AND entity_id = ?", cardId.toString()));
        assertEquals(2, card.getCardInfo().pinTriesLeft());
        // đúng PIN vẫn xác thực, bộ đếm thẻ về lại 3
        assertNotNull(flow.authenticate(Operation.FACILITY_CHECKIN, pin()));
        assertEquals(3, card.getCardInfo().pinTriesLeft());
    }

    @Test
    void pinBlockedAfterThreeFailures() {
        for (int i = 0; i < 2; i++) fails(ErrorCode.PIN_INVALID, () -> flow.authenticate(Operation.PARCEL_HANDOVER, "000000".toCharArray()));
        fails(ErrorCode.PIN_BLOCKED, () -> flow.authenticate(Operation.PARCEL_HANDOVER, "000000".toCharArray()));
        fails(ErrorCode.PIN_BLOCKED, () -> flow.authenticate(Operation.PARCEL_HANDOVER, pin()));   // ngay cả PIN đúng cũng không gửi
        assertEquals(0, count("SELECT count(*) FROM card_challenge WHERE card_id = ?", cardId));
        // PIN bị khóa thì khóa riêng RSA cũng không mở được: xác thực thẻ cũng bị từ chối, không phát challenge
        fails(ErrorCode.PIN_BLOCKED, () -> flow.authenticateCard(pin()));
        assertEquals(0, count("SELECT count(*) FROM card_challenge WHERE card_id = ?", cardId));
    }

    @Test
    void holderAuthenticationRequiresPinChange_cardAuthAllowedWithDefaultPin() {
        // thẻ mới cấp: còn PIN mặc định (PIN_MUST_CHANGE)
        UUID c2 = UUID.randomUUID(), k2 = UUID.randomUUID();
        SimulatedCardTransport sim2 = new SimulatedCardTransport((Path) null);
        sim2.insertBlankCard();
        CardService card2 = new CardService(sim2);
        CardTestSupport.personalize(card2, c2, k2, pin(), PUK.clone());
        card2.setCardState(Apdu.STATE_ACTIVE, PUK.clone());
        CardFixtures.registerCard(c2, k2, card2.getPublicKey());
        CardAuthFlow f2 = new CardAuthFlow(card2);
        assertEquals("CARD_AUTHENTICATED", f2.authenticateCard(pin()).resultName(), "xác thực THẺ (PIN rồi RSA) không bị chặn bởi PIN mặc định");
        fails(ErrorCode.PIN_CHANGE_REQUIRED, () -> f2.authenticate(Operation.FACILITY_CHECKIN, pin()));
        fails(ErrorCode.PIN_CHANGE_REQUIRED, () -> f2.signTransaction(Operation.PAYMENT,
                new CanonicalPayload().transactionId(UUID.randomUUID()).amountMinor(1).currency("VND"), pin()));
        card2.verifyPin(pin());
        card2.changePin("654321".toCharArray());
        card2.resetSession();
        assertEquals("CARD_AUTHENTICATED", f2.authenticate(Operation.FACILITY_CHECKIN, "654321".toCharArray()).resultName());
    }

    @Test
    void cardAuthSignatureIsPssAndReplayIsRejected() {
        CardAuthService svc = new CardAuthService();
        Challenge ch = svc.issueChallenge(cardId, Operation.CARD_AUTH, keyId);
        byte[] payload = new CanonicalPayload().operation(Operation.CARD_AUTH).cardId(cardId).keyId(keyId)
                .challengeId(ch.challengeId()).nonce(ch.nonce()).timestampMillis(System.currentTimeMillis()).build();
        card.verifyPin(pin());   // khóa riêng RSA chỉ mở sau PIN
        byte[] sig = card.signChallenge(payload);
        assertTrue(CardTestSupport.pssVerify(reg.rawPoint(), payload, sig), "chữ ký thẻ là RSASSA-PSS");
        assertEquals("CARD_AUTHENTICATED", svc.verifyChallenge(ch.challengeId(), payload, sig).resultName());
        // phát lại đúng challenge + chữ ký cũ
        fails(ErrorCode.REPLAY_DETECTED, () -> svc.verifyChallenge(ch.challengeId(), payload, sig));
        // chữ ký của challenge khác cho challenge mới: sai payload/nonce -> bị từ chối
        Challenge ch2 = svc.issueChallenge(cardId, Operation.CARD_AUTH, keyId);
        fails(ErrorCode.SIGNATURE_INVALID, () -> svc.verifyChallenge(ch2.challengeId(), payload, sig));
    }

    @Test
    void serverSideBlockedOrRevokedStopsBeforePinIsSent() {
        exec("UPDATE resident_card SET status='BLOCKED' WHERE card_id = ?", cardId);
        fails(ErrorCode.CARD_BLOCKED, () -> flow.authenticate(Operation.FACILITY_CHECKIN, pin()));
        assertEquals(3, card.getCardInfo().pinTriesLeft(), "không được gửi PIN tới thẻ bị khóa trên server");
        fails(ErrorCode.CARD_BLOCKED, () -> flow.authenticateCard(pin()));
        exec("UPDATE resident_card SET status='REVOKED' WHERE card_id = ?", cardId);
        fails(ErrorCode.CARD_REVOKED, () -> flow.authenticate(Operation.FACILITY_CHECKIN, pin()));
        fails(ErrorCode.CARD_REVOKED, () -> flow.authenticateCard(pin()));
        fails(ErrorCode.CARD_REVOKED, () -> flow.verifyPinThenCardAuth(pin()));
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
