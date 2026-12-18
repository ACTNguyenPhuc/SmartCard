package com.smartresident.wallet;

import com.smartresident.crypto.CanonicalPayload;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.testsupport.CardFixtures;
import com.smartresident.testsupport.CardFixtures.TestCard;
import com.smartresident.testsupport.PgTestSupport;
import com.smartresident.wallet.model.PaymentRequest;
import com.smartresident.wallet.model.PaymentResult;
import com.smartresident.wallet.model.Reconciliation;
import com.smartresident.wallet.model.TopupRequest;
import com.smartresident.wallet.model.TopupResult;
import com.smartresident.wallet.model.TransactionFilter;
import com.smartresident.wallet.model.TransactionRow;
import com.smartresident.wallet.model.WalletRow;
import com.smartresident.wallet.service.LedgerService;
import com.smartresident.wallet.service.PaymentService;
import com.smartresident.wallet.service.TopupService;
import com.smartresident.wallet.service.WalletService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.io.StringWriter;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith({PgTestSupport.class, PgTestSupport.ResetEach.class})
class WalletPaymentTest {

    private final WalletService wallets = new WalletService();
    private final TopupService topups = new TopupService();
    private final PaymentService payments = new PaymentService();
    private final LedgerService ledger = new LedgerService();

    private TestCard card;
    private WalletRow wallet;

    @BeforeEach
    void setUp() {
        PgTestSupport.loginAs("finance", "Demo@123");
        card = CardFixtures.activeCard();
        wallet = wallets.createWallet(card.residentId(), null);
        topup(500_000);
    }

    @AfterEach
    void clearHook() { PaymentService.setFaultHook(null); }

    private TopupResult topup(long amount) {
        return topup(BigDecimal.valueOf(amount), null, TopupService.newIdempotencyKey());
    }

    /** Nạp tiền theo luồng mới: yêu cầu -> thẻ (khóa test) ký -> xác minh -> ghi sổ. */
    private TopupResult topup(BigDecimal amount, String method, String key) {
        TopupRequest r = topups.createTopupRequest(wallet.walletId(), amount, method, key);
        return topups.confirmTopup(r, r.payloadToSign(), CardFixtures.sign(card.keyPair(), r.payloadToSign()));
    }

    private BigDecimal balance() { return wallets.get(wallet.walletId()).balance(); }

    private PaymentRequest request(long amount, String key) {
        return payments.createPaymentRequest(wallet.walletId(), "NHAHANG-A", "Nhà hàng Sảnh A", "Bữa tối gia đình", BigDecimal.valueOf(amount), key);
    }

    private PaymentResult pay(PaymentRequest r) {
        return payments.confirmPayment(r, r.payloadToSign(), CardFixtures.sign(card.keyPair(), r.payloadToSign()));
    }

    private long ledgerRows(String where) {
        return CardFixtures.count("SELECT count(*) FROM wallet_transaction WHERE wallet_id=? AND " + where, wallet.walletId());
    }

    private AppException fails(Runnable r) { return assertThrows(AppException.class, r::run); }

    // ---- ví / nạp tiền ----

    @Test
    void createWalletRules() {
        assertEquals(0, new BigDecimal("500000").compareTo(balance()));
        assertEquals("VND", wallet.currency());
        assertTrue(wallet.walletCode().startsWith("W-"));
        assertEquals(ErrorCode.CONFLICT, fails(() -> wallets.createWallet(card.residentId(), "VND")).code());
        CardFixtures.exec("UPDATE resident SET status='INACTIVE' WHERE resident_id=?", card.residentId());
        assertEquals(ErrorCode.INVALID_STATE, fails(() -> wallets.createWallet(card.residentId(), "USD")).code());
        assertEquals(ErrorCode.NOT_FOUND, fails(() -> wallets.createWallet(UUID.randomUUID(), null)).code());
        assertTrue(wallets.search("W-", "ACTIVE", 1, 5).total() >= 1);
    }

