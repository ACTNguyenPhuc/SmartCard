package com.smartresident.card;

import com.smartresident.crypto.CanonicalPayload;
import com.smartresident.crypto.Operation;
import com.smartresident.crypto.PublicKeys;
import com.smartresident.crypto.SignatureVerifier;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.testsupport.CardTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/** Thẻ ảo + CardService được kiểm thử như một applet (docs/APDU_SPEC.md v2). kdfIter = {@link CardTestSupport#KDF_ITER} (1000, chỉ cho test). */
class SimulatedCardTest {

    static final char[] PIN = "123456".toCharArray();
    static final byte[] PUK = "87654321".getBytes(StandardCharsets.US_ASCII);
    static final UUID CARD_ID = UUID.fromString("0a0b0c0d-1111-2222-3333-444455556666");
    static final UUID KEY_ID = UUID.fromString("99999999-8888-7777-6666-555544443333");

    SimulatedCardTransport sim;
    CardService svc;

    @BeforeEach
    void setUp() {
        sim = new SimulatedCardTransport((Path) null);
        sim.insertBlankCard();
        svc = new CardService(sim);
    }

    /** Payload tối thiểu hợp lệ cho thẻ: {@code 01 | 01 02 op[2]}; op = CARD_AUTH. */
    static final byte[] AUTH_PAYLOAD = {1, 1, 2, 0, 1};
    /** op = PAYMENT. */
    static final byte[] TX_PAYLOAD = {1, 1, 2, 0, 3};

    void personalize() { CardTestSupport.personalize(svc, CARD_ID, KEY_ID, PIN, PUK); }

    /** INITIALIZED -> ACTIVE (PIN vẫn là PIN mặc định, còn PIN_MUST_CHANGE). */
    void activate() {
        personalize();
        svc.setCardState(Apdu.STATE_ACTIVE, PUK.clone());
    }

    /** ACTIVE và cư dân đã đổi PIN (PIN mặc định = PIN hiện tại), phiên PIN đã đóng. */
    void activateAndChangePin() {
        activate();
        svc.verifyPin(PIN.clone());
        svc.changePin(PIN.clone());
        svc.resetSession();
    }

    static AppException fails(Runnable r, ErrorCode code) {
        AppException e = assertThrows(AppException.class, r::run);
        assertEquals(code, e.code(), e.getMessage());
        return e;
    }

    // ---------------------------------------------------------------- SELECT / giao thức thô

    @Test
    void rawProtocolBehaviour() {
        // chưa SELECT -> 6D00
        assertEquals(0x6D00, Apdu.sw(sim.transmit(Apdu.command(Apdu.INS_GET_CARD_INFO, 0, 0, null, true))));
        // SELECT sai AID -> 6A82
        byte[] bad = Apdu.selectCommand();
        bad[bad.length - 1] ^= 1;
        assertEquals(0x6A82, Apdu.sw(sim.transmit(bad)));
        assertEquals(0x9000, Apdu.sw(sim.transmit(Apdu.selectCommand())));
        // CLA sai
        byte[] cla = Apdu.command(Apdu.INS_GET_CARD_INFO, 0, 0, null, true);
        cla[0] = (byte) 0x80;
        assertEquals(0x6E00, Apdu.sw(sim.transmit(cla)));
        // INS lạ
        assertEquals(0x6D00, Apdu.sw(sim.transmit(Apdu.command(0x99, 0, 0, null, true))));
        // sai Lc
        byte[] wrongLc = {(byte) 0xB0, 0x10, 0, 0, 0x05, 1, 2};
        assertEquals(0x6700, Apdu.sw(sim.transmit(wrongLc)));
        // GET_CARD_INFO có dữ liệu thừa
        assertEquals(0x6700, Apdu.sw(sim.transmit(Apdu.command(Apdu.INS_GET_CARD_INFO, 0, 0, new byte[] {1}, true))));
    }

    @Test
    void selectFailureMapsToAppletNotSupported() {
        CardTransport t = new CardTransport() {
            public byte[] transmit(byte[] apdu) { return new byte[] {0x6A, (byte) 0x82}; }
            public boolean isCardPresent() { return true; }
            public String readerName() { return "x"; }
            public void close() { }
        };
        fails(() -> new CardService(t).getCardInfo(), ErrorCode.APPLET_NOT_SUPPORTED);
    }

    // ---------------------------------------------------------------- thẻ BLANK / INITIALIZED

    @Test
    void blankCardInfo() {
        CardInfo i = svc.getCardInfo();
        assertEquals(new UUID(0, 0), i.cardId());
        assertEquals(Apdu.STATE_BLANK, i.state());
        assertTrue(i.isBlank());
        assertEquals(3, i.pinTriesLeft());
        assertEquals(5, i.pukTriesLeft());
        assertEquals(0, i.kdfIter());
        assertFalse(i.escrowPresent());
        assertEquals(0, svc.getCardState());
        fails(svc::exportEscrow, ErrorCode.INVALID_STATE);
        fails(svc::getPublicKey, ErrorCode.NOT_FOUND);
        fails(svc::getKeyInfo, ErrorCode.NOT_FOUND);
        fails(() -> svc.verifyPin(PIN.clone()), ErrorCode.INVALID_STATE);
        fails(() -> svc.unblockPin(PUK.clone(), PIN.clone()), ErrorCode.INVALID_STATE);
        fails(() -> svc.setCardState(Apdu.STATE_ACTIVE, PUK.clone()), ErrorCode.INVALID_STATE);
    }

    @Test
    void personalizeOnlyOnce() {
        personalize();
        CardInfo i = svc.getCardInfo();
        assertEquals(CARD_ID, i.cardId());
        assertEquals(Apdu.STATE_INITIALIZED, i.state());
        assertTrue(i.pinMustChange());
        assertEquals(3, i.pinTriesLeft());
        assertEquals(5, i.pukTriesLeft());
        assertEquals(2, i.verMajor());
        assertEquals(0, i.verMinor());
        assertEquals(CardTestSupport.KDF_ITER, i.kdfIter());
        assertTrue(i.escrowPresent());
        assertEquals(Apdu.FLAG_PIN_MUST_CHANGE | Apdu.FLAG_ESCROW_PRESENT, i.flags());
        AppException e = fails(this::personalize, ErrorCode.INVALID_STATE);
        assertEquals(Apdu.SW_CONDITIONS_NOT_SATISFIED, ((CardApduException) e).sw());
        assertEquals(CARD_ID, svc.getCardInfo().cardId());
    }

    @Test
    void personalizeValidation() {
        byte[] rec = CardTestSupport.recoveryPublicRaw();
        int k = CardTestSupport.KDF_ITER;
        fails(() -> svc.personalize(CARD_ID, KEY_ID, k, "12345".toCharArray(), PUK.clone(), rec), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.personalize(CARD_ID, KEY_ID, k, "123456789".toCharArray(), PUK.clone(), rec), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.personalize(CARD_ID, KEY_ID, k, "12a456".toCharArray(), PUK.clone(), rec), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.personalize(CARD_ID, KEY_ID, k, PIN.clone(), "1234567".getBytes(), rec), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.personalize(CARD_ID, KEY_ID, k, PIN.clone(), "12345678901234567".getBytes(), rec), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.personalize(CARD_ID, KEY_ID, k, PIN.clone(), "1234567a".getBytes(), rec), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.personalize(CARD_ID, KEY_ID, 999, PIN.clone(), PUK.clone(), rec), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.personalize(CARD_ID, KEY_ID, 65536, PIN.clone(), PUK.clone(), rec), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.personalize(CARD_ID, KEY_ID, k, PIN.clone(), PUK.clone(), new byte[10]), ErrorCode.VALIDATION_ERROR);
        assertEquals(Apdu.STATE_BLANK, svc.getCardInfo().state());
        // card_id toàn 0 bị thẻ từ chối (6A80)
        AppException e = fails(() -> svc.personalize(new UUID(0, 0), KEY_ID, k, PIN.clone(), PUK.clone(), rec), ErrorCode.VALIDATION_ERROR);
        assertEquals(Apdu.SW_WRONG_DATA, ((CardApduException) e).sw());
        // khóa Recovery không phải RSA hợp lệ (modulus chẵn): thẻ từ chối 6A80 và vẫn BLANK
        byte[] evenKey = rec.clone();
        evenKey[255] &= (byte) 0xFE;
        AppException e2 = fails(() -> svc.personalize(CARD_ID, KEY_ID, k, PIN.clone(), PUK.clone(), evenKey), ErrorCode.VALIDATION_ERROR);
        assertEquals(Apdu.SW_WRONG_DATA, ((CardApduException) e2).sw());
        assertEquals(Apdu.STATE_BLANK, svc.getCardInfo().state());
    }

