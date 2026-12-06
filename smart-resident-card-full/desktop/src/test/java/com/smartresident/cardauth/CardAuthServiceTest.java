package com.smartresident.cardauth;

import com.smartresident.crypto.CanonicalPayload;
import com.smartresident.crypto.Operation;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Session;
import com.smartresident.testsupport.CardFixtures;
import com.smartresident.testsupport.CardFixtures.TestCard;
import com.smartresident.testsupport.PgTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static com.smartresident.testsupport.CardFixtures.count;
import static com.smartresident.testsupport.CardFixtures.exec;
import static com.smartresident.testsupport.CardFixtures.scalarString;
import static org.junit.jupiter.api.Assertions.*;

/** Kịch bản AT-07..AT-10 và FR-13, dùng cặp khóa EC sinh bằng JCA thay cho chip. */
@ExtendWith({PgTestSupport.class, PgTestSupport.ResetEach.class})
class CardAuthServiceTest {

    private final CardAuthService svc = new CardAuthService();
    private TestCard card;

    @BeforeEach
    void setUp() {
        PgTestSupport.loginAs("reception", "Demo@123");   // vai trò có CARD_VERIFY, không phải admin
        card = CardFixtures.activeCard();
    }

    // ---- tiện ích ------------------------------------------------------------------------------

    private byte[] authPayload(Challenge ch) {
        return new CanonicalPayload().operation(ch.operation()).cardId(ch.cardId()).keyId(ch.keyId())
                .challengeId(ch.challengeId()).nonce(ch.nonce()).timestampMillis(System.currentTimeMillis()).build();
    }

    private static AppException fails(ErrorCode code, Callable<?> c) {
        AppException e = assertThrows(AppException.class, () -> {
            try { c.call(); } catch (AppException ae) { throw ae; } catch (Exception x) { throw new RuntimeException(x); }
        });
        assertEquals(code, e.code(), e.getMessage());
        return e;
    }

    private String sigStatus(UUID challengeId) {
        return scalarString("SELECT string_agg(verify_status || ':' || coalesce(reject_reason,''), ',' ORDER BY created_at, signature_id) "
                + "FROM signature_record WHERE challenge_id = ?", challengeId);
    }

    private static byte[] sha256(byte[] b) {
        try { return MessageDigest.getInstance("SHA-256").digest(b); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    // ---- AT-07 ---------------------------------------------------------------------------------

    @Test
    void at07_validSignatureAuthenticatesAndConsumesChallenge() {
        Challenge ch = svc.issueChallenge(card.cardId(), Operation.CARD_AUTH);
        assertEquals(card.keyId(), ch.keyId());
        assertTrue(ch.nonce().length >= 16);
        byte[] payload = authPayload(ch);
        byte[] sig = CardFixtures.sign(card.keyPair(), payload);

        Instant before = Instant.now();
        CardAuthResult r = svc.verifyChallenge(ch.challengeId(), payload, sig);
        assertEquals(card.cardId(), r.cardId());
        assertEquals(card.residentId(), r.residentId());
        assertEquals(card.cardNumber(), r.cardNumber());
        assertEquals(card.keyId(), r.keyId());
        assertEquals(Operation.CARD_AUTH, r.operation());
        assertEquals("CARD_AUTHENTICATED", r.resultName());
        assertTrue(r.holderAuthenticated());
        assertFalse(r.authenticatedAt().isBefore(before.minusSeconds(1)));
        assertTrue(r.isValidNow());

        assertNotNull(scalarString("SELECT used_at FROM card_challenge WHERE challenge_id = ?", ch.challengeId()));
        assertEquals("CARD_AUTHENTICATED", scalarString("SELECT result FROM card_challenge WHERE challenge_id = ?", ch.challengeId()));
        assertEquals("VERIFIED:", sigStatus(ch.challengeId()));
        assertEquals(1, count("SELECT count(*) FROM signature_record WHERE challenge_id = ? AND payload_hash = ? AND payload = ? AND signature = ? "
                + "AND key_id = ? AND card_id = ? AND verified_by IS NOT NULL", ch.challengeId(), sha256(payload), payload, sig, card.keyId(), card.cardId()));
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='CARD_AUTHENTICATED' AND entity_id = ? AND outcome='SUCCESS' AND actor_username='reception'",
                card.cardNumber()));
    }

