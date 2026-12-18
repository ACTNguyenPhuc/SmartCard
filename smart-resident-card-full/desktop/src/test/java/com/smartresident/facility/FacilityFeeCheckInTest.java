package com.smartresident.facility;

import com.smartresident.card.CardService;
import com.smartresident.card.SimulatedCardTransport;
import com.smartresident.cardauth.CardAuthFlow;
import com.smartresident.cardauth.CardAuthService;
import com.smartresident.cardauth.Challenge;
import com.smartresident.cardauth.SignatureResult;
import com.smartresident.cardauth.SignedPayment;
import com.smartresident.crypto.CanonicalPayload;
import com.smartresident.crypto.Operation;
import com.smartresident.db.Db;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.facility.model.CheckInProof;
import com.smartresident.facility.model.Facility;
import com.smartresident.facility.model.FacilityInput;
import com.smartresident.facility.model.FeeQuote;
import com.smartresident.facility.model.UsageRow;
import com.smartresident.facility.service.FacilityService;
import com.smartresident.facility.service.UsageService;
import com.smartresident.testsupport.CardFixtures;
import com.smartresident.testsupport.CardFixtures.TestCard;
import com.smartresident.testsupport.CardTestSupport;
import com.smartresident.testsupport.PgTestSupport;
import com.smartresident.wallet.D2aTestKit;
import com.smartresident.wallet.service.WalletService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Trừ phí tiện ích vào ví cư dân khi check-in (PER_USE / PER_HOUR), chặn khi thiếu tiền, nguyên tử, chống trừ hai lần. */
@ExtendWith({PgTestSupport.class, PgTestSupport.ResetEach.class})
class FacilityFeeCheckInTest {

    private final FacilityService facilities = new FacilityService();
    private final WalletService wallets = new WalletService();
    private final UsageService usage = new UsageService();

    @BeforeEach
    void staff() { PgTestSupport.loginAs("facility", "Demo@123"); }

    @AfterEach
    void clearHook() { UsageService.setFaultHook(null); }

    // ---- dữ liệu -------------------------------------------------------------------------------

    private Facility facility(long fee, String unit, boolean walkIn) {
        PgTestSupport.loginAdmin();
        Facility f = facilities.create(new FacilityInput("T-F" + System.nanoTime() % 100000000L, "Sân thử phí", "Thể thao", null, 10,
                LocalTime.of(0, 0), LocalTime.of(23, 59), BigDecimal.valueOf(fee), unit, walkIn, null, null));
        PgTestSupport.loginAs("facility", "Demo@123");
        return f;
    }

    private UUID walletWith(TestCard c, long balance) {
        PgTestSupport.loginAs("finance", "Demo@123");
        UUID id = wallets.createWallet(c.residentId(), null).walletId();
        PgTestSupport.loginAs("facility", "Demo@123");
        if (balance > 0) fund(id, balance);
        return id;
    }

    /** Nạp trực tiếp bằng một dòng TOPUP APPROVED để đối soát luôn khớp. */
    private static void fund(UUID walletId, long amount) {
        CardFixtures.exec("INSERT INTO wallet_transaction(wallet_id, type, direction, status, amount, balance_after, idempotency_key) "
                + "VALUES (?, 'TOPUP', 'CREDIT', 'APPROVED', ?, ?, ?)", walletId, BigDecimal.valueOf(amount), BigDecimal.valueOf(amount),
                "seed-" + UUID.randomUUID());
        CardFixtures.exec("UPDATE wallet_account SET balance = balance + ? WHERE wallet_id = ?", BigDecimal.valueOf(amount), walletId);
    }

    private static BigDecimal balance(UUID walletId) {
        return new BigDecimal(CardFixtures.scalarString("SELECT balance::text FROM wallet_account WHERE wallet_id=?", walletId));
    }

    private static long ledger(UUID walletId, String where) {
        return CardFixtures.count("SELECT count(*) FROM wallet_transaction WHERE wallet_id=? AND " + where, walletId);
    }

