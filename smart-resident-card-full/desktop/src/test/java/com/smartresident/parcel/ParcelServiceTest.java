package com.smartresident.parcel;

import com.smartresident.card.Apdu;
import com.smartresident.card.CardService;
import com.smartresident.card.SimulatedCardTransport;
import com.smartresident.cardauth.CardAuthFlow;
import com.smartresident.cardauth.CardAuthResult;
import com.smartresident.cardauth.CardAuthService;
import com.smartresident.cardauth.Challenge;
import com.smartresident.cardauth.SignatureResult;
import com.smartresident.cardauth.SignedPayment;
import com.smartresident.crypto.CanonicalPayload;
import com.smartresident.crypto.Operation;
import com.smartresident.db.Page;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.parcel.model.*;
import com.smartresident.parcel.service.ParcelService;
import com.smartresident.security.Session;
import com.smartresident.testsupport.CardFixtures;
import com.smartresident.testsupport.CardFixtures.TestCard;
import com.smartresident.testsupport.PgTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.UUID;

import static com.smartresident.testsupport.CardFixtures.count;
import static com.smartresident.testsupport.CardFixtures.exec;
import static com.smartresident.testsupport.CardFixtures.scalarString;
import static org.junit.jupiter.api.Assertions.*;

/** FR-21, FR-22, AT-15, AT-16 (phần bưu phẩm). */
@ExtendWith({PgTestSupport.class, PgTestSupport.ResetEach.class})
class ParcelServiceTest {

    private final ParcelService svc = new ParcelService();
    private long mark;

    @BeforeEach
    void setUp() {
        PgTestSupport.loginAs("reception", "Demo@123");
        mark = count("SELECT coalesce(max(audit_id),0) FROM audit_log");
    }

    // ---------------------------------------------------------------- tiện ích

    static AppException fails(Runnable r, ErrorCode code) {
        AppException e = assertThrows(AppException.class, r::run);
        assertEquals(code, e.code(), e.getMessage());
        return e;
    }

    static UUID resident(String code) {
        return UUID.fromString(scalarString("SELECT resident_id FROM resident WHERE resident_code = ?", code));
    }

    private long audits(String where) {
        return count("SELECT count(*) FROM audit_log WHERE audit_id > " + mark + " AND " + where);
    }

    private ParcelRow receiveFor(UUID residentId, String tracking) {
        return svc.receive(new ParcelInput(tracking, "GHN", residentId, null, null, null, "test")).parcel();
    }

    /** CARD_AUTHENTICATED thật qua CardAuthService (khóa EC JCA thay chip). */
    static CardAuthResult authenticate(TestCard tc) {
        CardAuthService as = new CardAuthService();
        Challenge ch = as.issueChallenge(tc.cardId(), Operation.PARCEL_HANDOVER);
        byte[] payload = new CanonicalPayload().operation(Operation.PARCEL_HANDOVER).cardId(tc.cardId()).keyId(ch.keyId())
                .challengeId(ch.challengeId()).nonce(ch.nonce()).timestampMillis(System.currentTimeMillis()).build();
        return as.verifyChallenge(ch.challengeId(), payload, CardFixtures.sign(tc.keyPair(), payload));
    }

    /** Chữ ký bàn giao thật (SIGN_TRANSACTION) cho một bưu phẩm. */
    static SignedPayment sign(TestCard tc, ParcelRow p) {
        CardAuthService as = new CardAuthService();
        Challenge ch = as.issueChallenge(tc.cardId(), Operation.PARCEL_HANDOVER);
        CanonicalPayload cp = new CanonicalPayload().operation(Operation.PARCEL_HANDOVER).cardId(tc.cardId()).keyId(ch.keyId())
                .challengeId(ch.challengeId()).nonce(ch.nonce()).timestampMillis(System.currentTimeMillis())
                .transactionId(p.parcelId()).reference(p.parcelCode());
        byte[] bytes = cp.build();
        byte[] sig = CardFixtures.sign(tc.keyPair(), bytes);
        SignatureResult r = as.verifyTransactionSignature(tc.cardId(), bytes, sig, p.parcelId(), cp);
        return new SignedPayment(r.signatureId(), r.cardId(), r.keyId(), r.transactionId(), Operation.PARCEL_HANDOVER,
                bytes, r.payloadHash(), sig, r.verifiedAt());
    }