    @Test
    void validUntilFollowsConfiguration() {
        exec("UPDATE app_setting SET setting_value='60' WHERE setting_key='card.authenticated_ttl_seconds'");
        Challenge ch = svc.issueChallenge(card.cardId(), Operation.FACILITY_CHECKIN);
        byte[] p = authPayload(ch);
        CardAuthResult r = svc.verifyChallenge(ch.challengeId(), p, CardFixtures.sign(card.keyPair(), p));
        assertEquals(Operation.FACILITY_CHECKIN, r.operation());
        assertEquals(60, Duration.between(r.authenticatedAt(), r.validUntil()).getSeconds());
    }

    @Test
    void nonceIsRandomLongAndOnlyItsHashIsStored() {
        Set<String> seen = new HashSet<>();
        Challenge last = null;
        for (int i = 0; i < 20; i++) {
            last = svc.issueChallenge(card.cardId(), Operation.CARD_AUTH);
            assertTrue(last.nonce().length >= 16 && last.nonce().length <= 32);
            assertTrue(seen.add(java.util.HexFormat.of().formatHex(last.nonce())), "nonce trùng");
        }
        String stored = scalarString("SELECT encode(nonce_hash,'hex') FROM card_challenge WHERE challenge_id = ?", last.challengeId());
        assertEquals(java.util.HexFormat.of().formatHex(sha256(last.nonce())), stored);
        assertFalse(last.toString().contains(java.util.HexFormat.of().formatHex(last.nonce())));
        assertEquals(0, count("SELECT count(*) FROM card_challenge WHERE position(? in nonce_hash) > 0 AND length(nonce_hash) <> 32", last.nonce()));
    }

    @Test
    void ttlComesFromSettingAndChallengeIsBoundToCardKeyOperation() {
        exec("UPDATE app_setting SET setting_value='30' WHERE setting_key='card.challenge_ttl_seconds'");
        Challenge ch = svc.issueChallenge(card.cardId(), Operation.PARCEL_HANDOVER);
        assertEquals(30, Duration.between(ch.createdAt(), ch.expiresAt()).getSeconds());
        assertEquals("PARCEL_HANDOVER", scalarString("SELECT operation FROM card_challenge WHERE challenge_id = ?", ch.challengeId()));
        assertEquals(card.keyId().toString(), scalarString("SELECT key_id FROM card_challenge WHERE challenge_id = ?", ch.challengeId()));
        assertEquals(card.cardId().toString(), scalarString("SELECT card_id FROM card_challenge WHERE challenge_id = ?", ch.challengeId()));
    }

    // ---- AT-08 ---------------------------------------------------------------------------------

    @Test
    void at08_replayIsRejected() {
        Challenge ch = svc.issueChallenge(card.cardId(), Operation.CARD_AUTH);
        byte[] p = authPayload(ch);
        byte[] sig = CardFixtures.sign(card.keyPair(), p);
        svc.verifyChallenge(ch.challengeId(), p, sig);
        fails(ErrorCode.REPLAY_DETECTED, () -> svc.verifyChallenge(ch.challengeId(), p, sig));
        assertEquals("VERIFIED:,REJECTED:REPLAY_DETECTED", sigStatus(ch.challengeId()));
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='CARD_AUTH_REJECTED' AND outcome='DENIED' AND details->>'reason'='REPLAY_DETECTED'"));
        assertEquals(1, count("SELECT count(*) FROM card_challenge WHERE challenge_id = ? AND used_at IS NOT NULL", ch.challengeId()));
    }

    @Test
    void concurrentVerificationOfSameChallengeSucceedsOnce() throws Exception {
        Challenge ch = svc.issueChallenge(card.cardId(), Operation.CARD_AUTH);
        byte[] p = authPayload(ch);
        byte[] sig = CardFixtures.sign(card.keyPair(), p);
        Session s = Session.current();
        ExecutorService ex = Executors.newFixedThreadPool(4);
        try {
            java.util.List<Future<String>> fs = new java.util.ArrayList<>();
            for (int i = 0; i < 4; i++) {
                fs.add(ex.submit(() -> {
                    try { svc.verifyChallenge(ch.challengeId(), p, sig); return "OK"; }
                    catch (AppException e) { return e.code().name(); }
                }));
            }
            int ok = 0, replay = 0;
            for (Future<String> f : fs) {
                String r = f.get();
                if (r.equals("OK")) ok++; else if (r.equals("REPLAY_DETECTED")) replay++;
            }
            assertEquals(1, ok);
            assertEquals(3, replay);
            assertNotNull(s);
        } finally {
            ex.shutdownNow();
        }
        assertEquals(1, count("SELECT count(*) FROM signature_record WHERE challenge_id = ? AND verify_status='VERIFIED'", ch.challengeId()));
    }