    private static void assertMoney(long expected, BigDecimal actual) {
        assertEquals(0, BigDecimal.valueOf(expected).compareTo(actual), "expected " + expected + " but was " + actual);
    }

    private static UUID booking(TestCard c, Facility f, int minutes) {
        LocalDateTime now = LocalDateTime.now();
        return D2aTestKit.insertBooking(c.residentId(), f.facilityId(), now.minusMinutes(5), now.minusMinutes(5).plusMinutes(minutes), "CONFIRMED");
    }

    /** Ký giao dịch FACILITY_CHECKIN bằng khóa JCA của thẻ test (thay chip): payload mang số tiền + tiện ích như authorizeCheckIn. */
    private static SignedPayment sign(TestCard tc, UUID facilityId, long minor, String currency) {
        CardAuthService s = new CardAuthService();
        Challenge ch = s.issueChallenge(tc.cardId(), Operation.FACILITY_CHECKIN, tc.keyId());
        UUID tx = UUID.randomUUID();
        CanonicalPayload p = new CanonicalPayload().operation(Operation.FACILITY_CHECKIN).cardId(tc.cardId()).keyId(tc.keyId())
                .challengeId(ch.challengeId()).nonce(ch.nonce()).timestampMillis(System.currentTimeMillis())
                .transactionId(tx).amountMinor(minor).currency(currency).merchantOrServiceId(facilityId).reference("Phí thử");
        byte[] bytes = p.build();
        byte[] sig = CardFixtures.sign(tc.keyPair(), bytes);
        SignatureResult r = s.verifyTransactionSignature(tc.cardId(), bytes, sig, tx, p);
        return new SignedPayment(r.signatureId(), r.cardId(), r.keyId(), r.transactionId(), Operation.FACILITY_CHECKIN, bytes,
                r.payloadHash(), sig, r.verifiedAt());
    }

    private static AppException fails(Runnable r) { return assertThrows(AppException.class, r::run); }

    // ---- PER_USE -------------------------------------------------------------------------------

    @Test
    void perUseChargedOnceWithLedgerBalanceAndAudit() {
        Facility f = facility(150_000, "PER_USE", true);
        TestCard c = CardFixtures.activeCard();
        UUID w = walletWith(c, 500_000);

        FeeQuote q = usage.quoteCheckIn(f.facilityId(), null, c.residentId());
        assertFalse(q.free());
        assertMoney(150_000, q.total());
        assertEquals(1, q.hours());
        assertMoney(500_000, q.balance());
        assertTrue(q.sufficient());
        assertTrue(q.summary().contains("150,000"), q.summary());
        assertTrue(q.summary().contains("500,000"), q.summary());

        UsageRow row = usage.checkInSigned(sign(c, f.facilityId(), 150_000, "VND"), null, f.facilityId(), null);
        assertTrue(row.open());
        assertTrue(row.charged());
        assertMoney(150_000, row.feeCharged());
        assertNotNull(row.walletTxCode());
        assertMoney(350_000, balance(w));
        assertEquals(1, ledger(w, "type='PAYMENT' AND direction='DEBIT' AND status='APPROVED'"));
        assertEquals(row.walletTxCode(), CardFixtures.scalarString("SELECT tx_code FROM wallet_transaction WHERE wallet_id=? AND type='PAYMENT'", w));
        assertMoney(150_000, new BigDecimal(CardFixtures.scalarString("SELECT amount::text FROM wallet_transaction WHERE wallet_id=? AND type='PAYMENT'", w)));
        assertMoney(350_000, new BigDecimal(CardFixtures.scalarString("SELECT balance_after::text FROM wallet_transaction WHERE wallet_id=? AND type='PAYMENT'", w)));
        assertEquals("Phí sử dụng tiện ích " + f.name(), CardFixtures.scalarString("SELECT note FROM wallet_transaction WHERE wallet_id=? AND type='PAYMENT'", w));
        assertEquals(f.code(), CardFixtures.scalarString("SELECT merchant_ref FROM wallet_transaction WHERE wallet_id=? AND type='PAYMENT'", w));
        assertEquals("USAGE-" + row.usageId(), CardFixtures.scalarString("SELECT reference_id FROM wallet_transaction WHERE wallet_id=? AND type='PAYMENT'", w));
        // usage trỏ đúng bút toán + cùng bằng chứng chữ ký
        assertEquals(row.walletTxCode(), CardFixtures.scalarString(
                "SELECT t.tx_code FROM facility_usage u JOIN wallet_transaction t ON t.transaction_id = u.wallet_transaction_id WHERE u.usage_id=?", row.usageId()));
        assertEquals(CardFixtures.scalarString("SELECT signature_id::text FROM facility_usage WHERE usage_id=?", row.usageId()),
                CardFixtures.scalarString("SELECT signature_id::text FROM wallet_transaction WHERE wallet_id=? AND type='PAYMENT'", w));
        // đối soát sổ cái khớp
        assertEquals(0, CardFixtures.count("SELECT count(*) FROM v_wallet_reconciliation WHERE wallet_id=? AND diff <> 0", w));
        // audit có số tiền, không có PIN
        assertEquals(1, CardFixtures.count("SELECT count(*) FROM audit_log WHERE action='FACILITY_FEE_CHARGED' AND details::text LIKE '%150000%'"));
        assertEquals(1, CardFixtures.count("SELECT count(*) FROM audit_log WHERE action='FACILITY_CHECKIN' AND details::text LIKE '%feeCharged%'"));
        assertEquals(0, CardFixtures.count("SELECT count(*) FROM audit_log WHERE lower(details::text) LIKE '%pin%'"));
        // lịch sử có phí; check-out không đụng ví
        assertEquals(1, usage.history(new com.smartresident.facility.model.UsageFilter(f.facilityId(), null, null, null, false, false), 1, 5)
                .items().stream().filter(UsageRow::charged).count());
        usage.checkOut(row.usageId());
        assertMoney(350_000, balance(w));
    }