    @Test
    void topupRulesAndIdempotency() {
        assertEquals(ErrorCode.VALIDATION_ERROR, fails(() -> topup(BigDecimal.ZERO, null, "k0")).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, fails(() -> topup(new BigDecimal("-5"), null, "k0")).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, fails(() -> topup(new BigDecimal("10.5"), null, "k0")).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, fails(() -> topup(new BigDecimal("999999999"), null, "k0")).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, fails(() -> topup(BigDecimal.TEN, null, " ")).code());
        TopupResult a = topup(new BigDecimal("200000"), "Tiền mặt tại quầy", "dup-key");
        TopupResult b = topup(new BigDecimal("200000"), "Tiền mặt tại quầy", "dup-key");
        assertFalse(a.duplicate());
        assertTrue(b.duplicate());
        assertEquals(a.transaction().txCode(), b.transaction().txCode());
        assertEquals(0, new BigDecimal("700000").compareTo(balance()));
        assertEquals(1, ledgerRows("idempotency_key='dup-key'"));
        assertEquals(ErrorCode.CONFLICT, fails(() -> topup(new BigDecimal("1"), null, "dup-key")).code());
        assertTrue(a.receipt().toText().contains(a.transaction().txCode()));
        wallets.setStatus(wallet.walletId(), "SUSPENDED");
        assertEquals(ErrorCode.INVALID_STATE, fails(() -> topup(1000)).code());
    }

    // ---- thanh toán ----

    @Test
    void at12_paymentApprovedOneDebitLedgerMatches() {
        PaymentRequest r = request(120_000, "pay-12");
        var d = payments.display(r);
        assertEquals("Nhà hàng Sảnh A", d.merchantName());
        assertTrue(d.sufficientBalance());
        assertEquals(r.txCode(), d.txCode());
        // payload ký được dựng từ chính dữ liệu ghi sổ
        CanonicalPayload p = CanonicalPayload.parse(r.payloadToSign());
        assertEquals(120_000L, p.getAmountMinor());
        assertEquals("VND", p.getCurrency());
        assertEquals(r.transactionId(), p.getTransactionId());
        PaymentResult res = pay(r);
        assertEquals("APPROVED", res.status());
        assertFalse(res.duplicate());
        assertEquals(0, new BigDecimal("380000").compareTo(res.balanceAfter()));
        assertEquals(0, new BigDecimal("380000").compareTo(balance()));
        assertEquals(1, ledgerRows("type='PAYMENT' AND status='APPROVED'"));
        assertNotNull(CardFixtures.scalarString("SELECT signature_id FROM wallet_transaction WHERE transaction_id=?", r.transactionId()));
        assertEquals("VERIFIED", CardFixtures.scalarString("SELECT verify_status FROM signature_record WHERE transaction_id=? ORDER BY created_at DESC LIMIT 1", r.transactionId()));
        assertTrue(ledger.reconciliation().ok());
    }

    @Test
    void at13_insufficientBalanceDeclined() {
        PaymentResult res = pay(request(900_000, "pay-13"));
        assertEquals("DECLINED", res.status());
        assertEquals(0, new BigDecimal("500000").compareTo(balance()));
        assertEquals(1, ledgerRows("status='DECLINED'"));
        assertEquals(0, ledgerRows("status='APPROVED' AND type='PAYMENT'"));
        assertTrue(ledger.reconciliation().ok());
    }

    @Test
    void at14_sameIdempotencyKeyNeverDebitsTwice() {
        PaymentRequest r = request(100_000, "pay-14");
        PaymentResult first = pay(r);
        PaymentResult second = pay(r);
        assertEquals("APPROVED", first.status());
        assertTrue(second.duplicate());
        assertEquals(first.transactionCode(), second.transactionCode());
        assertEquals(1, ledgerRows("type='PAYMENT' AND idempotency_key='pay-14'"));
        assertEquals(0, new BigDecimal("400000").compareTo(balance()));
        assertEquals(first.transactionCode(), payments.lookup("pay-14").transactionCode());
        // yêu cầu mới, cùng khóa, cùng số tiền -> kết quả gốc; khác số tiền -> xung đột
        assertTrue(pay(request(100_000, "pay-14")).duplicate());
        assertEquals(ErrorCode.CONFLICT, fails(() -> pay(request(50_000, "pay-14"))).code());
        assertEquals(0, new BigDecimal("400000").compareTo(balance()));
    }