    private static String status(UUID parcelId) { return scalarString("SELECT status FROM parcel WHERE parcel_id = ?", parcelId); }

    private static long handovers(UUID parcelId, String result) {
        return count("SELECT count(*) FROM parcel_handover WHERE parcel_id = ? AND result = ?", parcelId, result);
    }

    // ---------------------------------------------------------------- FR-21

    @Test
    void receiveCreatesReceivedWithReceiverAndCode() {
        ReceiveResult r = svc.receive(new ParcelInput("  vn99000111 ", "GHN", resident("CD-0001"), null, null, null, "Hàng dễ vỡ"));
        ParcelRow p = r.parcel();
        assertEquals("RECEIVED", p.status());
        assertEquals("VN99000111", p.trackingCode());
        assertEquals("BP-0216", p.parcelCode());
        assertEquals("A-1205", p.apartmentCode(), "lấy căn hộ của cư dân");
        assertEquals("Trần Minh Anh", p.recipientName());
        assertEquals("Phạm Thị Mai", p.receivedByName());
        assertEquals(1, audits("action='PARCEL_RECEIVE' AND entity_id='BP-0216'"));
        assertFalse(r.hasWarnings());
    }

    @Test
    void receiveUnknownResidentNeedsReviewThenResolve() {
        ParcelRow p = svc.receive(new ParcelInput("JT12345678", "J&T", null, null, "Nhãn mờ", null, null)).parcel();
        assertEquals("NEEDS_REVIEW", p.status());
        assertNull(p.residentId());
        ParcelRow fixed = svc.resolveReview(p.parcelId(), resident("CD-0002"), null);
        assertEquals("RECEIVED", fixed.status());
        assertEquals("CD-0002", fixed.residentCode());
        fails(() -> svc.resolveReview(p.parcelId(), resident("CD-0002"), null), ErrorCode.INVALID_STATE);
    }

    @Test
    void receiveValidatesAndDuplicatePolicy() {
        fails(() -> svc.receive(new ParcelInput("  ", null, null, null, null, null, null)), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.receive(new ParcelInput("AB", null, null, null, null, null, null)), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.receive(new ParcelInput("OK-1234", null, null, null, null, LocalDateTime.now().plusDays(2), null)), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.receive(new ParcelInput("OK-1234", null, UUID.randomUUID(), null, null, null, null)), ErrorCode.NOT_FOUND);
        // trùng bưu phẩm còn RECEIVED (seed BP-0211) -> luôn từ chối
        fails(() -> svc.receive(new ParcelInput("vn88213490", "GHN", resident("CD-0001"), null, null, null, null)), ErrorCode.CONFLICT);
        // trùng bưu phẩm đã DELIVERED (BP-0209): WARN -> cảnh báo
        ReceiveResult r = svc.receive(new ParcelInput("VN88100245", "GHN", resident("CD-0003"), null, null, null, null));
        assertTrue(r.hasWarnings());
        // REJECT -> từ chối
        exec("UPDATE app_setting SET setting_value = 'REJECT' WHERE setting_key = 'parcel.duplicate_tracking_policy'");
        fails(() -> svc.receive(new ParcelInput("SPX55090012", "SPX", resident("CD-0002"), null, null, null, null)), ErrorCode.CONFLICT);
    }