    @Test
    void personalizeRawRequiresStagedRecoveryKeyAndValidKdfIter() {
        svc.selectApplet();
        byte[] data = new byte[32 + 2 + 1 + 6 + 1 + 8];
        data[0] = 1; data[16] = 1;                      // card_id, key_id khác 0
        data[32] = (byte) (CardTestSupport.KDF_ITER >> 8);
        data[33] = (byte) CardTestSupport.KDF_ITER;
        data[34] = 6;
        System.arraycopy("123456".getBytes(), 0, data, 35, 6);
        data[41] = 8;
        System.arraycopy("87654321".getBytes(), 0, data, 42, 8);
        // chưa STAGE_WRITE khóa Recovery -> 6985
        assertEquals(Apdu.SW_CONDITIONS_NOT_SATISFIED, Apdu.sw(sim.transmit(Apdu.command(Apdu.INS_PERSONALIZE, 0, 0, data, false))));
        // stage lệch offset / tràn bị từ chối
        assertEquals(Apdu.SW_WRONG_DATA, Apdu.sw(sim.transmit(Apdu.command(Apdu.INS_STAGE_WRITE, 0, 5, new byte[10], false))));
        assertEquals(Apdu.SW_OK, Apdu.sw(sim.transmit(Apdu.command(Apdu.INS_STAGE_WRITE, 0, 0, new byte[200], false))));
        assertEquals(Apdu.SW_WRONG_DATA, Apdu.sw(sim.transmit(Apdu.command(Apdu.INS_STAGE_WRITE, 0, 100, new byte[10], false))));
        // stage đủ 259 byte: Lc sai -> 6700; kdfIter = 999 -> 6A80
        byte[] rec = CardTestSupport.recoveryPublicRaw();
        sim.transmit(Apdu.command(Apdu.INS_STAGE_WRITE, 0, 0, java.util.Arrays.copyOf(rec, 200), false));
        sim.transmit(Apdu.command(Apdu.INS_STAGE_WRITE, 0, 200, java.util.Arrays.copyOfRange(rec, 200, 259), false));
        assertEquals(Apdu.SW_WRONG_LENGTH, Apdu.sw(sim.transmit(Apdu.command(Apdu.INS_PERSONALIZE, 0, 0, new byte[10], false))));
        data[32] = (byte) (999 >> 8);
        data[33] = (byte) 999;
        assertEquals(Apdu.SW_WRONG_DATA, Apdu.sw(sim.transmit(Apdu.command(Apdu.INS_PERSONALIZE, 0, 0, data, false))));
        assertEquals(Apdu.STATE_BLANK, svc.getCardInfo().state());
        data[32] = (byte) (CardTestSupport.KDF_ITER >> 8);
        data[33] = (byte) CardTestSupport.KDF_ITER;
        // APDU_SPEC 6b.3: mọi lỗi xóa stage -> PERSONALIZE kế tiếp (dữ liệu đúng) vẫn 6985 cho tới khi STAGE_WRITE lại
        assertEquals(Apdu.SW_CONDITIONS_NOT_SATISFIED, Apdu.sw(sim.transmit(Apdu.command(Apdu.INS_PERSONALIZE, 0, 0, data, false))));
        sim.transmit(Apdu.command(Apdu.INS_STAGE_WRITE, 0, 0, java.util.Arrays.copyOf(rec, 200), false));
        sim.transmit(Apdu.command(Apdu.INS_STAGE_WRITE, 0, 200, java.util.Arrays.copyOfRange(rec, 200, 259), false));
        assertEquals(Apdu.SW_OK, Apdu.sw(sim.transmit(Apdu.command(Apdu.INS_PERSONALIZE, 0, 0, data, false))));
        assertEquals(Apdu.STATE_INITIALIZED, svc.getCardInfo().state());
        // stage đã bị xóa sau PERSONALIZE
        assertEquals(Apdu.SW_CONDITIONS_NOT_SATISFIED, Apdu.sw(sim.transmit(Apdu.command(Apdu.INS_PERSONALIZE, 0, 0, data, false))));
    }

    // ---------------------------------------------------------------- PIN

    @Test
    void pinCorrectDoesNotConsumeTries_AT04() {
        personalize();
        svc.verifyPin(PIN.clone());
        assertEquals(3, svc.getCardInfo().pinTriesLeft());
        svc.verifyPin(PIN.clone());
        assertEquals(3, svc.getCardInfo().pinTriesLeft());
    }

    @Test
    void wrongPinCountsDownThenBlocks_AT05() {
        personalize();
        char[] wrong = "000000".toCharArray();
        AppException e1 = fails(() -> svc.verifyPin(wrong.clone()), ErrorCode.PIN_INVALID);
        assertEquals(2, e1.retriesLeft());
        AppException e2 = fails(() -> svc.verifyPin(wrong.clone()), ErrorCode.PIN_INVALID);
        assertEquals(1, e2.retriesLeft());
        assertEquals(1, svc.getCardInfo().pinTriesLeft());
        AppException e3 = fails(() -> svc.verifyPin(wrong.clone()), ErrorCode.PIN_BLOCKED);
        assertEquals(0, e3.retriesLeft());
        // đúng PIN cũng không được nữa
        fails(() -> svc.verifyPin(PIN.clone()), ErrorCode.PIN_BLOCKED);
        assertEquals(0, svc.getCardInfo().pinTriesLeft());
    }

    @Test
    void correctPinResetsCounter() {
        personalize();
        fails(() -> svc.verifyPin("000000".toCharArray()), ErrorCode.PIN_INVALID);
        svc.verifyPin(PIN.clone());
        assertEquals(3, svc.getCardInfo().pinTriesLeft());
    }

    @Test
    void pinFormatRejectedWithoutConsumingTries() {
        personalize();
        fails(() -> svc.verifyPin("123".toCharArray()), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.verifyPin("12345a".toCharArray()), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.verifyPin(null), ErrorCode.VALIDATION_ERROR);
        // PIN dài sai gửi thẳng -> 6700, không trừ lượt
        byte[] raw = {6, '1', '2'};
        svc.selectApplet();
        byte[] r = sim.transmit(Apdu.command(Apdu.INS_VERIFY_PIN, 0, 0, raw, false));
        assertEquals(Apdu.SW_WRONG_LENGTH, Apdu.sw(r));
        assertEquals(3, svc.getCardInfo().pinTriesLeft());
    }

    @Test
    void pukUnblocksPin() {
        personalize();
        for (int i = 0; i < 3; i++) {
            try { svc.verifyPin("999999".toCharArray()); } catch (AppException ignored) { }
        }
        fails(() -> svc.verifyPin(PIN.clone()), ErrorCode.PIN_BLOCKED);
        // PUK sai trừ lượt PUK
        AppException e = fails(() -> svc.unblockPin("00000000".getBytes(), "654321".toCharArray()), ErrorCode.PIN_INVALID);
        assertEquals(4, e.retriesLeft());
        assertTrue(e.getMessage().contains("PUK"));
        // PIN mới sai định dạng không trừ lượt PUK
        fails(() -> svc.unblockPin(PUK.clone(), "12".toCharArray()), ErrorCode.VALIDATION_ERROR);
        assertEquals(4, svc.getCardInfo().pukTriesLeft());
        svc.unblockPin(PUK.clone(), "654321".toCharArray());
        CardInfo i = svc.getCardInfo();
        assertEquals(3, i.pinTriesLeft());
        assertEquals(5, i.pukTriesLeft());
        assertFalse(i.pinMustChange());
        fails(() -> svc.verifyPin(PIN.clone()), ErrorCode.PIN_INVALID);
        svc.verifyPin("654321".toCharArray());
    }