    // ---- PER_HOUR ------------------------------------------------------------------------------

    @Test
    void perHourIsHoursTimesFeeWithRoundUp() {
        Facility f = facility(80_000, "PER_HOUR", false);
        // 90 phút -> 2 giờ -> 160,000
        TestCard a = CardFixtures.activeCard();
        UUID wa = walletWith(a, 1_000_000);
        UUID ba = booking(a, f, 90);
        FeeQuote qa = usage.quoteCheckIn(f.facilityId(), ba, null);
        assertEquals(2, qa.hours());
        assertMoney(160_000, qa.total());
        assertEquals(a.residentId(), qa.residentId());
        assertMoney(1_000_000, qa.balance());
        UsageRow ra = usage.checkInSigned(sign(a, f.facilityId(), 160_000, "VND"), ba, f.facilityId(), null);
        assertMoney(160_000, ra.feeCharged());
        assertMoney(840_000, balance(wa));
        // đúng 120 phút -> 2 giờ; 121 phút -> 3 giờ; 30 phút -> 1 giờ
        TestCard b = CardFixtures.activeCard();
        walletWith(b, 1_000_000);
        assertEquals(2, usage.quoteCheckIn(f.facilityId(), booking(b, f, 120), null).hours());
        assertEquals(3, usage.quoteCheckIn(f.facilityId(), booking(b, f, 121), null).hours());
        TestCard d = CardFixtures.activeCard();
        walletWith(d, 1_000_000);
        UUID bd = booking(d, f, 30);
        assertEquals(1, usage.quoteCheckIn(f.facilityId(), bd, null).hours());
        assertMoney(80_000, usage.quoteCheckIn(f.facilityId(), bd, null).total());
    }

