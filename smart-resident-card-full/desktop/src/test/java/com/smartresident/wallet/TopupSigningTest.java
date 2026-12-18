package com.smartresident.wallet;

import com.smartresident.card.Apdu;
import com.smartresident.card.CardService;
import com.smartresident.card.SimulatedCardTransport;
import com.smartresident.cardauth.CardAuthFlow;
import com.smartresident.crypto.CanonicalPayload;
import com.smartresident.crypto.Operation;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.testsupport.CardFixtures;
import com.smartresident.testsupport.CardFixtures.TestCard;
import com.smartresident.testsupport.PgTestSupport;
import com.smartresident.wallet.model.TopupRequest;
import com.smartresident.wallet.model.TopupResult;
import com.smartresident.wallet.model.WalletRow;
import com.smartresident.wallet.service.TopupService;
import com.smartresident.wallet.service.WalletService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Nạp tiền phải có PIN + chữ ký RSA của thẻ chủ ví (operation TOPUP): không có chữ ký hợp lệ thì không ghi sổ. */
@ExtendWith({PgTestSupport.class, PgTestSupport.ResetEach.class})
class TopupSigningTest {

    private static final byte[] PUK = "87654321".getBytes(StandardCharsets.US_ASCII);

    private final WalletService wallets = new WalletService();
    private CardService card;
    private TestCard reg;
    private WalletRow wallet;
    private TopupService topups;

    private static char[] pin() { return "123456".toCharArray(); }

    @BeforeEach
    void setUp() {
        PgTestSupport.loginAs("finance", "Demo@123");
        SimulatedCardTransport sim = new SimulatedCardTransport((Path) null);
        sim.insertBlankCard();
        card = new CardService(sim);
        UUID cardId = UUID.randomUUID(), keyId = UUID.randomUUID();
        com.smartresident.testsupport.CardTestSupport.personalizeWithPinChanged(card, cardId, keyId, pin(), PUK.clone());
        card.setCardState(Apdu.STATE_ACTIVE, PUK.clone());
        reg = CardFixtures.registerCard(cardId, keyId, card.getPublicKey());
        wallet = wallets.createWallet(reg.residentId(), null);
        topups = new TopupService(() -> new CardAuthFlow(card));
    }

    private BigDecimal balance() { return wallets.get(wallet.walletId()).balance(); }

    private long topupRows() {
        return CardFixtures.count("SELECT count(*) FROM wallet_transaction WHERE wallet_id=? AND type='TOPUP'", wallet.walletId());
    }

    private static AppException fails(Runnable r) { return assertThrows(AppException.class, r::run); }

    @Test
    void topupWithPinSignsOnCardAndStoresVerifiedSignature() {
        TopupRequest req = topups.createTopupRequest(wallet.walletId(), new BigDecimal("300000"), "Tiền mặt tại quầy", "t-pin-1");
        char[] p = pin();
        TopupResult r = topups.confirmTopup(req, p);
        for (char c : p) assertEquals('\0', c, "PIN phải bị xóa sau khi dùng");
        assertFalse(r.duplicate());
        assertEquals(0, new BigDecimal("300000").compareTo(balance()));
        assertEquals(1, topupRows());
        String sig = CardFixtures.scalarString("SELECT signature_id FROM wallet_transaction WHERE transaction_id=?", req.transactionId());
        assertNotNull(sig, "giao dịch nạp tiền phải trỏ tới signature_record");
        assertEquals("VERIFIED", CardFixtures.scalarString(
                "SELECT verify_status FROM signature_record WHERE transaction_id=? ORDER BY created_at DESC LIMIT 1", req.transactionId()));
        assertEquals("TOPUP", CardFixtures.scalarString(
                "SELECT operation FROM signature_record WHERE transaction_id=? ORDER BY created_at DESC LIMIT 1", req.transactionId()));
        assertEquals(reg.cardId().toString(), CardFixtures.scalarString("SELECT card_id FROM wallet_transaction WHERE transaction_id=?", req.transactionId()));

        // chữ ký trên thẻ là RSA-2048/SHA-256 trên đúng payload nạp tiền
        CanonicalPayload sent = CanonicalPayload.parse(req.payloadToSign());
        assertEquals(Operation.TOPUP, sent.getOperation());
        assertEquals(300_000L, sent.getAmountMinor());
        assertEquals(TopupService.SERVICE_ID, sent.getMerchantString());
    }