    @Test
    void pukBlocksAfterFiveWrong() {
        personalize();
        for (int k = 4; k >= 1; k--) {
            AppException e = fails(() -> svc.unblockPin("00000000".getBytes(), PIN.clone()), ErrorCode.PIN_INVALID);
            assertEquals(k, e.retriesLeft());
        }
        fails(() -> svc.unblockPin("00000000".getBytes(), PIN.clone()), ErrorCode.PIN_BLOCKED);
        fails(() -> svc.unblockPin(PUK.clone(), PIN.clone()), ErrorCode.PIN_BLOCKED);
    }

    @Test
    void changePinClearsMustChangeFlagAndKeepsSession() {
        personalize();
        fails(() -> svc.changePin("111111".toCharArray()), ErrorCode.INVALID_STATE); // chưa verify -> 6982
        svc.verifyPin(PIN.clone());
        assertTrue(svc.getCardInfo().pinMustChange());
        fails(() -> svc.changePin("12".toCharArray()), ErrorCode.VALIDATION_ERROR);
        svc.changePin("1234567".toCharArray());
        CardInfo i = svc.getCardInfo();
        assertFalse(i.pinMustChange());
        assertTrue(i.escrowPresent(), "đổi PIN không đụng tới cờ ESCROW_PRESENT");
        // phiên PIN vẫn còn sau đổi PIN: ghi được thông tin ngay
        svc.writeInfo(new byte[] {'S', 'R', 1, 1, 1, 'A'});
        svc.setCardState(Apdu.STATE_ACTIVE, PUK.clone()); // như applet: chỉ BLOCKED hủy phiên, ACTIVE giữ phiên PIN
        assertNotNull(svc.signTransaction(TX_PAYLOAD));
        svc.resetSession();
        fails(() -> svc.signTransaction(TX_PAYLOAD), ErrorCode.INVALID_STATE);
        fails(() -> svc.verifyPin(PIN.clone()), ErrorCode.PIN_INVALID);
        svc.verifyPin("1234567".toCharArray());
    }

    @Test
    void changePinKeepsEncryptedDataReadable() {
        personalize();
        svc.verifyPin(PIN.clone());
        byte[] info = new byte[300];
        new java.util.Random(7).nextBytes(info);
        svc.writeInfo(info);
        byte[] rawBefore = svc.readInfoRaw();
        svc.changePin("1234567".toCharArray());
        svc.resetSession();
        svc.verifyPin("1234567".toCharArray());                  // PIN mới mở được DEK -> đọc lại đúng
        assertArrayEquals(info, svc.readInfo());
        assertArrayEquals(rawBefore, svc.readInfoRaw(), "đổi PIN không mã hóa lại dữ liệu");
        fails(() -> svc.verifyPin(PIN.clone()), ErrorCode.PIN_INVALID);
    }

    @Test
    void unblockPinKeepsEncryptedDataAndAllowsPuk16Digits() {
        String puk16 = "1234567890123456";
        svc.selectApplet();
        svc.personalize(CARD_ID, KEY_ID, CardTestSupport.KDF_ITER, PIN.clone(), puk16.getBytes(), CardTestSupport.recoveryPublicRaw());
        svc.verifyPin(PIN.clone());
        byte[] info = "SR\u0001-thong-tin-cu-dan-de-kiem-thu-khoi-phuc".getBytes(StandardCharsets.UTF_8);
        svc.writeInfo(info);
        byte[] rawBefore = svc.readInfoRaw();
        svc.resetSession();
        for (int i = 0; i < 3; i++) {
            try { svc.verifyPin("999999".toCharArray()); } catch (AppException ignored) { }
        }
        fails(() -> svc.verifyPin(PIN.clone()), ErrorCode.PIN_BLOCKED);
        svc.unblockPin(puk16.getBytes(), "654321".toCharArray());   // quên PIN: PUK -> MK -> W_PIN mới
        svc.verifyPin("654321".toCharArray());
        assertArrayEquals(info, svc.readInfo(), "dữ liệu cũ vẫn giải mã được sau khi mở khóa bằng PUK");
        assertArrayEquals(rawBefore, svc.readInfoRaw());
        assertFalse(svc.getCardInfo().pinMustChange(), "đặt PIN mới bằng PUK coi như đã đổi PIN");
    }

    @Test
    void resetSessionClearsPinVerified() {
        activateAndChangePin();
        svc.verifyPin(PIN.clone());
        svc.signTransaction(TX_PAYLOAD);
        svc.resetSession();
        AppException e = fails(() -> svc.signTransaction(TX_PAYLOAD), ErrorCode.INVALID_STATE);
        assertEquals(Apdu.SW_SECURITY_NOT_SATISFIED, ((CardApduException) e).sw());
        svc.resetSession(); // luôn 9000
    }

    @Test
    void sessionSurvivesChangePinButNotUnblock() {
        activate();
        svc.verifyPin(PIN.clone());
        svc.changePin("222222".toCharArray());
        svc.signTransaction(TX_PAYLOAD); // vẫn ký được: pinVerified còn, cờ PIN_MUST_CHANGE đã xóa
        svc.unblockPin(PUK.clone(), "333333".toCharArray());
        fails(() -> svc.signTransaction(TX_PAYLOAD), ErrorCode.INVALID_STATE); // 6982: phiên đã hủy
    }

    // ---------------------------------------------------------------- PIN_MUST_CHANGE (PIN mặc định công khai)

    @Test
    void pinMustChangeBlocksReadsAndTransactionSigningButNotWrites() {
        activate();
        svc.verifyPin(PIN.clone());
        assertTrue(svc.getCardInfo().pinMustChange());
        // ghi được (nhân viên cấp thẻ ghi dữ liệu bằng PIN mặc định)
        byte[] info = "SR\u0001-info".getBytes(StandardCharsets.UTF_8);
        svc.writeInfo(info);
        byte[] photo = new byte[500];
        new java.util.Random(1).nextBytes(photo);
        svc.writePhoto(photo);
        // đọc dữ liệu bị chặn (6985 -> PIN_CHANGE_REQUIRED)
        AppException e1 = fails(svc::readInfo, ErrorCode.PIN_CHANGE_REQUIRED);
        assertEquals(Apdu.SW_CONDITIONS_NOT_SATISFIED, ((CardApduException) e1).sw());
        fails(svc::readPhoto, ErrorCode.PIN_CHANGE_REQUIRED);
        // ký giao dịch bị chặn
        AppException e2 = fails(() -> svc.signTransaction(TX_PAYLOAD), ErrorCode.PIN_CHANGE_REQUIRED);
        assertEquals(Apdu.SW_CONDITIONS_NOT_SATISFIED, ((CardApduException) e2).sw());
        // SIGN_CHALLENGE (xác thực thẻ; PIN đã verify) và đọc bản mã vẫn được khi PIN_MUST_CHANGE
        assertNotNull(svc.signChallenge(AUTH_PAYLOAD));
        assertNotNull(svc.readInfoRaw());
        assertNotNull(svc.getPhotoInfo());
        // đổi PIN -> mọi thứ mở lại, dữ liệu ghi trước đó đọc được
        svc.changePin("765432".toCharArray());
        assertArrayEquals(info, svc.readInfo());
        assertArrayEquals(photo, svc.readPhoto());
        assertNotNull(svc.signTransaction(TX_PAYLOAD));
    }