    @Test
    void searchPendingDetail() {
        Page<ParcelRow> all = svc.search(ParcelFilter.none(), 1, 5);
        assertEquals(8, all.total());
        assertEquals(5, all.items().size());
        assertEquals(count("SELECT count(*) FROM parcel WHERE status='RECEIVED'"),
                svc.search(ParcelFilter.none().withStatus("received"), 1, 50).total());
        assertEquals(1, svc.search(ParcelFilter.none().withKeyword("VN88213490"), 1, 10).total());
        assertEquals(1, svc.search(ParcelFilter.none().withKeyword("lê thu hà").withStatus("DELIVERED"), 1, 10).total());
        Page<ParcelRow> pend = svc.pending(1, 50);
        assertTrue(pend.items().stream().allMatch(x -> x.status().equals("RECEIVED") || x.status().equals("NEEDS_REVIEW")));
        assertEquals(count("SELECT count(*) FROM parcel WHERE status IN ('RECEIVED','NEEDS_REVIEW')"), pend.total());
        UUID bp211 = svc.search(ParcelFilter.none().withKeyword("BP-0211"), 1, 5).items().get(0).parcelId();
        ParcelDetail d = svc.detail(bp211);
        assertEquals(1, d.handovers().size(), "seed có một lần REJECTED");
        assertEquals("REJECTED", d.handovers().get(0).result());
        fails(() -> svc.detail(UUID.randomUUID()), ErrorCode.NOT_FOUND);
    }

    // ---------------------------------------------------------------- FR-22 / AT-15

    @Test
    void at15_validHandoverDelivers_secondIsRejected() {
        TestCard tc = CardFixtures.activeCard();
        ParcelRow p = receiveFor(tc.residentId(), "AT15-0001");
        HandoverResult hr = svc.handover(p.parcelId(), authenticate(tc), sign(tc, p));
        assertEquals("DELIVERED", hr.parcel().status());
        assertNotNull(hr.parcel().deliveredAt());
        assertNotNull(hr.signatureId());
        assertFalse(hr.viaAuthorization());
        assertEquals("DELIVERED", status(p.parcelId()));
        assertEquals(1, handovers(p.parcelId(), "SUCCESS"));
        assertEquals(scalarString("SELECT user_id FROM app_user WHERE username='reception'"),
                scalarString("SELECT handed_by FROM parcel_handover WHERE parcel_id = ? AND result='SUCCESS'", p.parcelId()));
        assertEquals(tc.cardId().toString(), scalarString("SELECT card_id FROM parcel_handover WHERE parcel_id = ? AND result='SUCCESS'", p.parcelId()));
        assertEquals(hr.signatureId().toString(), scalarString("SELECT signature_id FROM parcel_handover WHERE parcel_id = ? AND result='SUCCESS'", p.parcelId()));
        assertEquals(1, audits("action='PARCEL_HANDOVER' AND outcome='SUCCESS' AND entity_id='" + p.parcelCode() + "'"));

        // lần hai: từ chối, vẫn chỉ một SUCCESS, có một REJECTED
        fails(() -> svc.handover(p.parcelId(), authenticate(tc), sign(tc, p)), ErrorCode.INVALID_STATE);
        assertEquals(1, handovers(p.parcelId(), "SUCCESS"));
        assertEquals(1, handovers(p.parcelId(), "REJECTED"));
        assertEquals("DELIVERED", status(p.parcelId()));
    }

    @Test
    void wrongReceiverIsRejectedAndRecorded() {
        TestCard owner = CardFixtures.activeCard();
        TestCard other = CardFixtures.activeCard();
        ParcelRow p = receiveFor(owner.residentId(), "AT15-0002");
        AppException e = fails(() -> svc.handover(p.parcelId(), authenticate(other), sign(other, p)), ErrorCode.CARD_MISMATCH);
        assertNotNull(e.correlationId());
        assertEquals("RECEIVED", status(p.parcelId()));
        assertEquals(0, handovers(p.parcelId(), "SUCCESS"));
        assertEquals(1, handovers(p.parcelId(), "REJECTED"));
        assertEquals(other.cardId().toString(), scalarString("SELECT card_id FROM parcel_handover WHERE parcel_id = ? AND result='REJECTED'", p.parcelId()));
        assertEquals(1, audits("action='PARCEL_HANDOVER' AND outcome='DENIED' AND entity_id='" + p.parcelCode() + "'"));
        // chủ đúng vẫn nhận được sau đó
        assertEquals("DELIVERED", svc.handover(p.parcelId(), authenticate(owner), sign(owner, p)).parcel().status());
    }

