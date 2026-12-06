package com.smartresident.card;

import com.smartresident.crypto.CanonicalPayload;
import com.smartresident.crypto.Operation;
import com.smartresident.crypto.PublicKeys;
import com.smartresident.crypto.SignatureVerifier;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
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

/** Thẻ ảo + CardService được kiểm thử như một applet (APDU_SPEC). */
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

    void personalize() { svc.personalize(CARD_ID, KEY_ID, PIN.clone(), PUK.clone()); }

    void activate() {
        personalize();
        svc.setCardState(Apdu.STATE_ACTIVE, PUK.clone());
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
        assertEquals(0, svc.getCardState());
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
        assertEquals(1, i.verMajor());
        AppException e = fails(this::personalize, ErrorCode.INVALID_STATE);
        assertEquals(Apdu.SW_CONDITIONS_NOT_SATISFIED, ((CardApduException) e).sw());
        assertEquals(CARD_ID, svc.getCardInfo().cardId());
    }

    @Test
    void personalizeValidation() {
        fails(() -> svc.personalize(CARD_ID, KEY_ID, "12345".toCharArray(), PUK.clone()), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.personalize(CARD_ID, KEY_ID, "123456789".toCharArray(), PUK.clone()), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.personalize(CARD_ID, KEY_ID, "12a456".toCharArray(), PUK.clone()), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.personalize(CARD_ID, KEY_ID, PIN.clone(), "1234567".getBytes()), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.personalize(CARD_ID, KEY_ID, PIN.clone(), "1234567a".getBytes()), ErrorCode.VALIDATION_ERROR);
        assertEquals(Apdu.STATE_BLANK, svc.getCardInfo().state());
        // card_id toàn 0 bị thẻ từ chối (6A80)
        AppException e = fails(() -> svc.personalize(new UUID(0, 0), KEY_ID, PIN.clone(), PUK.clone()), ErrorCode.VALIDATION_ERROR);
        assertEquals(Apdu.SW_WRONG_DATA, ((CardApduException) e).sw());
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
        assertFalse(svc.getCardInfo().pinMustChange());
        // phiên PIN vẫn còn sau đổi PIN
        svc.setCardState(Apdu.STATE_ACTIVE, PUK.clone()); // đổi trạng thái hủy phiên
        fails(() -> svc.signChallenge(new byte[] {1, 2}), ErrorCode.INVALID_STATE);
        svc.resetSession();
        fails(() -> svc.verifyPin(PIN.clone()), ErrorCode.PIN_INVALID);
        svc.verifyPin("1234567".toCharArray());
    }

    @Test
    void sessionSurvivesChangePinButNotUnblock() {
        activate();
        svc.verifyPin(PIN.clone());
        svc.changePin("222222".toCharArray());
        svc.signChallenge(new byte[] {1}); // vẫn ký được: pinVerified còn
        svc.unblockPin(PUK.clone(), "333333".toCharArray());
        fails(() -> svc.signChallenge(new byte[] {1}), ErrorCode.INVALID_STATE); // 6982: phiên đã hủy
    }

    @Test
    void resetSessionClearsPinVerified() {
        activate();
        svc.verifyPin(PIN.clone());
        svc.signChallenge(new byte[] {1});
        svc.resetSession();
        AppException e = fails(() -> svc.signChallenge(new byte[] {1}), ErrorCode.INVALID_STATE);
        assertEquals(Apdu.SW_SECURITY_NOT_SATISFIED, ((CardApduException) e).sw());
        svc.resetSession(); // luôn 9000
    }

    // ---------------------------------------------------------------- khóa / ký

    @Test
    void keyAndFingerprint() {
        personalize();
        byte[] pub = svc.getPublicKey();
        assertEquals(65, pub.length);
        assertEquals(4, pub[0]);
        KeyInfo ki = svc.getKeyInfo();
        assertEquals(KEY_ID, ki.keyId());
        assertEquals(1, ki.algorithm());
        assertEquals(256, ki.keySizeBits());
        assertArrayEquals(PublicKeys.fingerprint(pub), ki.fingerprint());
        assertEquals(64, ki.fingerprintHex().length());
        assertNotNull(PublicKeys.rawPointToSpki(pub)); // điểm hợp lệ trên P-256
    }

    @Test
    void signRequiresActiveAndPin() {
        personalize(); // INITIALIZED
        byte[] payload = new byte[] {1, 2, 3};
        svc.verifyPin(PIN.clone());
        AppException e = fails(() -> svc.signChallenge(payload), ErrorCode.INVALID_STATE); // chưa ACTIVE
        assertEquals(Apdu.SW_CONDITIONS_NOT_SATISFIED, ((CardApduException) e).sw());
        svc.setCardState(Apdu.STATE_ACTIVE, PUK.clone());
        // đổi trạng thái hủy phiên PIN -> 6982
        AppException e2 = fails(() -> svc.signChallenge(payload), ErrorCode.INVALID_STATE);
        assertEquals(Apdu.SW_SECURITY_NOT_SATISFIED, ((CardApduException) e2).sw());
        svc.verifyPin(PIN.clone());
        assertNotNull(svc.signChallenge(payload));
        assertNotNull(svc.signTransaction(payload));
    }

    @Test
    void signValidatesPayloadLength() {
        activate();
        svc.verifyPin(PIN.clone());
        fails(() -> svc.signChallenge(new byte[0]), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.signChallenge(new byte[241]), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.signChallenge(null), ErrorCode.VALIDATION_ERROR);
        assertNotNull(svc.signChallenge(new byte[240]));
        // thẻ cũng tự kiểm tra: gửi 241 byte thẳng -> 6700
        byte[] r = sim.transmit(Apdu.command(Apdu.INS_SIGN_CHALLENGE, 0, 0, new byte[241], true));
        assertEquals(Apdu.SW_WRONG_LENGTH, Apdu.sw(r));
    }

    @Test
    void signingIsAllowedWhilePinMustChangeFlagSet() {
        activate();
        assertTrue(svc.getCardInfo().pinMustChange());
        svc.verifyPin(PIN.clone());
        assertNotNull(svc.signChallenge(new byte[] {9})); // việc ép đổi PIN là của desktop, không phải thẻ
    }

    @Test
    void signatureVerifiesWithPublicKeyFromCard_AT09() {
        activate();
        svc.verifyPin(PIN.clone());
        byte[] payload = new CanonicalPayload().setOperation(Operation.PAYMENT).setCardId(CARD_ID).setKeyId(KEY_ID)
                .setNonce(new byte[16]).setTransactionId(UUID.randomUUID()).setAmountMinor(250_000).setCurrency("VND")
                .setMerchantOrServiceId("CAFE-01").setTimestampMillis(System.currentTimeMillis()).build();
        byte[] sig = svc.signTransaction(payload);
        assertTrue(sig.length <= 72);
        byte[] spki = PublicKeys.rawPointToSpki(svc.getPublicKey());
        assertTrue(SignatureVerifier.verify(spki, payload, sig));

        byte[] tampered = payload.clone();
        tampered[payload.length - 3] ^= 0x01;
        assertFalse(SignatureVerifier.verify(spki, tampered, sig));
        // thay số tiền
        byte[] changed = CanonicalPayload.parse(payload).setAmountMinor(1).build();
        assertFalse(SignatureVerifier.verify(spki, changed, sig));
        // chữ ký của challenge không verify bằng khóa thẻ khác
        SimulatedCardTransport sim2 = new SimulatedCardTransport((Path) null);
        sim2.insertBlankCard();
        CardService svc2 = new CardService(sim2);
        svc2.personalize(UUID.randomUUID(), UUID.randomUUID(), PIN.clone(), PUK.clone());
        assertFalse(SignatureVerifier.verify(PublicKeys.rawPointToSpki(svc2.getPublicKey()), payload, sig));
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
        activate();
        svc.verifyPin(PIN.clone());
        svc.setCardState(Apdu.STATE_BLOCKED, PUK.clone());
        fails(() -> svc.verifyPin(PIN.clone()), ErrorCode.CARD_BLOCKED);
        fails(() -> svc.signChallenge(new byte[] {1}), ErrorCode.CARD_BLOCKED);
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
        activate();
        svc.verifyPin(PIN.clone());
        sim.removeCard();
        sim.insertCard();
        fails(() -> svc.signChallenge(new byte[] {1}), ErrorCode.INVALID_STATE); // 6982
    }

    @Test
    void powerCycleResetDropsPinSessionButKeepsData() {
        activate();
        svc.verifyPin(PIN.clone());
        sim.reset();
        fails(() -> svc.signChallenge(new byte[] {1}), ErrorCode.INVALID_STATE);
        assertEquals(Apdu.STATE_ACTIVE, svc.getCardState());
    }

    @Test
    void persistenceSurvivesNewSimulator(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("sub").resolve("sim-card.bin");
        SimulatedCardTransport a = new SimulatedCardTransport(f);
        a.insertBlankCard();
        CardService sa = new CardService(a);
        sa.personalize(CARD_ID, KEY_ID, PIN.clone(), PUK.clone());
        sa.setCardState(Apdu.STATE_ACTIVE, PUK.clone());
        try { sa.verifyPin("000000".toCharArray()); } catch (AppException ignored) { }
        byte[] pub = sa.getPublicKey();
        assertTrue(Files.exists(f));

        SimulatedCardTransport b = new SimulatedCardTransport(f);
        b.insertCard();
        CardService sb = new CardService(b);
        CardInfo info = sb.getCardInfo();
        assertEquals(CARD_ID, info.cardId());
        assertEquals(Apdu.STATE_ACTIVE, info.state());
        assertEquals(2, info.pinTriesLeft());
        assertArrayEquals(pub, sb.getPublicKey());
        sb.verifyPin(PIN.clone());
        byte[] payload = {1, 2, 3, 4};
        byte[] sig = sb.signChallenge(payload);
        assertTrue(SignatureVerifier.verify(PublicKeys.rawPointToSpki(pub), payload, sig));

        // PIN/khóa riêng không nằm dạng rõ trong tệp
        byte[] raw = Files.readAllBytes(f);
        assertFalse(indexOf(raw, "123456".getBytes()) >= 0);
        assertFalse(indexOf(raw, PUK) >= 0);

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
    void persistCanBeDisabled(@TempDir Path dir) {
        Path f = dir.resolve("sim-card.bin");
        SimulatedCardTransport a = new SimulatedCardTransport(f);
        a.setPersistEnabled(false);
        a.insertBlankCard();
        new CardService(a).personalize(CARD_ID, KEY_ID, PIN.clone(), PUK.clone());
        assertFalse(Files.exists(f));
        assertFalse(a.isPersistEnabled());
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
        activate();
        svc.verifyPin(PIN.clone());
        sim.removeCardAfterCommands(0);
        AppException e = fails(() -> svc.signChallenge(new byte[] {1, 2}), ErrorCode.CARD_NOT_PRESENT);
        assertNotNull(e.correlationId());
        assertFalse(sim.isCardInserted());
        // cắm lại: phiên PIN đã mất, không có chữ ký nào được tạo
        sim.insertCard();
        fails(() -> svc.signChallenge(new byte[] {1, 2}), ErrorCode.INVALID_STATE);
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
            svc.personalize(CARD_ID, KEY_ID, pin.toCharArray(), puk.getBytes());
            try { svc.verifyPin("111111".toCharArray()); } catch (AppException e) { messages.add(e.userMessage()); }
            svc.verifyPin(pin.toCharArray());
            svc.changePin("556677".toCharArray());
            try { svc.unblockPin("00000000".getBytes(), "998877".toCharArray()); } catch (AppException e) { messages.add(e.userMessage()); }
            svc.unblockPin(puk.getBytes(), "998877".toCharArray());
            svc.setCardState(Apdu.STATE_ACTIVE, puk.getBytes());
            svc.verifyPin("998877".toCharArray());
            svc.signChallenge("nonce-secret-bytes-123".getBytes());
            String all = String.join("\n", trace) + "\n" + String.join("\n", logs) + "\n" + String.join("\n", messages);
            assertFalse(trace.isEmpty());
            for (String secret : new String[] {pin, puk, "111111", "556677", "998877", "00000000"}) {
                assertFalse(all.contains(secret), "lộ bí mật trong trace/log/message");
                // dạng hex của chuỗi ASCII
                assertFalse(all.contains(PublicKeys.format(secret.getBytes()).trim()), "lộ hex của bí mật");
            }
            assertFalse(all.contains(PublicKeys.format("nonce-secret".getBytes())));
            assertTrue(trace.stream().anyMatch(s -> s.contains("VERIFY_PIN") && s.contains("ẩn")));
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
}