    @Test
    void readsNeedPinVerifiedEvenAfterPinChange() {
        activateAndChangePin();
        svc.verifyPin(PIN.clone());
        svc.writeInfo(new byte[] {'S', 'R', 1});
        svc.resetSession();
        AppException e = fails(svc::readInfo, ErrorCode.INVALID_STATE);
        assertEquals(Apdu.SW_SECURITY_NOT_SATISFIED, ((CardApduException) e).sw());
        fails(() -> svc.writeInfo(new byte[] {1}), ErrorCode.INVALID_STATE);
    }

    // ---------------------------------------------------------------- khóa / ký

    @Test
    void keyAndFingerprint() {
        personalize();
        byte[] pub = svc.getPublicKey();
        assertEquals(259, pub.length);   // modulus 256 byte || exponent 3 byte
        assertArrayEquals(new byte[] {1, 0, 1}, java.util.Arrays.copyOfRange(pub, 256, 259));   // e = 65537
        KeyInfo ki = svc.getKeyInfo();
        assertEquals(KEY_ID, ki.keyId());
        assertEquals(Apdu.ALG_RSA2048_PSS_SHA256, ki.algorithm());
        assertEquals(3, ki.algorithm());
        assertEquals(2048, ki.keySizeBits());
        assertArrayEquals(PublicKeys.fingerprint(pub), ki.fingerprint());
        assertEquals(64, ki.fingerprintHex().length());
        assertNotNull(PublicKeys.rawToSpki(pub)); // khóa RSA-2048 hợp lệ
        // GET_PUBLIC_KEY với P1 lạ -> 6A86
        svc.selectApplet();
        assertEquals(0x6A86, Apdu.sw(sim.transmit(Apdu.command(Apdu.INS_GET_PUBLIC_KEY, 2, 0, null, true))));
    }

    @Test
    void signChallengeNeedsActiveAndVerifiedPin_RsaKeyUnlockedByPin() {
        personalize(); // INITIALIZED
        AppException e = fails(() -> svc.signChallenge(AUTH_PAYLOAD), ErrorCode.INVALID_STATE); // chưa ACTIVE: 6985 (kiểm trước PIN)
        assertEquals(Apdu.SW_CONDITIONS_NOT_SATISFIED, ((CardApduException) e).sw());
        svc.setCardState(Apdu.STATE_ACTIVE, PUK.clone());
        // KHÔNG VERIFY_PIN: khóa riêng RSA còn bọc bằng MK -> 6982
        AppException e2 = fails(() -> svc.signChallenge(AUTH_PAYLOAD), ErrorCode.INVALID_STATE);
        assertEquals(Apdu.SW_SECURITY_NOT_SATISFIED, ((CardApduException) e2).sw());
        // PIN sai vẫn 6982 (và trừ một lượt)
        fails(() -> svc.verifyPin("000000".toCharArray()), ErrorCode.PIN_INVALID);
        AppException e3 = fails(() -> svc.signChallenge(AUTH_PAYLOAD), ErrorCode.INVALID_STATE);
        assertEquals(Apdu.SW_SECURITY_NOT_SATISFIED, ((CardApduException) e3).sw());
        // PIN đúng: ký được, kể cả khi chưa đổi PIN mặc định (PIN_MUST_CHANGE vẫn bật)
        svc.verifyPin(PIN.clone());
        assertTrue(svc.getCardInfo().pinMustChange());
        byte[] sig = svc.signChallenge(AUTH_PAYLOAD);
        assertEquals(256, sig.length);
        assertTrue(SignatureVerifier.verify(PublicKeys.rawToSpki(svc.getPublicKey()), AUTH_PAYLOAD, sig));
        assertEquals(3, svc.getCardInfo().pinTriesLeft(), "PIN đúng đưa bộ đếm về 3");
        // hết phiên PIN (RESET_SESSION) -> khóa riêng bị bỏ khỏi RAM, lại 6982
        svc.resetSession();
        AppException e4 = fails(() -> svc.signChallenge(AUTH_PAYLOAD), ErrorCode.INVALID_STATE);
        assertEquals(Apdu.SW_SECURITY_NOT_SATISFIED, ((CardApduException) e4).sw());
    }

    @Test
    void rsaKeyDroppedOnEverySessionEnd() {
        activateAndChangePin();
        // rút/cắm lại thẻ và reset nguồn
        svc.verifyPin(PIN.clone());
        assertNotNull(svc.signChallenge(AUTH_PAYLOAD));
        sim.reset();
        fails(() -> svc.signChallenge(AUTH_PAYLOAD), ErrorCode.INVALID_STATE);
        svc.verifyPin(PIN.clone());
        assertNotNull(svc.signChallenge(AUTH_PAYLOAD));
        sim.removeCard();
        sim.insertCard();
        fails(() -> svc.signChallenge(AUTH_PAYLOAD), ErrorCode.INVALID_STATE);
        // SELECT lại hủy phiên
        svc.verifyPin(PIN.clone());
        sim.transmit(Apdu.selectCommand());
        assertEquals(Apdu.SW_SECURITY_NOT_SATISFIED, rawSel(Apdu.INS_SIGN_CHALLENGE, 0, 0, AUTH_PAYLOAD));
        // PIN sai giữa phiên hủy phiên đang mở
        svc.verifyPin(PIN.clone());
        fails(() -> svc.verifyPin("000000".toCharArray()), ErrorCode.PIN_INVALID);
        fails(() -> svc.signChallenge(AUTH_PAYLOAD), ErrorCode.INVALID_STATE);
        // PIN bị khóa: không ký được dù biết PIN đúng
        fails(() -> svc.verifyPin("000000".toCharArray()), ErrorCode.PIN_INVALID);
        fails(() -> svc.verifyPin("000000".toCharArray()), ErrorCode.PIN_BLOCKED);
        fails(() -> svc.verifyPin(PIN.clone()), ErrorCode.PIN_BLOCKED);
        fails(() -> svc.signChallenge(AUTH_PAYLOAD), ErrorCode.INVALID_STATE);
    }

    @Test
    void afterUnblockByPukKeyUsableOnlyAfterNewPin() {
        activateAndChangePin();
        for (int i = 0; i < 2; i++) fails(() -> svc.verifyPin("000000".toCharArray()), ErrorCode.PIN_INVALID);
        fails(() -> svc.verifyPin("000000".toCharArray()), ErrorCode.PIN_BLOCKED);
        svc.unblockPin(PUK.clone(), "654321".toCharArray());
        // UNBLOCK_PIN hủy phiên: khóa RSA chưa mở
        fails(() -> svc.signChallenge(AUTH_PAYLOAD), ErrorCode.INVALID_STATE);
        fails(() -> svc.verifyPin(PIN.clone()), ErrorCode.PIN_INVALID);   // PIN cũ không còn
        svc.verifyPin("654321".toCharArray());
        byte[] sig = svc.signChallenge(AUTH_PAYLOAD);
        assertTrue(SignatureVerifier.verify(PublicKeys.rawToSpki(svc.getPublicKey()), AUTH_PAYLOAD, sig), "cùng khóa RSA sau khi đặt lại PIN bằng PUK");
    }

    @Test
    void changePinKeepsSameRsaKeyUsable() {
        activate();
        svc.verifyPin(PIN.clone());
        svc.changePin("765432".toCharArray());
        byte[] sig1 = svc.signChallenge(AUTH_PAYLOAD);
        svc.resetSession();
        fails(() -> svc.signChallenge(AUTH_PAYLOAD), ErrorCode.INVALID_STATE);
        svc.verifyPin("765432".toCharArray());
        byte[] sig2 = svc.signChallenge(AUTH_PAYLOAD);
        byte[] spki = PublicKeys.rawToSpki(svc.getPublicKey());
        assertTrue(SignatureVerifier.verify(spki, AUTH_PAYLOAD, sig1));
        assertTrue(SignatureVerifier.verify(spki, AUTH_PAYLOAD, sig2), "đổi PIN không đổi khóa RSA (W_AUTH bọc bằng MK, không bằng KEK_PIN)");
    }