    @Test
    void cancelledChallengeCannotBeUsed() {
        Challenge ch = svc.issueChallenge(card.cardId(), Operation.CARD_AUTH);
        svc.cancelChallenge(ch.challengeId());
        byte[] p = authPayload(ch);
        fails(ErrorCode.REPLAY_DETECTED, () -> svc.verifyChallenge(ch.challengeId(), p, CardFixtures.sign(card.keyPair(), p)));
    }

    // ---- hết hạn -------------------------------------------------------------------------------

    @Test
    void expiredChallengeIsRejected() {
        Challenge ch = svc.issueChallenge(card.cardId(), Operation.CARD_AUTH);
        exec("UPDATE card_challenge SET created_at = now() - interval '2 minutes', expires_at = now() - interval '1 second' WHERE challenge_id = ?", ch.challengeId());
        byte[] p = authPayload(ch);
        fails(ErrorCode.CHALLENGE_EXPIRED, () -> svc.verifyChallenge(ch.challengeId(), p, CardFixtures.sign(card.keyPair(), p)));
        assertEquals("REJECTED:CHALLENGE_EXPIRED", sigStatus(ch.challengeId()));
        assertEquals("EXPIRED", scalarString("SELECT result FROM card_challenge WHERE challenge_id = ?", ch.challengeId()));
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='CARD_AUTH_REJECTED' AND details->>'reason'='CHALLENGE_EXPIRED'"));
    }

    // ---- AT-09: chữ ký sai / sửa payload ---------------------------------------------------------

    @Test
    void at09_signatureByAnotherKeyIsRejectedAndBurnsChallenge() {
        Challenge ch = svc.issueChallenge(card.cardId(), Operation.CARD_AUTH);
        byte[] p = authPayload(ch);
        byte[] forged = CardFixtures.sign(CardFixtures.newKeyPair(), p);
        fails(ErrorCode.SIGNATURE_INVALID, () -> svc.verifyChallenge(ch.challengeId(), p, forged));
        assertEquals("REJECTED:SIGNATURE_INVALID", sigStatus(ch.challengeId()));
        assertNotNull(scalarString("SELECT used_at FROM card_challenge WHERE challenge_id = ?", ch.challengeId()));
        // chữ ký đúng gửi sau đó cũng không dùng lại được challenge đã bị đốt
        fails(ErrorCode.REPLAY_DETECTED, () -> svc.verifyChallenge(ch.challengeId(), p, CardFixtures.sign(card.keyPair(), p)));
    }

    @Test
    void at09_tamperedPayloadAfterSigningIsRejected() {
        Challenge ch = svc.issueChallenge(card.cardId(), Operation.CARD_AUTH);
        byte[] p = authPayload(ch);
        byte[] sig = CardFixtures.sign(card.keyPair(), p);
        byte[] tampered = p.clone();
        tampered[tampered.length - 1] ^= 0x01;           // đổi 1 bit trong timestamp
        fails(ErrorCode.SIGNATURE_INVALID, () -> svc.verifyChallenge(ch.challengeId(), tampered, sig));
        assertEquals(0, count("SELECT count(*) FROM signature_record WHERE verify_status='VERIFIED' AND challenge_id = ?", ch.challengeId()));
        assertEquals("REJECTED:SIGNATURE_INVALID", sigStatus(ch.challengeId()));
    }