    @Test
    void perHourWithoutBookingIsOneHour() {
        Facility f = facility(80_000, "PER_HOUR", true);
        TestCard c = CardFixtures.activeCard();
        UUID w = walletWith(c, 300_000);
        FeeQuote q = usage.quoteCheckIn(f.facilityId(), null, c.residentId());
        assertEquals(1, q.hours());
        assertNull(q.bookingId());
        assertMoney(80_000, q.total());
        // chưa biết cư dân: có phí nhưng không có số dư, chưa chặn
        FeeQuote anon = usage.quoteCheckIn(f.facilityId(), null, null);
        assertFalse(anon.balanceKnown());
        assertTrue(anon.sufficient());
        UsageRow row = usage.checkInSigned(sign(c, f.facilityId(), 80_000, "VND"), null, f.facilityId(), null);
        assertNull(row.bookingId());
        assertMoney(80_000, row.feeCharged());
        assertMoney(220_000, balance(w));
    }

    @Test
    void autoMatchedBookingDeterminesHours() {
        Facility f = facility(80_000, "PER_HOUR", false);
        TestCard c = CardFixtures.activeCard();
        UUID w = walletWith(c, 500_000);
        UUID b = booking(c, f, 150);    // 3 giờ, đang trong cửa sổ check-in, không truyền bookingId
        FeeQuote q = usage.quoteCheckIn(f.facilityId(), null, c.residentId());
        assertEquals(3, q.hours());
        assertEquals(b, q.bookingId());
        UsageRow row = usage.checkInSigned(sign(c, f.facilityId(), 240_000, "VND"), null, f.facilityId(), null);
        assertEquals(b, row.bookingId());
        assertMoney(260_000, balance(w));
    }

    // ---- không đủ tiền: chặn hẳn ---------------------------------------------------------------

    @Test
    void insufficientBalanceBlocksCompletelyAndReportsShortfall() {
        Facility f = facility(80_000, "PER_HOUR", false);
        TestCard c = CardFixtures.activeCard();
        UUID w = walletWith(c, 100_000);
        UUID b = booking(c, f, 120);     // 2 giờ = 160,000; thiếu 60,000
        FeeQuote q = usage.quoteCheckIn(f.facilityId(), b, null);
        assertFalse(q.sufficient());
        assertMoney(60_000, q.shortfall());
        assertTrue(q.blockMessage().contains("thiếu 60,000"), q.blockMessage());
        SignedPayment sp = sign(c, f.facilityId(), 160_000, "VND");
        AppException e = fails(() -> usage.checkInSigned(sp, b, f.facilityId(), null));
        assertEquals(ErrorCode.INSUFFICIENT_BALANCE, e.code());
        assertTrue(e.getMessage().contains("thiếu 60,000"), e.getMessage());
        // override (lý do) cũng không vượt được chuyện tiền
        PgTestSupport.loginAs("manager", "Demo@123");
        assertEquals(ErrorCode.INSUFFICIENT_BALANCE, fails(() -> usage.checkInSigned(sp, b, f.facilityId(), "Khách VIP, ghi nợ")).code());
        assertEquals(0, CardFixtures.count("SELECT count(*) FROM facility_usage WHERE facility_id=?", f.facilityId()));
        assertEquals(0, ledger(w, "type='PAYMENT'"));
        assertMoney(100_000, balance(w));
        assertTrue(CardFixtures.count("SELECT count(*) FROM audit_log WHERE action='FACILITY_CHECKIN_DENIED' "
                + "AND details::text LIKE '%INSUFFICIENT_BALANCE%' AND details::text LIKE '%60000%'") >= 1);
        // nạp thêm thì dùng lại đúng chữ ký (chưa tiêu thụ) được
        fund(w, 100_000);
        UsageRow row = usage.checkInSigned(sp, b, f.facilityId(), null);
        assertMoney(160_000, row.feeCharged());
        assertMoney(40_000, balance(w));
    }

    @Test
    void noWalletBlocksWithoutDebt() {
        Facility f = facility(50_000, "PER_USE", true);
        TestCard c = CardFixtures.activeCard();           // chưa có ví
        FeeQuote q = usage.quoteCheckIn(f.facilityId(), null, c.residentId());
        assertFalse(q.sufficient());
        assertTrue(q.blockMessage().contains("chưa có ví"), q.blockMessage());
        AppException e = fails(() -> usage.checkInSigned(sign(c, f.facilityId(), 50_000, "VND"), null, f.facilityId(), null));
        assertEquals(ErrorCode.INVALID_STATE, e.code());
        assertEquals(0, CardFixtures.count("SELECT count(*) FROM facility_usage WHERE facility_id=?", f.facilityId()));
        assertEquals(0, CardFixtures.count("SELECT count(*) FROM wallet_transaction WHERE type='PAYMENT' AND card_id=?", c.cardId()));
    }