    @Test
    void signChallengeOnlyAcceptsCardAuthOperation() {
        activate();
        svc.verifyPin(PIN.clone());
        // operation PAYMENT/CARD_PRESENCE/rác: thẻ từ chối 6A80
        AppException e = fails(() -> svc.signChallenge(TX_PAYLOAD), ErrorCode.VALIDATION_ERROR);
        assertEquals(Apdu.SW_WRONG_DATA, ((CardApduException) e).sw());
        fails(() -> svc.signChallenge(new byte[] {1, 1, 2, 0, 2}), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.signChallenge(new byte[] {2, 1, 2, 0, 1}), ErrorCode.VALIDATION_ERROR);   // sai version
        fails(() -> svc.signChallenge(new byte[] {1, 2, 2, 0, 1}), ErrorCode.VALIDATION_ERROR);   // sai tag đầu
        assertNotNull(svc.signChallenge(AUTH_PAYLOAD));
    }

    @Test
    void signTransactionRequiresActivePinAndChangedPinAndTxOperation() {
        personalize(); // INITIALIZED
        svc.verifyPin(PIN.clone());
        AppException e = fails(() -> svc.signTransaction(TX_PAYLOAD), ErrorCode.INVALID_STATE); // chưa ACTIVE
        assertEquals(Apdu.SW_CONDITIONS_NOT_SATISFIED, ((CardApduException) e).sw());
        svc.setCardState(Apdu.STATE_ACTIVE, PUK.clone());
        svc.resetSession();   // ACTIVE không hủy phiên (như applet): reset thủ công -> 6982
        AppException e2 = fails(() -> svc.signTransaction(TX_PAYLOAD), ErrorCode.INVALID_STATE);
        assertEquals(Apdu.SW_SECURITY_NOT_SATISFIED, ((CardApduException) e2).sw());
        svc.verifyPin(PIN.clone());
        fails(() -> svc.signTransaction(TX_PAYLOAD), ErrorCode.PIN_CHANGE_REQUIRED);   // còn PIN mặc định
        svc.changePin(PIN.clone());
        for (int op = 3; op <= 7; op++) {
            assertNotNull(svc.signTransaction(new byte[] {1, 1, 2, 0, (byte) op}));
        }
        // operation ngoài 0003..0007 -> 6A80
        for (int op : new int[] {1, 2, 8}) {
            AppException bad = fails(() -> svc.signTransaction(new byte[] {1, 1, 2, 0, (byte) op}), ErrorCode.VALIDATION_ERROR);
            assertEquals(Apdu.SW_WRONG_DATA, ((CardApduException) bad).sw());
        }
    }

    @Test
    void signValidatesPayloadLength() {
        activateAndChangePin();
        svc.verifyPin(PIN.clone());
        fails(() -> svc.signChallenge(new byte[0]), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.signChallenge(new byte[4]), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.signChallenge(new byte[241]), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.signChallenge(null), ErrorCode.VALIDATION_ERROR);
        byte[] max = new byte[240];
        max[0] = 1; max[1] = 1; max[2] = 2; max[4] = 1;
        assertNotNull(svc.signChallenge(max));
        // thẻ cũng tự kiểm tra: gửi 241 / 4 byte thẳng -> 6700
        assertEquals(Apdu.SW_WRONG_LENGTH, Apdu.sw(sim.transmit(Apdu.command(Apdu.INS_SIGN_CHALLENGE, 0, 0, new byte[241], true))));
        assertEquals(Apdu.SW_WRONG_LENGTH, Apdu.sw(sim.transmit(Apdu.command(Apdu.INS_SIGN_CHALLENGE, 0, 0, new byte[] {1, 1, 2, 0}, true))));
    }

    @Test
    void signatureIsRsaPssVerifiableIndependently_AT09() {
        activateAndChangePin();
        svc.verifyPin(PIN.clone());
        byte[] payload = new CanonicalPayload().setOperation(Operation.PAYMENT).setCardId(CARD_ID).setKeyId(KEY_ID)
                .setNonce(new byte[16]).setTransactionId(UUID.randomUUID()).setAmountMinor(250_000).setCurrency("VND")
                .setMerchantOrServiceId("CAFE-01").setTimestampMillis(System.currentTimeMillis()).build();
        byte[] sig = svc.signTransaction(payload);
        assertEquals(256, sig.length);
        byte[] raw = svc.getPublicKey();
        byte[] spki = PublicKeys.rawToSpki(raw);
        assertTrue(SignatureVerifier.verify(spki, payload, sig));
        assertTrue(CardTestSupport.pssVerify(raw, payload, sig), "xác minh độc lập bằng JCA RSASSA-PSS (SHA-256/MGF1-SHA-256/salt 32)");
        // PSS có salt ngẫu nhiên: cùng payload cho chữ ký khác nhau nhưng đều hợp lệ
        byte[] sig2 = svc.signTransaction(payload);
        assertFalse(java.util.Arrays.equals(sig, sig2));
        assertTrue(SignatureVerifier.verify(spki, payload, sig2));
        // không phải PKCS#1 v1.5
        assertFalse(verifyPkcs1(raw, payload, sig));

        byte[] tampered = payload.clone();
        tampered[payload.length - 3] ^= 0x01;
        assertFalse(SignatureVerifier.verify(spki, tampered, sig));
        // thay số tiền
        byte[] changed = CanonicalPayload.parse(payload).setAmountMinor(1).build();
        assertFalse(SignatureVerifier.verify(spki, changed, sig));
        // chữ ký không verify bằng khóa thẻ khác
        SimulatedCardTransport sim2 = new SimulatedCardTransport((Path) null);
        sim2.insertBlankCard();
        CardService svc2 = new CardService(sim2);
        CardTestSupport.personalize(svc2, UUID.randomUUID(), UUID.randomUUID(), PIN, PUK);
        assertFalse(SignatureVerifier.verify(PublicKeys.rawToSpki(svc2.getPublicKey()), payload, sig));
    }

    private static boolean verifyPkcs1(byte[] raw, byte[] payload, byte[] sig) {
        try {
            java.security.Signature s = java.security.Signature.getInstance("SHA256withRSA");
            s.initVerify(PublicKeys.rawToPublicKey(raw));
            s.update(payload);
            return s.verify(sig);
        } catch (Exception e) {
            return false;
        }
    }

    // ---------------------------------------------------------------- SET_CARD_STATE

    @Test
    void setCardStateTransitionsAndPuk() {
        personalize();
        AppException bad = fails(() -> svc.setCardState(Apdu.STATE_ACTIVE, "00000000".getBytes()), ErrorCode.PIN_INVALID);
        assertEquals(4, bad.retriesLeft());
        fails(() -> svc.setCardState(1, PUK.clone()), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.setCardState(Apdu.STATE_ACTIVE, "123".getBytes()), ErrorCode.VALIDATION_ERROR);
        svc.setCardState(Apdu.STATE_ACTIVE, PUK.clone());
        assertEquals(Apdu.STATE_ACTIVE, svc.getCardState());
        // ACTIVE -> ACTIVE: 6985, kiểm trước PUK nên không trừ lượt
        fails(() -> svc.setCardState(Apdu.STATE_ACTIVE, "00000000".getBytes()), ErrorCode.INVALID_STATE);
        assertEquals(5, svc.getCardInfo().pukTriesLeft());
        svc.setCardState(Apdu.STATE_BLOCKED, PUK.clone());
        assertEquals(Apdu.STATE_BLOCKED, svc.getCardState());
        svc.setCardState(Apdu.STATE_ACTIVE, PUK.clone());
        assertEquals(Apdu.STATE_ACTIVE, svc.getCardState());
    }

    @Test
    void blockedCardRefusesPinAndSigning() {
        activateAndChangePin();
        svc.verifyPin(PIN.clone());
        svc.setCardState(Apdu.STATE_BLOCKED, PUK.clone());
        fails(() -> svc.verifyPin(PIN.clone()), ErrorCode.CARD_BLOCKED);
        fails(() -> svc.signChallenge(AUTH_PAYLOAD), ErrorCode.CARD_BLOCKED);
        fails(() -> svc.unblockPin(PUK.clone(), PIN.clone()), ErrorCode.CARD_BLOCKED);
    }