    @Test
    void at09_amountChangedAfterSigningRejectedNoDebit() {
        PaymentRequest r = request(100_000, "pay-09a");
        // (a) ký payload gốc rồi sửa số tiền trong payload gửi đi -> chữ ký không khớp
        CanonicalPayload tampered = CanonicalPayload.parse(r.payloadToSign()).amountMinor(1_000);
        byte[] sigOfOriginal = CardFixtures.sign(card.keyPair(), r.payloadToSign());
        PaymentResult a = payments.confirmPayment(r, tampered.build(), sigOfOriginal);
        assertEquals("REJECTED", a.status());
        // (b) kẻ tấn công ký lại payload đã sửa bằng khóa hợp lệ -> không khớp dữ liệu ghi sổ
        PaymentRequest r2 = request(100_000, "pay-09b");
        byte[] bad = CanonicalPayload.parse(r2.payloadToSign()).amountMinor(1_000).build();
        PaymentResult b = payments.confirmPayment(r2, bad, CardFixtures.sign(card.keyPair(), bad));
        assertEquals("REJECTED", b.status());
        assertEquals(0, ledgerRows("type='PAYMENT' AND status='APPROVED'"));
        assertEquals(2, ledgerRows("status='REJECTED'"));
        assertEquals(0, new BigDecimal("500000").compareTo(balance()));
        assertTrue(CardFixtures.count("SELECT count(*) FROM signature_record WHERE verify_status='REJECTED' AND transaction_id IN (?,?)",
                r.transactionId(), r2.transactionId()) >= 1);
    }

    @Test
    void revokedKeyOrBlockedCardRejected() {
        PaymentRequest r = request(100_000, "pay-rev");
        CardFixtures.exec("UPDATE card_key SET status='REVOKED', revoked_at=now() WHERE key_id=?", card.keyId());
        assertEquals("REJECTED", pay(r).status());
        assertEquals(0, new BigDecimal("500000").compareTo(balance()));
        // thẻ bị khóa: không tạo được yêu cầu mới
        CardFixtures.exec("UPDATE resident_card SET status='BLOCKED' WHERE card_id=?", card.cardId());
        assertEquals(ErrorCode.CARD_BLOCKED, fails(() -> request(1000, "pay-blk")).code());
    }

    @Test
    void at18_failureMidTransactionRollsBackEverything() {
        PaymentRequest r = request(100_000, "pay-18");
        PaymentService.setFaultHook(stage -> { if ("AFTER_LEDGER_INSERT".equals(stage)) throw new SQLException("mô phỏng mất kết nối"); });
        AppException e = fails(() -> pay(r));
        assertEquals(ErrorCode.TRANSACTION_FAILED, e.code());
        assertEquals(0, ledgerRows("idempotency_key='pay-18'"));
        assertEquals(0, new BigDecimal("500000").compareTo(balance()));
        PaymentService.setFaultHook(stage -> { if ("AFTER_BALANCE_UPDATE".equals(stage)) throw new SQLException("mô phỏng"); });
        PaymentRequest r2 = request(100_000, "pay-18");
        assertEquals(ErrorCode.TRANSACTION_FAILED, fails(() -> pay(r2)).code());
        assertEquals(0, new BigDecimal("500000").compareTo(balance()));
        assertTrue(ledger.reconciliation().ok());
        // sau khi hệ thống ổn định, thử lại cùng khóa với yêu cầu mới thì thành công đúng một lần
        PaymentService.setFaultHook(null);
        assertEquals("APPROVED", pay(request(100_000, "pay-18")).status());
        assertEquals(1, ledgerRows("type='PAYMENT' AND status='APPROVED'"));
    }

    @Test
    void at16_receptionAndFacilityCannotUseWallet() {
        for (String user : new String[]{"reception", "facility", "security"}) {
            PgTestSupport.loginAs(user, "Demo@123");
            assertEquals(ErrorCode.PERMISSION_DENIED, fails(() -> wallets.createWallet(card.residentId(), "USD")).code(), user);
            assertEquals(ErrorCode.PERMISSION_DENIED, fails(() -> wallets.search(null, null, 1, 5)).code(), user);
            assertEquals(ErrorCode.PERMISSION_DENIED, fails(() -> topup(1000)).code(), user);
            assertEquals(ErrorCode.PERMISSION_DENIED, fails(() -> request(1000, "x")).code(), user);
            assertEquals(ErrorCode.PERMISSION_DENIED, fails(() -> ledger.searchTransactions(TransactionFilter.ofWallet(wallet.walletId()), 1, 5)).code(), user);
            assertEquals(ErrorCode.PERMISSION_DENIED, fails(() -> ledger.reverse(UUID.randomUUID(), "thử")).code(), user);
        }
        PgTestSupport.logout();
        assertEquals(ErrorCode.AUTH_REQUIRED, fails(() -> wallets.search(null, null, 1, 5)).code());
    }