    @Test
    void blockedCardAfterAuthIsRejected() {
        TestCard tc = CardFixtures.activeCard();
        ParcelRow p = receiveFor(tc.residentId(), "AT15-0003");
        CardAuthResult auth = authenticate(tc);
        SignedPayment sg = sign(tc, p);
        exec("UPDATE resident_card SET status = 'BLOCKED' WHERE card_id = ?", tc.cardId());
        fails(() -> svc.handover(p.parcelId(), auth, sg), ErrorCode.CARD_BLOCKED);
        assertEquals("RECEIVED", status(p.parcelId()));
        assertEquals(1, handovers(p.parcelId(), "REJECTED"));
    }

    @Test
    void forgedOrWrongAuthIsRejected() {
        TestCard tc = CardFixtures.activeCard();
        ParcelRow p = receiveFor(tc.residentId(), "AT15-0004");
        // CardAuthResult dựng tay, chưa từng xác thực trong DB
        CardAuthResult forged = new CardAuthResult(tc.cardId(), tc.residentId(), tc.cardNumber(), tc.keyId(),
                java.time.Instant.now(), java.time.Instant.now().plusSeconds(60), Operation.PARCEL_HANDOVER);
        fails(() -> svc.handover(p.parcelId(), forged, null), ErrorCode.INVALID_STATE);
        // hết hạn
        CardAuthResult expired = new CardAuthResult(tc.cardId(), tc.residentId(), tc.cardNumber(), tc.keyId(),
                java.time.Instant.now().minusSeconds(200), java.time.Instant.now().minusSeconds(10), Operation.PARCEL_HANDOVER);
        fails(() -> svc.handover(p.parcelId(), expired, null), ErrorCode.CHALLENGE_EXPIRED);
        // sai operation
        CardAuthResult presence = new CardAuthResult(tc.cardId(), tc.residentId(), tc.cardNumber(), tc.keyId(),
                java.time.Instant.now(), java.time.Instant.now().plusSeconds(60), Operation.CARD_PRESENCE);
        fails(() -> svc.handover(p.parcelId(), presence, null), ErrorCode.INVALID_STATE);
        assertEquals("RECEIVED", status(p.parcelId()));
        assertEquals(3, handovers(p.parcelId(), "REJECTED"));
    }

    @Test
    void signatureRequiredOrOptionalAndMustMatchParcel() {
        TestCard tc = CardFixtures.activeCard();
        ParcelRow p = receiveFor(tc.residentId(), "AT15-0005");
        ParcelRow other = receiveFor(tc.residentId(), "AT15-0006");
        assertTrue(svc.signatureRequired());
        fails(() -> svc.handover(p.parcelId(), authenticate(tc), null), ErrorCode.SIGNATURE_INVALID);
        // chữ ký của bưu phẩm khác
        SignedPayment wrong = sign(tc, other);
        fails(() -> svc.handover(p.parcelId(), authenticate(tc), wrong), ErrorCode.SIGNATURE_INVALID);
        assertEquals("RECEIVED", status(p.parcelId()));
        // tắt yêu cầu chữ ký: bàn giao không cần chữ ký
        exec("UPDATE app_setting SET setting_value = 'false' WHERE setting_key = 'parcel.handover_requires_signature'");
        HandoverResult hr = svc.handover(p.parcelId(), authenticate(tc), null);
        assertNull(hr.signatureId());
        assertEquals("DELIVERED", hr.parcel().status());
        // chữ ký đã dùng một lần cho bưu phẩm khác không dùng lại được
        SignedPayment used = sign(tc, other);
        assertEquals("DELIVERED", svc.handover(other.parcelId(), authenticate(tc), used).parcel().status());
    }