    @Test
    void blankCannotChangeState() {
        fails(() -> svc.setCardState(Apdu.STATE_BLOCKED, PUK.clone()), ErrorCode.INVALID_STATE);
    }

    // ---------------------------------------------------------------- thẻ rút/cắm, persist

    @Test
    void removedCardRaisesCardNotPresent() {
        personalize();
        sim.removeCard();
        fails(svc::getCardInfo, ErrorCode.CARD_NOT_PRESENT);
        assertFalse(sim.isCardPresent());
        sim.insertCard();
        assertEquals(CARD_ID, svc.getCardInfo().cardId()); // tự SELECT lại
    }

    @Test
    void reinsertDropsPinSession() {
        activateAndChangePin();
        svc.verifyPin(PIN.clone());
        sim.removeCard();
        sim.insertCard();
        fails(() -> svc.signTransaction(TX_PAYLOAD), ErrorCode.INVALID_STATE); // 6982
    }

    @Test
    void powerCycleResetDropsPinSessionButKeepsData() {
        activateAndChangePin();
        svc.verifyPin(PIN.clone());
        sim.reset();
        fails(() -> svc.signTransaction(TX_PAYLOAD), ErrorCode.INVALID_STATE);
        assertEquals(Apdu.STATE_ACTIVE, svc.getCardState());
    }

    @Test
    void persistenceSurvivesNewSimulator(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("sub").resolve("sim-card.bin");
        SimulatedCardTransport a = new SimulatedCardTransport(f);
        a.insertBlankCard();
        CardService sa = new CardService(a);
        CardTestSupport.personalize(sa, CARD_ID, KEY_ID, PIN, PUK);
        sa.setCardState(Apdu.STATE_ACTIVE, PUK.clone());
        sa.verifyPin(PIN.clone());
        byte[] infoBytes = "SR\u0001-persist".getBytes(StandardCharsets.UTF_8);
        sa.writeInfo(infoBytes);
        sa.changePin("246810".toCharArray());
        sa.resetSession();
        try { sa.verifyPin("000000".toCharArray()); } catch (AppException ignored) { }
        byte[] pub = sa.getPublicKey();
        Escrow escrow = sa.exportEscrow();
        assertTrue(Files.exists(f));

        SimulatedCardTransport b = new SimulatedCardTransport(f);
        b.insertCard();
        CardService sb = new CardService(b);
        CardInfo info = sb.getCardInfo();
        assertEquals(CARD_ID, info.cardId());
        assertEquals(Apdu.STATE_ACTIVE, info.state());
        assertEquals(2, info.pinTriesLeft());
        assertEquals(CardTestSupport.KDF_ITER, info.kdfIter());
        assertArrayEquals(pub, sb.getPublicKey());
        assertEquals(escrow, sb.exportEscrow());
        sb.verifyPin("246810".toCharArray());
        assertArrayEquals(infoBytes, sb.readInfo());
        byte[] sig = sb.signChallenge(AUTH_PAYLOAD);
        assertTrue(SignatureVerifier.verify(PublicKeys.rawToSpki(pub), AUTH_PAYLOAD, sig));

        // PIN/PUK/thông tin rõ không nằm dạng rõ trong tệp
        byte[] raw = Files.readAllBytes(f);
        assertFalse(indexOf(raw, "123456".getBytes()) >= 0);
        assertFalse(indexOf(raw, "246810".getBytes()) >= 0);
        assertFalse(indexOf(raw, PUK) >= 0);
        assertFalse(indexOf(raw, "persist".getBytes()) >= 0);
        assertNoPlainRsaPrivateKey(raw);

        // factoryReset xóa tệp
        b.factoryReset();
        assertFalse(Files.exists(f));
        assertEquals(Apdu.STATE_BLANK, new CardService(b).getCardInfo().state());
    }

    @Test
    void corruptPersistFileFallsBackToBlank(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("sim-card.bin");
        Files.write(f, new byte[] {1, 2, 3, 4, 5});
        SimulatedCardTransport a = new SimulatedCardTransport(f);
        a.insertCard();
        assertEquals(Apdu.STATE_BLANK, new CardService(a).getCardInfo().state());
        assertNotNull(a.lastPersistError());
    }

    @Test
    void oldVersionPersistFileStartsBlank(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("sim-card.bin");
        // tệp phiên bản 3 (applet v1): MAGIC "SRCS" + version 3 -> bị bỏ, thẻ BLANK
        Files.write(f, new byte[] {0x53, 0x52, 0x43, 0x53, 3, 2, 0, 3, 5, 0, 0, 0});
        SimulatedCardTransport a = new SimulatedCardTransport(f);
        a.insertCard();
        CardInfo i = new CardService(a).getCardInfo();
        assertEquals(Apdu.STATE_BLANK, i.state());
        assertEquals(2, i.verMajor());
        assertNotNull(a.lastPersistError());
    }

    @Test
    void persistCanBeDisabled(@TempDir Path dir) {
        Path f = dir.resolve("sim-card.bin");
        SimulatedCardTransport a = new SimulatedCardTransport(f);
        a.setPersistEnabled(false);
        a.insertBlankCard();
        CardTestSupport.personalize(new CardService(a), CARD_ID, KEY_ID, PIN, PUK);
        assertFalse(Files.exists(f));
        assertFalse(a.isPersistEnabled());
    }

    /** Dấu hiệu PKCS#8 của khóa RSA: {@code version 0 ‖ AlgorithmIdentifier rsaEncryption ‖ OCTET STRING}. */
    private static final byte[] PKCS8_RSA_MARK = {0x02, 0x01, 0x00, 0x30, 0x0D, 0x06, 0x09, 0x2A, (byte) 0x86, 0x48, (byte) 0x86,
            (byte) 0xF7, 0x0D, 0x01, 0x01, 0x01, 0x05, 0x00, 0x04, (byte) 0x82};

    /** Tệp thẻ ảo không được chứa khóa riêng RSA ở dạng PKCS#8 rõ (chỉ còn bản bọc W_AUTH). */
    private static void assertNoPlainRsaPrivateKey(byte[] file) {
        assertTrue(indexOf(CardTestSupport.newRsa().getPrivate().getEncoded(), PKCS8_RSA_MARK) >= 0, "đối chứng: PKCS#8 thật có dấu hiệu này");
        assertEquals(-1, indexOf(file, PKCS8_RSA_MARK), "sim-card.bin không được chứa khóa riêng RSA dạng rõ");
    }