    // ---- sổ cái ----

    @Test
    void reversalRestoresBalanceOnceAndLedgerIsImmutable() throws Exception {
        PaymentResult paid = pay(request(120_000, "pay-rv"));
        TransactionRow rev = ledger.reverse(paid.transactionId(), "Khách hủy dịch vụ");
        assertEquals("REVERSAL", rev.type());
        assertEquals("CREDIT", rev.direction());
        assertEquals("REVERSED", rev.status());
        assertEquals(paid.transactionCode(), rev.reversesTxCode());
        assertEquals(0, new BigDecimal("500000").compareTo(balance()));
        assertEquals("APPROVED", ledger.get(paid.transactionId()).status());   // giao dịch gốc không bị sửa
        assertTrue(ledger.get(paid.transactionId()).reversed());
        assertEquals(ErrorCode.CONFLICT, fails(() -> ledger.reverse(paid.transactionId(), "đảo lần hai")).code());
        assertEquals(ErrorCode.INVALID_STATE, fails(() -> ledger.reverse(rev.transactionId(), "đảo giao dịch đảo")).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, fails(() -> ledger.reverse(paid.transactionId(), " ")).code());
        assertTrue(ledger.reconciliation().ok());
        try (var c = PgTestSupport.connection(); var st = c.createStatement()) {
            SQLException u = assertThrows(SQLException.class, () -> st.executeUpdate("UPDATE wallet_transaction SET amount = 1 WHERE tx_code = '" + paid.transactionCode() + "'"));
            assertEquals("23001", u.getSQLState());
            SQLException d = assertThrows(SQLException.class, () -> st.executeUpdate("DELETE FROM wallet_transaction WHERE tx_code = '" + paid.transactionCode() + "'"));
            assertEquals("23001", d.getSQLState());
        }
    }

    @Test
    void reversingTopupCannotMakeBalanceNegative() {
        TopupResult t = topup(100_000);
        pay(request(550_000, "pay-big"));   // còn 50.000
        assertEquals(ErrorCode.INSUFFICIENT_BALANCE, fails(() -> ledger.reverse(t.transaction().transactionId(), "nạp nhầm")).code());
        assertEquals(0, new BigDecimal("50000").compareTo(balance()));
        // giao dịch DECLINED không đảo được
        PaymentResult dec = pay(request(900_000, "pay-dec"));
        assertEquals(ErrorCode.INVALID_STATE, fails(() -> ledger.reverse(dec.transactionId(), "thử")).code());
    }

    @Test
    void searchBreadthPagingAndCsv() {
        pay(request(10_000, "pay-s1"));
        pay(request(20_000, "pay-s2"));
        assertEquals(ErrorCode.VALIDATION_ERROR, fails(() -> ledger.searchTransactions(new TransactionFilter(null, null, null, null, null, null, null), 1, 10)).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, fails(() -> ledger.searchTransactions(
                TransactionFilter.between(LocalDate.now().minusDays(1000), LocalDate.now()), 1, 10)).code());
        var all = ledger.searchTransactions(TransactionFilter.between(LocalDate.now().minusDays(7), LocalDate.now().plusDays(1)), 1, 5);
        assertTrue(all.total() >= 3);
        var mine = ledger.searchTransactions(new TransactionFilter(wallet.walletId(), null, null, "PAYMENT", "APPROVED", null, null), 1, 1);
        assertEquals(2, mine.total());
        assertEquals(1, mine.items().size());
        assertTrue(mine.items().get(0).amountText().startsWith("-"));
        assertEquals(2, ledger.searchTransactions(new TransactionFilter(null, null, mine.items().get(0).walletCode(), "TOPUP", null, null, null), 1, 10).total() + 1);
        StringWriter w = new StringWriter();
        int n = ledger.exportCsv(TransactionFilter.ofWallet(wallet.walletId()), w);
        assertEquals(3, n);
        assertEquals(4, w.toString().split("\r\n").length);
    }

    @Test
    void seedReconciliationIsClean() {
        PgTestSupport.resetData();
        PgTestSupport.loginAs("finance", "Demo@123");
        Reconciliation r = ledger.reconciliation();
        assertTrue(r.ok(), "seed phải khớp: " + r.mismatches());
        assertTrue(r.walletCount() >= 9);
        assertEquals(0, BigDecimal.ZERO.compareTo(r.totalDiff()));
    }
}