    // ---- miễn phí giữ nguyên -------------------------------------------------------------------

    @Test
    void zeroFeeUnchangedAndNeverTouchesWallet() {
        Facility f = facility(0, "PER_USE", true);
        TestCard c = CardFixtures.activeCard();
        UUID w = walletWith(c, 70_000);
        FeeQuote q = usage.quoteCheckIn(f.facilityId(), null, c.residentId());
        assertTrue(q.free());
        assertTrue(q.sufficient());
        UsageRow row = usage.checkIn(D2aTestKit.authenticate(c, Operation.FACILITY_CHECKIN), null, f.facilityId());
        assertFalse(row.charged());
        assertNull(row.walletTxCode());
        assertMoney(70_000, balance(w));
        assertEquals(0, ledger(w, "type='PAYMENT'"));
        assertEquals(0, CardFixtures.count("SELECT count(*) FROM audit_log WHERE action='FACILITY_FEE_CHARGED'"));
    }

    @Test
    void chargedFacilityRejectsUnsignedAuthWithoutAmount() {
        Facility f = facility(50_000, "PER_USE", true);
        TestCard c = CardFixtures.activeCard();
        UUID w = walletWith(c, 100_000);
        AppException e = fails(() -> usage.checkIn(D2aTestKit.authenticate(c, Operation.FACILITY_CHECKIN), null, f.facilityId()));
        assertEquals(ErrorCode.VALIDATION_ERROR, e.code());
        assertEquals(0, CardFixtures.count("SELECT count(*) FROM facility_usage WHERE facility_id=?", f.facilityId()));
        assertMoney(100_000, balance(w));
    }

    // ---- số tiền ràng vào chữ ký ---------------------------------------------------------------

    @Test
    void signedAmountMustMatchFeeAndFacility() {
        Facility f = facility(150_000, "PER_USE", true);
        Facility other = facility(150_000, "PER_USE", true);
        TestCard c = CardFixtures.activeCard();
        UUID w = walletWith(c, 500_000);
        assertEquals(ErrorCode.CONFLICT, fails(() -> usage.checkInSigned(sign(c, f.facilityId(), 1_000, "VND"), null, f.facilityId(), null)).code());
        assertEquals(ErrorCode.CONFLICT, fails(() -> usage.checkInSigned(sign(c, other.facilityId(), 150_000, "VND"), null, f.facilityId(), null)).code());
        assertEquals(ErrorCode.CONFLICT, fails(() -> usage.checkInSigned(sign(c, f.facilityId(), 150_000, "USD"), null, f.facilityId(), null)).code());
        assertEquals(0, CardFixtures.count("SELECT count(*) FROM facility_usage WHERE resident_id=?", c.residentId()));
        assertMoney(500_000, balance(w));
        assertEquals(0, ledger(w, "type='PAYMENT'"));
    }

    // ---- nguyên tử -----------------------------------------------------------------------------