    @Test
    void garbagePayloadAndSignatureAreRejectedWithoutLeaks() {
        Challenge ch = svc.issueChallenge(card.cardId(), Operation.CARD_AUTH);
        AppException e = fails(ErrorCode.SIGNATURE_INVALID, () -> svc.verifyChallenge(ch.challengeId(), new byte[]{1, 2, 3}, new byte[]{9, 9, 9}));
        assertFalse(e.getMessage().toLowerCase().contains("exception"));
        assertEquals("REJECTED:PAYLOAD_MALFORMED", sigStatus(ch.challengeId()));
    }

    @Test
    void payloadMustMatchChallengeContext() {
        Challenge a = svc.issueChallenge(card.cardId(), Operation.CARD_AUTH);
        Challenge b = svc.issueChallenge(card.cardId(), Operation.CARD_AUTH);
        // payload+chữ ký (hợp lệ) của challenge A nộp cho challenge B
        byte[] pa = authPayload(a);
        fails(ErrorCode.SIGNATURE_INVALID, () -> svc.verifyChallenge(b.challengeId(), pa, CardFixtures.sign(card.keyPair(), pa)));
        // đúng challenge nhưng sai operation (ký cho PAYMENT, challenge là CARD_AUTH)
        Challenge c = svc.issueChallenge(card.cardId(), Operation.CARD_AUTH);
        byte[] wrongOp = new CanonicalPayload().operation(Operation.PAYMENT).cardId(card.cardId()).keyId(c.keyId())
                .challengeId(c.challengeId()).nonce(c.nonce()).timestampMillis(1L).build();
        fails(ErrorCode.SIGNATURE_INVALID, () -> svc.verifyChallenge(c.challengeId(), wrongOp, CardFixtures.sign(card.keyPair(), wrongOp)));
        assertEquals("REJECTED:PAYLOAD_MISMATCH", sigStatus(c.challengeId()));
        // sai nonce
        Challenge d = svc.issueChallenge(card.cardId(), Operation.CARD_AUTH);
        byte[] wrongNonce = new CanonicalPayload().operation(Operation.CARD_AUTH).cardId(card.cardId()).keyId(d.keyId())
                .challengeId(d.challengeId()).nonce(new byte[32]).timestampMillis(1L).build();
        fails(ErrorCode.SIGNATURE_INVALID, () -> svc.verifyChallenge(d.challengeId(), wrongNonce, CardFixtures.sign(card.keyPair(), wrongNonce)));
        // sai card_id
        Challenge e = svc.issueChallenge(card.cardId(), Operation.CARD_AUTH);
        byte[] wrongCard = new CanonicalPayload().operation(Operation.CARD_AUTH).cardId(UUID.randomUUID()).keyId(e.keyId())
                .challengeId(e.challengeId()).nonce(e.nonce()).timestampMillis(1L).build();
        fails(ErrorCode.SIGNATURE_INVALID, () -> svc.verifyChallenge(e.challengeId(), wrongCard, CardFixtures.sign(card.keyPair(), wrongCard)));
    }

    @Test
    void unknownChallengeIsNotFound() {
        byte[] p = new CanonicalPayload().operation(Operation.CARD_AUTH).build();
        fails(ErrorCode.NOT_FOUND, () -> svc.verifyChallenge(UUID.randomUUID(), p, new byte[]{0x30, 6, 2, 1, 1, 2, 1, 1}));
        fails(ErrorCode.VALIDATION_ERROR, () -> svc.verifyChallenge(null, p, p));
    }

    // ---- AT-10: thẻ khóa / thu hồi / key thu hồi -------------------------------------------------

    @Test
    void at10_blockedCardCannotGetChallenge() {
        exec("UPDATE resident_card SET status='BLOCKED' WHERE card_id = ?", card.cardId());
        fails(ErrorCode.CARD_BLOCKED, () -> svc.issueChallenge(card.cardId(), Operation.CARD_AUTH));
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='CHALLENGE_DENIED' AND outcome='DENIED' AND entity_id = ?", card.cardNumber()));
        assertEquals(0, count("SELECT count(*) FROM card_challenge WHERE card_id = ?", card.cardId()));
    }

    @Test
    void at10_revokedCardCannotGetChallenge() {
        exec("UPDATE resident_card SET status='REVOKED' WHERE card_id = ?", card.cardId());
        fails(ErrorCode.CARD_REVOKED, () -> svc.issueChallenge(card.cardId(), Operation.CARD_AUTH));
    }