    private static int indexOf(byte[] hay, byte[] needle) {
        outer:
        for (int i = 0; i <= hay.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (hay[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    // ---------------------------------------------------------------- AT-17 / log

    @Test
    void cardLostBetweenCommands_AT17() {
        activateAndChangePin();
        svc.verifyPin(PIN.clone());
        sim.removeCardAfterCommands(0);
        AppException e = fails(() -> svc.signTransaction(TX_PAYLOAD), ErrorCode.CARD_NOT_PRESENT);
        assertNotNull(e.correlationId());
        assertFalse(sim.isCardInserted());
        // cắm lại: phiên PIN đã mất, không có chữ ký nào được tạo
        sim.insertCard();
        fails(() -> svc.signTransaction(TX_PAYLOAD), ErrorCode.INVALID_STATE);
    }

    @Test
    void noPinOrPukInTraceLogsOrMessages() {
        List<String> trace = new ArrayList<>();
        List<String> logs = new ArrayList<>();
        Handler h = new Handler() {
            @Override public void publish(LogRecord r) { logs.add(r.getMessage() + (r.getThrown() == null ? "" : r.getThrown())); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        Logger root = Logger.getLogger("");
        root.addHandler(h);
        try {
            svc.setTrace(trace::add);
            String pin = "482915";
            String puk = "73920461";
            List<String> messages = new ArrayList<>();
            svc.personalize(CARD_ID, KEY_ID, CardTestSupport.KDF_ITER, pin.toCharArray(), puk.getBytes(), CardTestSupport.recoveryPublicRaw());
            svc.exportEscrow();
            try { svc.verifyPin("111111".toCharArray()); } catch (AppException e) { messages.add(e.userMessage()); }
            svc.verifyPin(pin.toCharArray());
            svc.changePin("556677".toCharArray());
            try { svc.unblockPin("00000000".getBytes(), "998877".toCharArray()); } catch (AppException e) { messages.add(e.userMessage()); }
            svc.unblockPin(puk.getBytes(), "998877".toCharArray());
            svc.setCardState(Apdu.STATE_ACTIVE, puk.getBytes());
            svc.verifyPin("998877".toCharArray());
            byte[] pl = "\u0001\u0001\u0002\u0000\u0003nonce-secret-bytes-123".getBytes(StandardCharsets.ISO_8859_1);
            svc.signTransaction(pl);
            String all = String.join("\n", trace) + "\n" + String.join("\n", logs) + "\n" + String.join("\n", messages);
            assertFalse(trace.isEmpty());
            for (String secret : new String[] {pin, puk, "111111", "556677", "998877", "00000000"}) {
                assertFalse(all.contains(secret), "lộ bí mật trong trace/log/message");
                // dạng hex của chuỗi ASCII
                assertFalse(all.contains(PublicKeys.format(secret.getBytes()).trim()), "lộ hex của bí mật");
            }
            assertFalse(all.contains(PublicKeys.format("nonce-secret".getBytes())));
            assertTrue(trace.stream().anyMatch(s -> s.contains("VERIFY_PIN") && s.contains("ẩn")));
            assertTrue(trace.stream().anyMatch(s -> s.contains("STAGE_WRITE") && s.contains("ẩn")), "stage chứa khóa/mkT: phải che");
            assertTrue(trace.stream().anyMatch(s -> s.contains("EXPORT_ESCROW") && s.contains("ẩn")));
        } finally {
            root.removeHandler(h);
        }
    }

    @Test
    void callerArraysAreNotRetainedByService() {
        // CardService không giữ tham chiếu PIN: gọi xong có thể xóa an toàn
        personalize();
        char[] pin = PIN.clone();
        svc.verifyPin(pin);
        java.util.Arrays.fill(pin, '\0');
        svc.verifyPin(PIN.clone());
    }

    // ---------------------------------------------------------------- APDU_SPEC 6b (quy tắc chốt khi chạy trên simulator)

    private int raw(int ins, int p1, int p2, byte[] data) {
        sim.transmit(Apdu.selectCommand());
        return Apdu.sw(sim.transmit(Apdu.command(ins, p1, p2, data, false)));
    }

    private int rawSel(int ins, int p1, int p2, byte[] data) {
        return Apdu.sw(sim.transmit(Apdu.command(ins, p1, p2, data, data == null)));
    }

    @Test
    void anyErrorWipesStageSoStageWriteMustRestartAtZero() {
        sim.transmit(Apdu.selectCommand());
        assertEquals(Apdu.SW_OK, rawSel(Apdu.INS_STAGE_WRITE, 0, 0, new byte[100]));
        // lỗi không liên quan (INS lạ, rồi PIN sai trên thẻ BLANK = 6985) xóa stage
        assertEquals(Apdu.SW_INS_NOT_SUPPORTED, rawSel(0x99, 0, 0, null));
        assertEquals(Apdu.SW_WRONG_DATA, rawSel(Apdu.INS_STAGE_WRITE, 0, 100, new byte[10]));   // stage đã rỗng: offset 100 lệch
        assertEquals(Apdu.SW_OK, rawSel(Apdu.INS_STAGE_WRITE, 0, 0, new byte[100]));
        // Lc 0 và Lc > 200 là 6700 (không phải 6A80)
        assertEquals(Apdu.SW_WRONG_LENGTH, rawSel(Apdu.INS_STAGE_WRITE, 0, 100, new byte[0]));
        // INFO_WRITE dở dang cũng bị xóa bởi lỗi 63Cx
        activateAndChangePin();
        svc.verifyPin(PIN.clone());
        sim.transmit(Apdu.selectCommand());
        svc.verifyPin(PIN.clone());
        assertEquals(Apdu.SW_OK, rawSel(Apdu.INS_INFO_WRITE, 0, 0, new byte[100]));
        assertEquals(Apdu.SW_WRONG_LENGTH, rawSel(Apdu.INS_INFO_WRITE, 0, 100, new byte[201]));
        assertEquals(Apdu.SW_WRONG_DATA, rawSel(Apdu.INS_INFO_WRITE, 0, 100, new byte[10]));   // đã bị xóa bởi lỗi 6700 trước đó
        assertEquals(Apdu.SW_OK, rawSel(Apdu.INS_INFO_WRITE, 0, 0, new byte[100]));
        byte[] wrongPin = new byte[7];
        wrongPin[0] = 6;
        System.arraycopy("000000".getBytes(), 0, wrongPin, 1, 6);
        assertEquals(0x63C2, rawSel(Apdu.INS_VERIFY_PIN, 0, 0, wrongPin));   // 63Cx xóa stage; phiên PIN cũng bị hủy
        assertEquals(Apdu.SW_SECURITY_NOT_SATISFIED, rawSel(Apdu.INS_INFO_WRITE, 0, 100, new byte[10]));
        svc.verifyPin(PIN.clone());
        assertEquals(Apdu.SW_WRONG_DATA, rawSel(Apdu.INS_INFO_WRITE, 0, 100, new byte[10]));
    }

    @Test
    void personalizeRestoreNeedsExactly575StagedBytesAndErrorOrderIsStateLcFormatStage() {
        svc.beginRestore();
        byte[] rec = CardTestSupport.recoveryPublicRaw();
        byte[] data = new byte[16 + 16 + 2 + 1 + 6 + 1 + 8];
        data[0] = 1;
        data[16] = 2;
        data[32] = (byte) (CardTestSupport.KDF_ITER >> 8);
        data[33] = (byte) CardTestSupport.KDF_ITER;
        data[34] = 6;
        System.arraycopy("123456".getBytes(), 0, data, 35, 6);
        data[41] = 8;
        System.arraycopy("87654321".getBytes(), 0, data, 42, 8);
        // thứ tự: Lc (6700) trước định dạng (6A80) trước stage (6985), kể cả khi stage còn trống
        assertEquals(Apdu.SW_WRONG_LENGTH, rawSel(Apdu.INS_PERSONALIZE_RESTORE, 0, 0, new byte[10]));
        byte[] badFormat = data.clone();
        badFormat[35] = 'x';
        assertEquals(Apdu.SW_WRONG_DATA, rawSel(Apdu.INS_PERSONALIZE_RESTORE, 0, 0, badFormat));
        byte[] shortPin = new byte[16 + 16 + 2 + 1 + 3 + 1 + 8];   // PIN 3 ký tự: đúng cấu trúc nhưng sai định dạng -> 6A80 (không phải 6700)
        shortPin[0] = 1;
        shortPin[16] = 2;
        shortPin[32] = data[32];
        shortPin[33] = data[33];
        shortPin[34] = 3;
        System.arraycopy("123".getBytes(), 0, shortPin, 35, 3);
        shortPin[38] = 8;
        System.arraycopy("87654321".getBytes(), 0, shortPin, 39, 8);
        assertEquals(Apdu.SW_WRONG_DATA, rawSel(Apdu.INS_PERSONALIZE_RESTORE, 0, 0, shortPin));
        assertEquals(Apdu.SW_CONDITIONS_NOT_SATISFIED, rawSel(Apdu.INS_PERSONALIZE_RESTORE, 0, 0, data));   // stage trống
        // stage 259 B (đủ cho PERSONALIZE) KHÔNG đủ cho RESTORE: cần đúng 575
        rawSel(Apdu.INS_STAGE_WRITE, 0, 0, java.util.Arrays.copyOf(rec, 200));
        rawSel(Apdu.INS_STAGE_WRITE, 0, 200, java.util.Arrays.copyOfRange(rec, 200, 259));
        assertEquals(Apdu.SW_CONDITIONS_NOT_SATISFIED, rawSel(Apdu.INS_PERSONALIZE_RESTORE, 0, 0, data));
        // PERSONALIZE chấp nhận stage > 259 B (576 B hợp lệ), PERSONALIZE_RESTORE từ chối 576 B
        sim.transmit(Apdu.selectCommand());
        byte[] big = new byte[576];
        System.arraycopy(rec, 0, big, 0, 259);
        for (int off = 0; off < big.length; off += 200) {
            assertEquals(Apdu.SW_OK, rawSel(Apdu.INS_STAGE_WRITE, off >> 8, off & 0xFF,
                    java.util.Arrays.copyOfRange(big, off, Math.min(off + 200, big.length))));
        }
        assertEquals(Apdu.SW_CONDITIONS_NOT_SATISFIED, rawSel(Apdu.INS_PERSONALIZE_RESTORE, 0, 0, data));
        // PERSONALIZE (thường) dùng stage 576 B được: modulus Recovery ở đầu stage
        for (int off = 0; off < big.length; off += 200) {
            rawSel(Apdu.INS_STAGE_WRITE, off >> 8, off & 0xFF, java.util.Arrays.copyOfRange(big, off, Math.min(off + 200, big.length)));
        }
        assertEquals(Apdu.SW_OK, rawSel(Apdu.INS_PERSONALIZE, 0, 0, data));
    }

    @Test
    void signOrderStatePinThenLengthThenPrefix() {
        activateAndChangePin();
        // SIGN_TRANSACTION chưa PIN: 6982 dù độ dài sai
        assertEquals(Apdu.SW_SECURITY_NOT_SATISFIED, raw(Apdu.INS_SIGN_TRANSACTION, 0, 0, new byte[3]));
        svc.verifyPin(PIN.clone());
        // đã PIN: độ dài (6700) trước tiền tố/op (6A80)
        assertEquals(Apdu.SW_WRONG_LENGTH, rawSel(Apdu.INS_SIGN_TRANSACTION, 0, 0, new byte[3]));
        svc.verifyPin(PIN.clone());
        assertEquals(Apdu.SW_WRONG_DATA, rawSel(Apdu.INS_SIGN_TRANSACTION, 0, 0, new byte[5]));       // tiền tố 00 00 00 sai
        // SIGN_CHALLENGE: như SIGN_TRANSACTION, chưa PIN thì 6982 trước mọi kiểm tra khác; rồi độ dài trước, tiền tố sau
        assertEquals(Apdu.SW_SECURITY_NOT_SATISFIED, raw(Apdu.INS_SIGN_CHALLENGE, 0, 0, new byte[4]));
        svc.verifyPin(PIN.clone());
        assertEquals(Apdu.SW_WRONG_LENGTH, rawSel(Apdu.INS_SIGN_CHALLENGE, 0, 0, new byte[4]));
        svc.verifyPin(PIN.clone());
        assertEquals(Apdu.SW_WRONG_DATA, rawSel(Apdu.INS_SIGN_CHALLENGE, 0, 0, new byte[]{1, 1, 3, 0, 1}));
    }

    @Test
    void rawObjectRulesFollowApplet() {
        activateAndChangePin();
        sim.transmit(Apdu.selectCommand());
        // OBJ_RAW_READ: P1 lạ 6A86, không cần PIN
        assertEquals(Apdu.SW_INCORRECT_P1P2, rawSel(Apdu.INS_OBJ_RAW_READ, 3, 0, new byte[] {0, 0}));
        assertEquals(Apdu.SW_NOT_FOUND, rawSel(Apdu.INS_OBJ_RAW_READ, 1, 0, new byte[] {0, 0}));
        // ghi: quyền ghi (6982) kiểm trước P1 (6A86)
        byte[] begin = new byte[10];
        begin[1] = 10;
        assertEquals(Apdu.SW_SECURITY_NOT_SATISFIED, rawSel(Apdu.INS_OBJ_RAW_BEGIN, 3, 0, begin));
        svc.verifyPin(PIN.clone());
        assertEquals(Apdu.SW_INCORRECT_P1P2, rawSel(Apdu.INS_OBJ_RAW_BEGIN, 3, 0, begin));
        svc.verifyPin(PIN.clone());
        assertEquals(Apdu.SW_INCORRECT_P1P2, rawSel(Apdu.INS_OBJ_RAW_WRITE, 0, 0, new byte[5]));
        svc.verifyPin(PIN.clone());
        assertEquals(Apdu.SW_INCORRECT_P1P2, rawSel(Apdu.INS_OBJ_RAW_COMMIT, 0, 0, null));
        // thông tin cư dân: tag8 phải là 00x8 -> 6A80
        svc.verifyPin(PIN.clone());
        byte[] withTag = begin.clone();
        withTag[2] = 1;
        assertEquals(Apdu.SW_WRONG_DATA, rawSel(Apdu.INS_OBJ_RAW_BEGIN, 1, 0, withTag));
        // OBJ_RAW_WRITE: Lc > 192 hoặc < 3 là 6700, kiểm trước trạng thái (6985)
        svc.verifyPin(PIN.clone());
        assertEquals(Apdu.SW_WRONG_LENGTH, rawSel(Apdu.INS_OBJ_RAW_WRITE, 1, 0, new byte[193]));
        svc.verifyPin(PIN.clone());
        assertEquals(Apdu.SW_WRONG_LENGTH, rawSel(Apdu.INS_OBJ_RAW_WRITE, 1, 0, new byte[2]));
        svc.verifyPin(PIN.clone());
        assertEquals(Apdu.SW_CONDITIONS_NOT_SATISFIED, rawSel(Apdu.INS_OBJ_RAW_WRITE, 1, 0, new byte[10]));   // chưa BEGIN
    }

    @Test
    void nonDigitPinIsJustAWrongPinAndNoDigitCheckOnVerify() {
        activateAndChangePin();
        sim.transmit(Apdu.selectCommand());
        byte[] p = new byte[7];
        p[0] = 6;
        System.arraycopy("12ab56".getBytes(), 0, p, 1, 6);
        assertEquals(0x63C2, rawSel(Apdu.INS_VERIFY_PIN, 0, 0, p));   // như applet: không 6A80, trừ một lượt
        assertEquals(2, svc.getCardInfo().pinTriesLeft());
    }

    @Test
    void setCardStateOrderAndSessionRules() {
        activateAndChangePin();
        svc.verifyPin(PIN.clone());
        // ACTIVE -> ACTIVE: 6985 sau khi Lc hợp lệ; Lc sai trước: 6700; P1 lạ khi Lc hợp lệ: 6A80
        sim.transmit(Apdu.selectCommand());
        byte[] puk = new byte[1 + PUK.length];
        puk[0] = (byte) PUK.length;
        System.arraycopy(PUK, 0, puk, 1, PUK.length);
        assertEquals(Apdu.SW_WRONG_LENGTH, rawSel(Apdu.INS_SET_CARD_STATE, Apdu.STATE_BLOCKED, 0, new byte[3]));
        assertEquals(Apdu.SW_WRONG_DATA, rawSel(Apdu.INS_SET_CARD_STATE, 0x7F, 0, puk));
        assertEquals(Apdu.SW_CONDITIONS_NOT_SATISFIED, rawSel(Apdu.INS_SET_CARD_STATE, Apdu.STATE_ACTIVE, 0, puk));
        // BLOCKED hủy phiên PIN
        svc.verifyPin(PIN.clone());
        svc.setCardState(Apdu.STATE_BLOCKED, PUK.clone());
        assertEquals(Apdu.SW_CONDITIONS_NOT_SATISFIED, rawSel(Apdu.INS_VERIFY_PIN, 0, 0, new byte[]{6, '1', '2', '3', '4', '5', '6'}));
    }
}