    @Test
    void failureAtAnyStageRollsBackEverything() {
        for (String stage : new String[]{"AFTER_LEDGER_INSERT", "AFTER_BALANCE_UPDATE", "AFTER_USAGE_INSERT"}) {
            Facility f = facility(150_000, "PER_USE", true);
            TestCard c = CardFixtures.activeCard();
            UUID w = walletWith(c, 500_000);
            SignedPayment sp = sign(c, f.facilityId(), 150_000, "VND");
            long auditBefore = CardFixtures.count("SELECT count(*) FROM audit_log WHERE action IN ('FACILITY_CHECKIN','FACILITY_FEE_CHARGED')");
            UsageService.setFaultHook(s -> { if (stage.equals(s)) throw new SQLException("lỗi mô phỏng tại " + s); });
            AppException e = fails(() -> usage.checkInSigned(sp, null, f.facilityId(), null));
            assertEquals(ErrorCode.TRANSACTION_FAILED, e.code(), stage);
            UsageService.setFaultHook(null);
            assertEquals(0, CardFixtures.count("SELECT count(*) FROM facility_usage WHERE facility_id=?", f.facilityId()), stage);
            assertEquals(0, ledger(w, "type='PAYMENT'"), stage);
            assertMoney(500_000, balance(w));
            assertEquals(auditBefore, CardFixtures.count("SELECT count(*) FROM audit_log WHERE action IN ('FACILITY_CHECKIN','FACILITY_FEE_CHARGED')"), stage);
            // thử lại với chính chữ ký đó (chưa gắn lượt nào): thành công, trừ đúng một lần
            UsageRow row = usage.checkInSigned(sp, null, f.facilityId(), null);
            assertMoney(150_000, row.feeCharged());
            assertMoney(350_000, balance(w));
            assertEquals(1, ledger(w, "type='PAYMENT'"));
        }
    }

    // ---- chống trừ hai lần ---------------------------------------------------------------------

    @Test
    void doubleSubmitDoesNotDoubleCharge() {
        Facility f = facility(80_000, "PER_HOUR", false);
        TestCard c = CardFixtures.activeCard();
        UUID w = walletWith(c, 1_000_000);
        UUID b = booking(c, f, 60);
        SignedPayment sp = sign(c, f.facilityId(), 80_000, "VND");
        UsageRow first = usage.checkInSigned(sp, b, f.facilityId(), null);
        UsageRow again = usage.checkInSigned(sp, b, f.facilityId(), null);     // gửi lại cùng bằng chứng
        assertEquals(first.usageId(), again.usageId());
        assertEquals(1, ledger(w, "type='PAYMENT'"));
        assertMoney(920_000, balance(w));
        // gửi lại với chữ ký MỚI cho cùng booking: bị chặn, không trừ thêm
        SignedPayment sp2 = sign(c, f.facilityId(), 80_000, "VND");
        assertEquals(ErrorCode.CONFLICT, fails(() -> usage.checkInSigned(sp2, b, f.facilityId(), null)).code());
        assertEquals(ErrorCode.CONFLICT, fails(() -> usage.checkInSigned(sp2, null, f.facilityId(), null)).code());
        assertEquals(1, ledger(w, "type='PAYMENT'"));
        assertMoney(920_000, balance(w));
        assertEquals(1, CardFixtures.count("SELECT count(*) FROM facility_usage WHERE facility_id=?", f.facilityId()));
        // cùng bằng chứng nhưng tiện ích khác: không phải replay hợp lệ
        Facility g = facility(80_000, "PER_USE", true);
        assertEquals(ErrorCode.CONFLICT, fails(() -> usage.checkInSigned(sp, null, g.facilityId(), null)).code());
        assertMoney(920_000, balance(w));
    }

    @Test
    void deniedByScheduleThenOverrideStillChargesOnceWithSameSignature() {
        Facility f = facility(100_000, "PER_USE", false);      // không walk-in, không booking -> bị từ chối (có thể override)
        TestCard c = CardFixtures.activeCard();
        UUID w = walletWith(c, 300_000);
        SignedPayment sp = sign(c, f.facilityId(), 100_000, "VND");
        assertThrows(com.smartresident.facility.model.CheckInDeniedException.class, () -> usage.checkInSigned(sp, null, f.facilityId(), null));
        assertEquals(0, ledger(w, "type='PAYMENT'"));
        assertMoney(300_000, balance(w));
        PgTestSupport.loginAs("manager", "Demo@123");
        UsageRow row = usage.checkInSigned(sp, null, f.facilityId(), "Khách VIP, được ban quản lý duyệt");
        assertTrue(row.override());
        assertMoney(100_000, row.feeCharged());
        assertMoney(200_000, balance(w));
        assertEquals(1, ledger(w, "type='PAYMENT'"));
    }