    @Test
    void at10_cardBlockedAfterChallengeIssuedIsRejectedOnVerify() {
        Challenge ch = svc.issueChallenge(card.cardId(), Operation.CARD_AUTH);
        byte[] p = authPayload(ch);
        byte[] sig = CardFixtures.sign(card.keyPair(), p);
        exec("UPDATE resident_card SET status='BLOCKED' WHERE card_id = ?", card.cardId());
        fails(ErrorCode.CARD_BLOCKED, () -> svc.verifyChallenge(ch.challengeId(), p, sig));
        assertEquals("REJECTED:CARD_BLOCKED", sigStatus(ch.challengeId()));
        exec("UPDATE resident_card SET status='REVOKED' WHERE card_id = ?", card.cardId());
        Challenge ch2 = TestHelpers.issueDirect(card);
        byte[] p2 = authPayload(ch2);
        fails(ErrorCode.CARD_REVOKED, () -> svc.verifyChallenge(ch2.challengeId(), p2, CardFixtures.sign(card.keyPair(), p2)));
    }

    @Test
    void nonActiveCardStatesAreRejected() {
        TestCard pending = CardFixtures.createCard("PENDING", "ACTIVE");
        fails(ErrorCode.INVALID_STATE, () -> svc.issueChallenge(pending.cardId(), Operation.CARD_AUTH));
        fails(ErrorCode.NOT_FOUND, () -> svc.issueChallenge(UUID.randomUUID(), Operation.CARD_AUTH));
    }

    @Test
    void revokedKeyIsRejected() {
        Challenge ch = svc.issueChallenge(card.cardId(), Operation.CARD_AUTH);
        byte[] p = authPayload(ch);
        byte[] sig = CardFixtures.sign(card.keyPair(), p);
        exec("UPDATE card_key SET status='REVOKED', revoked_at = now() WHERE key_id = ?", card.keyId());
        fails(ErrorCode.CARD_REVOKED, () -> svc.verifyChallenge(ch.challengeId(), p, sig));
        assertEquals("REJECTED:KEY_REVOKED", sigStatus(ch.challengeId()));
        // thẻ ACTIVE nhưng không còn key ACTIVE -> không phát challenge
        fails(ErrorCode.INVALID_STATE, () -> svc.issueChallenge(card.cardId(), Operation.CARD_AUTH));
    }

    @Test
    void expectedKeyMismatchIsCardMismatch() {
        fails(ErrorCode.CARD_MISMATCH, () -> svc.issueChallenge(card.cardId(), Operation.CARD_AUTH, UUID.randomUUID()));
        assertNotNull(svc.issueChallenge(card.cardId(), Operation.CARD_AUTH, card.keyId()));
        assertDoesNotThrow(() -> svc.ensureCardUsable(card.cardId(), card.keyId()));
    }

    @Test
    void authenticationRequired() {
        Session.end();
        fails(ErrorCode.AUTH_REQUIRED, () -> svc.issueChallenge(card.cardId(), Operation.CARD_AUTH));
        fails(ErrorCode.AUTH_REQUIRED, () -> svc.verifyChallenge(UUID.randomUUID(), new byte[1], new byte[1]));
        fails(ErrorCode.AUTH_REQUIRED, () -> svc.verifyTransactionSignature(card.cardId(), new byte[1], new byte[1], UUID.randomUUID()));
    }

    // ---- presence ------------------------------------------------------------------------------

    @Test
    void presenceCheckIsNotHolderAuthentication() {
        CardAuthResult r = svc.recordPresence(card.cardId(), card.keyId());
        assertEquals(Operation.CARD_PRESENCE, r.operation());
        assertEquals("CARD_PRESENCE_CHECK", r.resultName());
        assertFalse(r.holderAuthenticated());
        assertEquals(card.cardNumber(), r.cardNumber());
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='CARD_PRESENCE_CHECK' AND entity_id = ?", card.cardNumber()));
        assertEquals(0, count("SELECT count(*) FROM audit_log WHERE action='CARD_AUTHENTICATED'"));
        exec("UPDATE resident_card SET status='BLOCKED' WHERE card_id = ?", card.cardId());
        fails(ErrorCode.CARD_BLOCKED, () -> svc.recordPresence(card.cardId(), card.keyId()));
    }