    @Test
    void authorizedResidentCanReceive() {
        TestCard owner = CardFixtures.activeCard();
        TestCard delegate = CardFixtures.activeCard();
        ParcelRow p = receiveFor(owner.residentId(), "AT15-0007");
        fails(() -> svc.handover(p.parcelId(), authenticate(delegate), sign(delegate, p)), ErrorCode.CARD_MISMATCH);
        fails(() -> svc.addAuthorization(new AuthorizationInput(owner.residentId(), p.parcelId(), delegate.residentId(), null, null, null,
                LocalDateTime.now().minusHours(1), null)), ErrorCode.VALIDATION_ERROR);
        ParcelAuthorization a = svc.addAuthorization(new AuthorizationInput(null, p.parcelId(), delegate.residentId(), null, null, null,
                LocalDateTime.now().plusDays(1), "Nhận hộ"));
        assertEquals("ACTIVE", a.effectiveStatus());
        assertEquals(owner.residentId(), a.residentId());
        assertEquals(1, svc.detail(p.parcelId()).authorizations().size());
        HandoverResult hr = svc.handover(p.parcelId(), authenticate(delegate), sign(delegate, p));
        assertTrue(hr.viaAuthorization());
        assertEquals(a.authorizationId().toString(), scalarString("SELECT authorization_id FROM parcel_handover WHERE handover_id = ?", hr.handoverId()));
        // ủy quyền hết hạn / thu hồi không còn tác dụng
        ParcelRow p2 = receiveFor(owner.residentId(), "AT15-0008");
        ParcelAuthorization a2 = svc.addAuthorization(new AuthorizationInput(owner.residentId(), null, delegate.residentId(), null, null, null,
                LocalDateTime.now().plusDays(1), null));
        svc.revokeAuthorization(a2.authorizationId());
        fails(() -> svc.revokeAuthorization(a2.authorizationId()), ErrorCode.INVALID_STATE);
        exec("UPDATE parcel_authorization SET status='REVOKED' WHERE authorization_id = ?", a.authorizationId());
        fails(() -> svc.handover(p2.parcelId(), authenticate(delegate), sign(delegate, p2)), ErrorCode.CARD_MISMATCH);
    }

    @Test
    void needsReviewParcelCannotBeHandedOver() {
        TestCard tc = CardFixtures.activeCard();
        ParcelRow p = svc.receive(new ParcelInput("NR-0000001", "GHN", null, null, "Mờ", null, null)).parcel();
        fails(() -> svc.handover(p.parcelId(), authenticate(tc), null), ErrorCode.INVALID_STATE);
        assertEquals("NEEDS_REVIEW", status(p.parcelId()));
        fails(() -> svc.handoverWithCard(p.parcelId(), "123456".toCharArray()), ErrorCode.INVALID_STATE);
    }

    // ---------------------------------------------------------------- hoàn tác

    @Test
    void undoNeedsPermissionAndReason() {
        TestCard tc = CardFixtures.activeCard();
        ParcelRow p = receiveFor(tc.residentId(), "UNDO-0001");
        svc.handover(p.parcelId(), authenticate(tc), sign(tc, p));

        fails(() -> svc.undoHandover(p.parcelId(), "Nhầm người nhận"), ErrorCode.PERMISSION_DENIED);   // Reception
        PgTestSupport.loginAs("manager", "Demo@123");
        fails(() -> svc.undoHandover(p.parcelId(), "   "), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.undoHandover(p.parcelId(), null), ErrorCode.VALIDATION_ERROR);
        assertEquals("DELIVERED", status(p.parcelId()));
        ParcelRow back = svc.undoHandover(p.parcelId(), "Nhầm người nhận");
        assertEquals("RECEIVED", back.status());
        assertNull(back.deliveredAt());
        assertEquals(0, handovers(p.parcelId(), "SUCCESS"));
        assertEquals(1, handovers(p.parcelId(), "UNDONE"));
        assertEquals("Nhầm người nhận", scalarString("SELECT undo_reason FROM parcel_handover WHERE parcel_id = ? AND result='UNDONE'", p.parcelId()));
        assertEquals(1, audits("action='PARCEL_HANDOVER_UNDO' AND outcome='SUCCESS'"));
        fails(() -> svc.undoHandover(p.parcelId(), "lần hai"), ErrorCode.INVALID_STATE);
        // sau hoàn tác có thể bàn giao lại
        PgTestSupport.loginAs("reception", "Demo@123");
        assertEquals("DELIVERED", svc.handover(p.parcelId(), authenticate(tc), sign(tc, p)).parcel().status());
    }