    // ---- end-to-end với thẻ ảo (PIN rồi RSA, số tiền nằm trong payload ký) ---------------------

    @Test
    void endToEndWithSimulatedCardSignsAmountAfterPinAndBlocksBeforePinWhenShort() throws Exception {
        SimulatedCardTransport sim = new SimulatedCardTransport((Path) null);
        sim.insertBlankCard();
        CardService card = new CardService(sim);
        UUID cardId = UUID.randomUUID();
        UUID keyId = UUID.randomUUID();
        char[] pinText = "123456".toCharArray();
        CardTestSupport.personalizeWithPinChanged(card, cardId, keyId, pinText.clone(), "87654321".getBytes(StandardCharsets.US_ASCII));
        card.setCardState(com.smartresident.card.Apdu.STATE_ACTIVE, "87654321".getBytes(StandardCharsets.US_ASCII));
        TestCard reg = CardFixtures.registerCard(cardId, keyId, card.getPublicKey());
        UsageService svc = new UsageService(() -> new CardAuthFlow(card));

        Facility f = facility(80_000, "PER_HOUR", false);
        UUID w = walletWith(reg, 100_000);
        UUID b = booking(reg, f, 120);                           // 2 giờ = 160,000 > 100,000
        // thiếu tiền: chặn TRƯỚC khi gửi PIN / ký (không có chữ ký FACILITY_CHECKIN nào, PIN còn nguyên số lần thử)
        char[] p1 = "123456".toCharArray();
        AppException e = assertThrows(AppException.class, () -> svc.checkInWithCard(f.facilityId(), b, p1));
        assertEquals(ErrorCode.INSUFFICIENT_BALANCE, e.code());
        for (char ch : p1) assertEquals('\0', ch, "PIN phải bị xóa");
        assertEquals(0, CardFixtures.count("SELECT count(*) FROM signature_record WHERE card_id=? AND operation='FACILITY_CHECKIN'", cardId));
        assertEquals(0, CardFixtures.count("SELECT count(*) FROM facility_usage WHERE facility_id=?", f.facilityId()));
        // đủ tiền: PIN -> ký giao dịch có số tiền -> trừ ví
        fund(w, 100_000);
        char[] p2 = "123456".toCharArray();
        CheckInProof proof = svc.authorizeCheckIn(f.facilityId(), b, p2);
        for (char ch : p2) assertEquals('\0', ch);
        assertNotNull(proof.signed());
        assertNull(proof.auth());
        assertMoney(160_000, proof.quote().total());
        byte[] stored = Db.tx(c -> {
            try (var ps = c.prepareStatement("SELECT payload FROM signature_record WHERE signature_id=?")) {
                ps.setObject(1, proof.signed().signatureId());
                try (var rs = ps.executeQuery()) { rs.next(); return rs.getBytes(1); }
            }
        });
        CanonicalPayload signed = CanonicalPayload.parse(stored);
        assertEquals(Operation.FACILITY_CHECKIN, signed.getOperation());
        assertEquals(160_000L, signed.getAmountMinor());
        assertEquals("VND", signed.getCurrency());
        assertEquals(f.facilityId(), signed.getMerchantUuid());
        UsageRow row = svc.checkIn(proof, b, f.facilityId(), null);
        assertEquals(signed.getTransactionId(), row.usageId());
        assertMoney(160_000, row.feeCharged());
        assertMoney(40_000, balance(w));
        assertEquals(1, ledger(w, "type='PAYMENT' AND status='APPROVED'"));
        assertEquals(0, CardFixtures.count("SELECT count(*) FROM audit_log WHERE details::text LIKE '%123456%'"));
        assertEquals(1, CardFixtures.count("SELECT count(*) FROM audit_log WHERE action='FACILITY_FEE_CHARGED' AND details::text LIKE '%160000%'"));
        // gửi lại cùng proof: không trừ lần hai
        assertEquals(row.usageId(), svc.checkIn(proof, b, f.facilityId(), null).usageId());
        assertMoney(40_000, balance(w));
    }
}