    // ---- FR-13: chữ ký giao dịch -----------------------------------------------------------------

    private CanonicalPayload business(UUID tx, long amount) {
        return new CanonicalPayload().transactionId(tx).amountMinor(amount).currency("VND")
                .merchantOrServiceId("CAFE-01").reference("TX-20931");
    }

    private byte[] txPayload(Challenge ch, CanonicalPayload biz) {
        return biz.operation(Operation.PAYMENT).cardId(ch.cardId()).keyId(ch.keyId()).challengeId(ch.challengeId())
                .nonce(ch.nonce()).timestampMillis(System.currentTimeMillis()).build();
    }

    @Test
    void transactionSignatureVerifiedAndStored() {
        UUID tx = UUID.randomUUID();
        Challenge ch = svc.issueChallenge(card.cardId(), Operation.PAYMENT);
        CanonicalPayload biz = business(tx, 150_000);
        byte[] p = txPayload(ch, biz);
        byte[] sig = CardFixtures.sign(card.keyPair(), p);
        SignatureResult r = svc.verifyTransactionSignature(card.cardId(), p, sig, tx, business(tx, 150_000).operation(Operation.PAYMENT));
        assertTrue(r.verified());
        assertEquals(tx, r.transactionId());
        assertEquals(card.keyId(), r.keyId());
        assertArrayEquals(sha256(p), r.payloadHash());
        assertEquals(1, count("SELECT count(*) FROM signature_record WHERE signature_id = ? AND transaction_id = ? AND verify_status='VERIFIED' "
                + "AND payload_hash = ? AND payload = ? AND operation='PAYMENT'", r.signatureId(), tx, sha256(p), p));
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='TRANSACTION_SIGNATURE_VERIFIED'"));
        // dùng lại -> replay
        fails(ErrorCode.REPLAY_DETECTED, () -> svc.verifyTransactionSignature(card.cardId(), p, sig, tx));
    }

    @Test
    void at09_amountChangedAfterSigningIsRejected() {
        UUID tx = UUID.randomUUID();
        Challenge ch = svc.issueChallenge(card.cardId(), Operation.PAYMENT);
        byte[] signed = txPayload(ch, business(tx, 150_000));
        byte[] sig = CardFixtures.sign(card.keyPair(), signed);
        // kẻ tấn công/lỗi: số tiền trong payload bị đổi nhưng giữ chữ ký cũ
        byte[] altered = CanonicalPayload.parse(signed).amountMinor(900_000).build();
        fails(ErrorCode.SIGNATURE_INVALID, () -> svc.verifyTransactionSignature(card.cardId(), altered, sig, tx));
        assertEquals(0, count("SELECT count(*) FROM signature_record WHERE transaction_id = ? AND verify_status='VERIFIED'", tx));
        assertEquals(1, count("SELECT count(*) FROM signature_record WHERE transaction_id = ? AND verify_status='REJECTED'", tx));
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='TRANSACTION_SIGNATURE_REJECTED'"));
    }

    @Test
    void signedDataMustEqualLedgerData() {
        UUID tx = UUID.randomUUID();
        Challenge ch = svc.issueChallenge(card.cardId(), Operation.PAYMENT);
        byte[] p = txPayload(ch, business(tx, 150_000));
        byte[] sig = CardFixtures.sign(card.keyPair(), p);   // ký đúng, nhưng sổ ghi 900.000
        fails(ErrorCode.SIGNATURE_INVALID, () -> svc.verifyTransactionSignature(card.cardId(), p, sig, tx,
                business(tx, 900_000).operation(Operation.PAYMENT)));
        assertEquals(0, count("SELECT count(*) FROM signature_record WHERE transaction_id = ? AND verify_status='VERIFIED'", tx));
    }