    @Test
    void wrongPinDoesNotTopupAndCountsDown() {
        TopupRequest req = topups.createTopupRequest(wallet.walletId(), new BigDecimal("100000"), null, "t-pin-bad");
        AppException e = fails(() -> topups.confirmTopup(req, "000000".toCharArray()));
        assertEquals(ErrorCode.PIN_INVALID, e.code());
        assertEquals(2, e.retriesLeft());
        assertEquals(0, balance().signum());
        assertEquals(0, topupRows());
        // PIN đúng ở lần thử lại cùng yêu cầu/khóa
        assertFalse(topups.confirmTopup(req, pin()).duplicate());
        assertEquals(0, new BigDecimal("100000").compareTo(balance()));
    }

    @Test
    void retryWithSameKeyAfterSuccessDoesNotAskForSignatureOrCreditTwice() {
        TopupRequest req = topups.createTopupRequest(wallet.walletId(), new BigDecimal("50000"), null, "t-dup");
        assertFalse(topups.confirmTopup(req, pin()).duplicate());
        TopupRequest again = topups.createTopupRequest(wallet.walletId(), new BigDecimal("50000"), null, "t-dup");
        // PIN sai cũng không sao: kết quả cũ trả về trước khi cần thẻ
        assertTrue(topups.confirmTopup(again, "999999".toCharArray()).duplicate());
        assertEquals(0, new BigDecimal("50000").compareTo(balance()));
        assertEquals(1, topupRows());
    }

    @Test
    void externalSignatureMustBeValidAndOverTheSameBusinessData() {
        TopupRequest req = topups.createTopupRequest(wallet.walletId(), new BigDecimal("200000"), null, "t-ext");
        byte[] payload = req.payloadToSign();

        // chữ ký của khóa khác -> từ chối
        byte[] foreign = CardFixtures.sign(CardFixtures.newKeyPair(), payload);
        assertEquals(ErrorCode.SIGNATURE_INVALID, fails(() -> topups.confirmTopup(req, payload, foreign)).code());
        assertEquals(0, balance().signum());
        assertEquals(0, topupRows());

        // thẻ thật ký đúng payload thì chấp nhận; sửa số tiền sau khi ký thì không
        TopupRequest req2 = topups.createTopupRequest(wallet.walletId(), new BigDecimal("200000"), null, "t-ext-2");
        byte[] bigger = CanonicalPayload.parse(req2.payloadToSign()).setAmountMinor(9_000_000).build();
        card.verifyPin(pin());
        byte[] sig = card.signTransaction(bigger);
        assertThrows(AppException.class, () -> topups.confirmTopup(req2, bigger, sig));
        assertEquals(0, balance().signum());
        assertEquals(0, topupRows());
    }

    @Test
    void walletOwnerWithoutActiveCardCannotBeToppedUp() {
        CardFixtures.exec("UPDATE resident_card SET status='BLOCKED' WHERE card_id=?", reg.cardId());
        assertEquals(ErrorCode.CARD_BLOCKED, fails(() -> topups.createTopupRequest(wallet.walletId(), BigDecimal.TEN, null, "t-blocked")).code());
        CardFixtures.exec("UPDATE resident_card SET status='REVOKED' WHERE card_id=?", reg.cardId());
        assertEquals(ErrorCode.CARD_REVOKED, fails(() -> topups.createTopupRequest(wallet.walletId(), BigDecimal.TEN, null, "t-revoked")).code());
        assertEquals(0, topupRows());
    }

    @Test
    void methodMustFitInSignedReference() {
        String longMethod = "ễ".repeat(20);   // 20 ký tự nhưng 60 byte UTF-8
        assertEquals(ErrorCode.VALIDATION_ERROR,
                fails(() -> topups.createTopupRequest(wallet.walletId(), BigDecimal.TEN, longMethod, "t-long")).code());
    }
}