    // ---------------------------------------------------------------- AT-16

    @Test
    void at16_rolesWithoutPermissionAreDenied() {
        UUID any = UUID.randomUUID();
        for (String user : new String[] {"security", "finance", "facility"}) {
            PgTestSupport.loginAs(user, "Demo@123");
            fails(() -> svc.search(ParcelFilter.none(), 1, 10), ErrorCode.PERMISSION_DENIED);
            fails(() -> svc.pending(1, 10), ErrorCode.PERMISSION_DENIED);
            fails(() -> svc.detail(any), ErrorCode.PERMISSION_DENIED);
            fails(() -> svc.receive(new ParcelInput("DENY-0001", null, null, null, null, null, null)), ErrorCode.PERMISSION_DENIED);
            fails(() -> svc.handover(any, null, null), ErrorCode.PERMISSION_DENIED);
            fails(() -> svc.handoverWithCard(any, "123456".toCharArray()), ErrorCode.PERMISSION_DENIED);
            fails(() -> svc.undoHandover(any, "x"), ErrorCode.PERMISSION_DENIED);
        }
        Session.end();
        fails(() -> svc.search(ParcelFilter.none(), 1, 10), ErrorCode.AUTH_REQUIRED);
        assertEquals(8, count("SELECT count(*) FROM parcel"), "không có gì bị tạo");
    }

    // ---------------------------------------------------------------- end-to-end với thẻ ảo

    @Test
    void handoverWithCard_endToEndWithSimulatedCard() {
        SimulatedCardTransport sim = new SimulatedCardTransport((Path) null);
        sim.insertBlankCard();
        CardService card = new CardService(sim);
        UUID cardId = UUID.randomUUID();
        UUID keyId = UUID.randomUUID();
        byte[] puk = "87654321".getBytes(StandardCharsets.US_ASCII);
        com.smartresident.testsupport.CardTestSupport.personalizeWithPinChanged(card, cardId, keyId, "123456".toCharArray(), puk.clone());
        card.setCardState(Apdu.STATE_ACTIVE, puk.clone());
        TestCard tc = CardFixtures.registerCard(cardId, keyId, card.getPublicKey());
        ParcelRow p = receiveFor(tc.residentId(), "E2E-0001");

        ParcelService withCard = new ParcelService(new CardAuthFlow(card));
        char[] pin = "123456".toCharArray();
        HandoverResult hr = withCard.handoverWithCard(p.parcelId(), pin);
        for (char ch : pin) assertEquals('\0', ch, "PIN phải bị xóa");
        assertEquals("DELIVERED", hr.parcel().status());
        assertNotNull(hr.signatureId());
        assertEquals("VERIFIED", scalarString("SELECT verify_status FROM signature_record WHERE signature_id = ?", hr.signatureId()));

        // PIN sai: không bàn giao
        ParcelRow p2 = receiveFor(tc.residentId(), "E2E-0002");
        AppException e = assertThrows(AppException.class, () -> withCard.handoverWithCard(p2.parcelId(), "000000".toCharArray()));
        assertEquals(ErrorCode.PIN_INVALID, e.code());
        assertEquals("RECEIVED", status(p2.parcelId()));
        assertEquals("DELIVERED", withCard.handoverWithCard(p2.parcelId(), "123456".toCharArray()).parcel().status());
    }
}