    @Test
    void transactionIdAndCardMustMatchPayload() {
        UUID tx = UUID.randomUUID();
        Challenge ch = svc.issueChallenge(card.cardId(), Operation.PAYMENT);
        byte[] p = txPayload(ch, business(tx, 1_000));
        byte[] sig = CardFixtures.sign(card.keyPair(), p);
        fails(ErrorCode.SIGNATURE_INVALID, () -> svc.verifyTransactionSignature(card.cardId(), p, sig, UUID.randomUUID()));
        TestCard other = CardFixtures.activeCard();
        Challenge ch2 = svc.issueChallenge(card.cardId(), Operation.PAYMENT);
        byte[] p2 = txPayload(ch2, business(tx, 1_000));
        fails(ErrorCode.CARD_MISMATCH, () -> svc.verifyTransactionSignature(other.cardId(), p2, CardFixtures.sign(card.keyPair(), p2), tx));
        fails(ErrorCode.NOT_FOUND, () -> svc.verifyTransactionSignature(UUID.randomUUID(), p2, sig, tx));
    }

    @Test
    void transactionPayloadWithoutChallengeIsRejected() {
        UUID tx = UUID.randomUUID();
        byte[] p = business(tx, 1_000).operation(Operation.PAYMENT).cardId(card.cardId()).keyId(card.keyId())
                .timestampMillis(1L).build();
        fails(ErrorCode.SIGNATURE_INVALID, () -> svc.verifyTransactionSignature(card.cardId(), p, CardFixtures.sign(card.keyPair(), p), tx));
        assertEquals(1, count("SELECT count(*) FROM signature_record WHERE transaction_id = ? AND verify_status='REJECTED'", tx));
    }

    @Test
    void businessDataCannotChangeAfterTransactionWasSigned() {
        UUID tx = UUID.randomUUID();
        Challenge c1 = svc.issueChallenge(card.cardId(), Operation.PAYMENT);
        byte[] p1 = txPayload(c1, business(tx, 100_000));
        svc.verifyTransactionSignature(card.cardId(), p1, CardFixtures.sign(card.keyPair(), p1), tx);
        // lần ký sau cho CÙNG transaction_id nhưng số tiền khác (hợp lệ về mật mã) -> từ chối
        Challenge c2 = svc.issueChallenge(card.cardId(), Operation.PAYMENT);
        byte[] p2 = txPayload(c2, business(tx, 200_000));
        fails(ErrorCode.SIGNATURE_INVALID, () -> svc.verifyTransactionSignature(card.cardId(), p2, CardFixtures.sign(card.keyPair(), p2), tx));
        assertEquals("REJECTED:PAYLOAD_CHANGED", sigStatus(c2.challengeId()));
        // ký lại đúng nội dung cũ (ví dụ thử lại sau lỗi mạng) thì được
        Challenge c3 = svc.issueChallenge(card.cardId(), Operation.PAYMENT);
        byte[] p3 = txPayload(c3, business(tx, 100_000));
        assertTrue(svc.verifyTransactionSignature(card.cardId(), p3, CardFixtures.sign(card.keyPair(), p3), tx).verified());
    }

    @Test
    void blockedCardCannotSignTransactions() {
        UUID tx = UUID.randomUUID();
        Challenge ch = svc.issueChallenge(card.cardId(), Operation.PAYMENT);
        byte[] p = txPayload(ch, business(tx, 1_000));
        byte[] sig = CardFixtures.sign(card.keyPair(), p);
        exec("UPDATE resident_card SET status='REVOKED' WHERE card_id = ?", card.cardId());
        fails(ErrorCode.CARD_REVOKED, () -> svc.verifyTransactionSignature(card.cardId(), p, sig, tx));
        assertEquals(0, count("SELECT count(*) FROM signature_record WHERE transaction_id = ? AND verify_status='VERIFIED'", tx));
        assertTrue(Arrays.equals(p, p));
    }

    /** Phát challenge bỏ qua kiểm tra trạng thái thẻ (thẻ đã BLOCKED/REVOKED) để thử đường verify. */
    private static final class TestHelpers {
        static Challenge issueDirect(TestCard c) {
            byte[] nonce = new byte[32];
            new java.security.SecureRandom().nextBytes(nonce);
            UUID id = UUID.randomUUID();
            exec("INSERT INTO card_challenge(challenge_id, card_id, key_id, nonce_hash, operation, expires_at) "
                    + "VALUES (?,?,?,?,'CARD_AUTH', now() + interval '1 minute')", id, c.cardId(), c.keyId(), sha256(nonce));
            return new Challenge(id, c.cardId(), c.keyId(), Operation.CARD_AUTH, nonce, Instant.now(), Instant.now().plusSeconds(60));
        }
    }
}
