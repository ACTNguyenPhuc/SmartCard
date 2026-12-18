package com.smartresident.card;

import com.smartresident.crypto.PublicKeys;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.testsupport.CardTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Cây khóa và khôi phục (docs/KEY_MANAGEMENT.md) kiểm bằng cài đặt ĐỘC LẬP ở phía test ({@link CardTestSupport}): giải W_recovery bằng khóa
 * Recovery, mở W_DEK bằng MK, giải mã bản sao lưu đối tượng theo spec, dựng bản mã phía "backend" cho thẻ nhận, khôi phục sang thẻ mới.
 * kdfIter của test = {@link CardTestSupport#KDF_ITER} (1000).
 */
class CardKeyRecoveryTest {

    static final char[] DEFAULT_PIN = "123456".toCharArray();
    static final char[] PIN = "482916".toCharArray();
    static final byte[] PUK = "87654321".getBytes(StandardCharsets.US_ASCII);
    static final UUID CARD_A = UUID.fromString("0a0b0c0d-1111-2222-3333-444455556666");
    static final UUID KEY_A = UUID.fromString("99999999-8888-7777-6666-555544443333");
    static final byte[] AUTH_PAYLOAD = {1, 1, 2, 0, 1};

    final KeyPair recovery = CardTestSupport.recoveryKeyPair();
    SimulatedCardTransport simA;
    CardService a;

    @BeforeEach
    void setUp() {
        simA = new SimulatedCardTransport((Path) null);
        simA.insertBlankCard();
        a = new CardService(simA);
    }

    static AppException fails(Runnable r, ErrorCode code) {
        AppException e = assertThrows(AppException.class, r::run);
        assertEquals(code, e.code(), e.getMessage());
        return e;
    }

    /** Thẻ A: cấp phát, ACTIVE, cư dân đã đổi PIN thành PIN; phiên PIN đang mở. */
    void issueA() {
        CardTestSupport.personalize(a, CARD_A, KEY_A, DEFAULT_PIN, PUK);
        a.setCardState(Apdu.STATE_ACTIVE, PUK.clone());
        a.verifyPin(DEFAULT_PIN.clone());
        a.changePin(PIN.clone());
    }

    byte[] mkOf(Escrow e) { return CardTestSupport.oaepDecrypt(recovery.getPrivate(), e.wRecovery()); }

    byte[] dekOf(Escrow e) { return CardTestSupport.unwrap(mkOf(e), e.wDek(), "SRC.DEK"); }

    static byte[] random(int n, long seed) {
        byte[] b = new byte[n];
        new Random(seed).nextBytes(b);
        return b;
    }

    // ---------------------------------------------------------------- escrow đúng spec

    @Test
    void escrowIsDecryptableByRecoveryKeyAndDekByMk() {
        CardTestSupport.personalize(a, CARD_A, KEY_A, DEFAULT_PIN, PUK);
        Escrow e = a.exportEscrow();                                   // không cần PIN
        assertEquals(256, e.wRecovery().length);
        assertEquals(60, e.wDek().length);
        byte[] mk = mkOf(e);
        assertEquals(32, mk.length);
        byte[] dek = CardTestSupport.unwrap(mk, e.wDek(), "SRC.DEK");
        assertEquals(32, dek.length);
        assertFalse(Arrays.equals(mk, dek), "MK và DEK là hai khóa độc lập");
        // AAD sai thì không mở được (nhãn gắn ngữ cảnh)
        assertThrows(IllegalStateException.class, () -> CardTestSupport.unwrap(mk, e.wDek(), "SRC.MK.PIN"));
        // xuất lại cho kết quả giống hệt
        assertEquals(e, a.exportEscrow());
        // thẻ khác có MK/DEK khác
        SimulatedCardTransport s2 = new SimulatedCardTransport((Path) null);
        s2.insertBlankCard();
        CardService b = new CardService(s2);
        CardTestSupport.personalize(b, UUID.randomUUID(), UUID.randomUUID(), DEFAULT_PIN, PUK);
        assertFalse(Arrays.equals(mk, mkOf(b.exportEscrow())));
        // escrow chỉ chứa bản mã: không có private key RSA xác thực (không xuất được) và không chứa MK/DEK rõ
        byte[] all = concat(e.wRecovery(), e.wDek());
        assertFalse(indexOf(all, mk) >= 0 || indexOf(all, dek) >= 0);
    }

    @Test
    void changePinAndUnblockPinKeepEscrowAndDek() {
        issueA();
        Escrow before = a.exportEscrow();
        byte[] dek = dekOf(before);
        a.changePin("135790".toCharArray());
        assertEquals(before, a.exportEscrow(), "đổi PIN chỉ ghi lại W_PIN: MK/DEK/W_DEK/W_recovery không đổi");
        a.resetSession();
        a.unblockPin(PUK.clone(), "246801".toCharArray());
        Escrow after = a.exportEscrow();
        assertEquals(before, after);
        assertArrayEquals(dek, dekOf(after));
    }

    @Test
    void authKeyIsIndependentOfEncryptionKeys() {
        CardTestSupport.personalize(a, CARD_A, KEY_A, DEFAULT_PIN, PUK);
        byte[] pub = a.getPublicKey();
        Escrow e = a.exportEscrow();
        // khóa RSA xác thực chỉ là public trên thẻ; MK/DEK không suy ra từ nó và ngược lại
        assertFalse(indexOf(concat(e.wRecovery(), e.wDek()), Arrays.copyOf(pub, 16)) >= 0);
        // personalize hai thẻ: khóa RSA khác nhau hoàn toàn, MK khác nhau
        SimulatedCardTransport s2 = new SimulatedCardTransport((Path) null);
        s2.insertBlankCard();
        CardService b = new CardService(s2);
        CardTestSupport.personalize(b, UUID.randomUUID(), UUID.randomUUID(), DEFAULT_PIN, PUK);
        assertFalse(Arrays.equals(pub, b.getPublicKey()));
    }

    // ---------------------------------------------------------------- bản mã đối tượng: sao lưu theo spec

    @Test
    void objectBackupsDecryptIndependentlyWithDekFromEscrow() throws Exception {
        issueA();
        byte[] dek = dekOf(a.exportEscrow());
        byte[] info = random(300, 1);          // 2 khối (192 + 108)
        byte[] photo = random(1000, 2);        // 6 khối (5×192 + 40)
        a.writeInfo(info);
        a.writePhoto(photo);

        ObjectBackup bi = a.readObjectRaw(Apdu.OBJ_INFO);
        ObjectBackup bp = a.readObjectRaw(Apdu.OBJ_PHOTO);
        assertEquals(8 + 300 + 16 * 2, bi.raw().length);
        assertEquals(8 + 1000 + 16 * 6, bp.raw().length);
        assertEquals(Apdu.objectStorageSize(300), bi.raw().length);
        assertArrayEquals(new byte[8], bi.tag8(), "thông tin cư dân: tag8 luôn 00×8");
        assertArrayEquals(Arrays.copyOf(MessageDigest.getInstance("SHA-256").digest(photo), 8), bp.tag8());
        assertEquals(300, bi.len());
        assertEquals(1000, bp.len());
        // giải mã độc lập (không dùng thẻ) bằng DEK lấy từ escrow
        assertArrayEquals(info, CardTestSupport.decryptObject(dek, bi));
        assertArrayEquals(photo, CardTestSupport.decryptObject(dek, bp));
        // bản mã không chứa bản rõ
        assertTrue(indexOf(bi.raw(), Arrays.copyOf(info, 32)) < 0);
        // đọc bản mã không cần PIN
        a.resetSession();
        assertEquals(bi, a.readObjectRaw(Apdu.OBJ_INFO));
        assertArrayEquals(bi.raw(), a.readInfoRaw());
        // sửa một bit của bản mã -> kiểm tag GCM phía test cũng thất bại
        byte[] bad = bi.raw().clone();
        bad[20] ^= 1;
        ObjectBackup tampered = new ObjectBackup(Apdu.OBJ_INFO, bi.len(), bi.tag8(), bad);
        assertThrows(IllegalStateException.class, () -> CardTestSupport.decryptObject(dek, tampered));
    }

    @Test
    void cardAcceptsBackendEncryptedObjectsBuiltFromTheSpec() {
        issueA();
        byte[] dek = dekOf(a.exportEscrow());
        byte[] photo = random(1500, 3);
        byte[] info = random(450, 4);
        // "backend" tự mã hóa theo spec rồi nạp cho thẻ: thẻ giải mã và kiểm tag bằng DEK của chính nó
        a.writeObjectRaw(CardTestSupport.encryptObject(dek, Apdu.OBJ_PHOTO, photo));
        a.writeObjectRaw(CardTestSupport.encryptObject(dek, Apdu.OBJ_INFO, info));
        assertArrayEquals(photo, a.readPhoto());
        assertArrayEquals(info, a.readInfo());
        assertEquals(1500, a.getPhotoInfo().length());
        assertTrue(a.getInfoStatus().present());
    }

    @Test
    void cardRejectsTamperedOrForeignBackups() {
        issueA();
        byte[] dek = dekOf(a.exportEscrow());
        byte[] photo = random(700, 5);
        ObjectBackup good = CardTestSupport.encryptObject(dek, Apdu.OBJ_PHOTO, photo);
        a.writeObjectRaw(good);
        assertArrayEquals(photo, a.readPhoto());

        // bit lật ở bản mã -> tag GCM sai -> 6A80, ảnh cũ bị bỏ
        byte[] raw = good.raw().clone();
        raw[100] ^= 0x01;
        AppException e = fails(() -> a.writeObjectRaw(new ObjectBackup(Apdu.OBJ_PHOTO, good.len(), good.tag8(), raw)), ErrorCode.CARD_ERROR);
        assertEquals(Apdu.SW_WRONG_DATA, ((CardApduException) e).sw());
        assertFalse(a.getPhotoInfo().hasPhoto(), "đối tượng lỗi bị bỏ, không để dữ liệu dở");
        // bản mã của thẻ/DEK khác -> bị từ chối
        byte[] foreignDek = random(32, 99);
        fails(() -> a.writeObjectRaw(CardTestSupport.encryptObject(foreignDek, Apdu.OBJ_PHOTO, photo)), ErrorCode.CARD_ERROR);
        // tag8 sai (không khớp AAD + SHA-256) -> từ chối
        byte[] wrongTag = good.tag8().clone();
        wrongTag[0] ^= 1;
        fails(() -> a.writeObjectRaw(new ObjectBackup(Apdu.OBJ_PHOTO, good.len(), wrongTag, good.raw())), ErrorCode.CARD_ERROR);
        // đảo thứ tự hai khối -> từ chối (AAD gắn chỉ số khối)
        byte[] swapped = good.raw().clone();
        System.arraycopy(good.raw(), 8 + 208, swapped, 8, 208);
        System.arraycopy(good.raw(), 8, swapped, 8 + 208, 208);
        fails(() -> a.writeObjectRaw(new ObjectBackup(Apdu.OBJ_PHOTO, good.len(), good.tag8(), swapped)), ErrorCode.CARD_ERROR);
        // khai len khác với len đã mã hóa -> AAD/độ dài khối không khớp
        int len2 = good.len() - 1;
        fails(() -> a.writeObjectRaw(new ObjectBackup(Apdu.OBJ_PHOTO, len2, good.tag8(), Arrays.copyOf(good.raw(), Apdu.objectStorageSize(len2)))),
                ErrorCode.CARD_ERROR);
        // ảnh bản rõ đúng nhưng tag8 khai khác SHA-256: tự dựng bản mã với tag8 sai -> GCM đạt, SHA-256 không khớp -> từ chối
        byte[] bogusTag = new byte[8];
        ObjectBackup liar = CardTestSupport.encryptObject(dek, Apdu.OBJ_PHOTO, photo);
        // bản mã được dựng với tag8 đúng; nạp với tag8 = 00×8 làm AAD khác -> từ chối
        fails(() -> a.writeObjectRaw(new ObjectBackup(Apdu.OBJ_PHOTO, liar.len(), bogusTag, liar.raw())), ErrorCode.CARD_ERROR);
        // thẻ vẫn nhận bản đúng sau các lần từ chối
        a.writeObjectRaw(good);
        assertArrayEquals(photo, a.readPhoto());
    }

    @Test
    void rawObjectCommandsStateMachine() {
        issueA();
        a.resetSession();
        a.selectApplet();
        // OBJ_RAW_READ: chưa có đối tượng -> 6A82; P1 lạ -> 6A86; không cần PIN
        assertEquals(Apdu.SW_NOT_FOUND, sw(Apdu.command(Apdu.INS_OBJ_RAW_READ, 1, 0, new byte[] {0, 0}, true)));
        assertEquals(Apdu.SW_INCORRECT_P1P2, sw(Apdu.command(Apdu.INS_OBJ_RAW_READ, 3, 0, new byte[] {0, 0}, true)));
        // ghi cần PIN: 6982
        byte[] begin = new byte[10];
        begin[1] = 10;
        assertEquals(Apdu.SW_SECURITY_NOT_SATISFIED, sw(Apdu.command(Apdu.INS_OBJ_RAW_BEGIN, 1, 0, begin, false)));
        a.verifyPin(PIN.clone());
        byte[] dek = dekOf(a.exportEscrow());
        ObjectBackup b = CardTestSupport.encryptObject(dek, Apdu.OBJ_INFO, random(10, 6));   // 8 + 10 + 16 = 34 byte
        // WRITE/COMMIT khi chưa BEGIN -> 6985
        assertEquals(Apdu.SW_CONDITIONS_NOT_SATISFIED, sw(Apdu.command(Apdu.INS_OBJ_RAW_WRITE, 1, 0, new byte[] {0, 0, 1}, false)));
        assertEquals(Apdu.SW_CONDITIONS_NOT_SATISFIED, sw(Apdu.command(Apdu.INS_OBJ_RAW_COMMIT, 1, 0, null, false)));
        byte[] bg = new byte[10];
        bg[1] = 10;
        assertEquals(Apdu.SW_OK, sw(Apdu.command(Apdu.INS_OBJ_RAW_BEGIN, 1, 0, bg, false)));
        // len = 0 / quá lớn -> 6A80
        assertEquals(Apdu.SW_WRONG_DATA, sw(Apdu.command(Apdu.INS_OBJ_RAW_BEGIN, 1, 0, new byte[10], false)));
        assertEquals(Apdu.SW_OK, sw(Apdu.command(Apdu.INS_OBJ_RAW_BEGIN, 1, 0, bg, false)));
        // offset lệch -> 6A80
        byte[] w1 = new byte[2 + 10];
        w1[1] = 5;
        System.arraycopy(b.raw(), 5, w1, 2, 10);
        assertEquals(Apdu.SW_WRONG_DATA, sw(Apdu.command(Apdu.INS_OBJ_RAW_WRITE, 1, 0, w1, false)));
        // COMMIT khi chưa ghi đủ -> 6985
        byte[] w0 = new byte[2 + 30];
        System.arraycopy(b.raw(), 0, w0, 2, 30);
        assertEquals(Apdu.SW_OK, sw(Apdu.command(Apdu.INS_OBJ_RAW_WRITE, 1, 0, w0, false)));
        assertEquals(Apdu.SW_CONDITIONS_NOT_SATISFIED, sw(Apdu.command(Apdu.INS_OBJ_RAW_COMMIT, 1, 0, null, false)));
        byte[] w3 = new byte[2 + 4];
        w3[1] = 30;
        System.arraycopy(b.raw(), 30, w3, 2, 4);
        assertEquals(Apdu.SW_OK, sw(Apdu.command(Apdu.INS_OBJ_RAW_WRITE, 1, 0, w3, false)));
        // ghi vượt vùng -> 6A80
        byte[] over = new byte[2 + 1];
        over[1] = 34;
        assertEquals(Apdu.SW_WRONG_DATA, sw(Apdu.command(Apdu.INS_OBJ_RAW_WRITE, 1, 0, over, false)));
        assertEquals(Apdu.SW_OK, sw(Apdu.command(Apdu.INS_OBJ_RAW_COMMIT, 1, 0, null, false)));
        assertEquals(b, a.readObjectRaw(Apdu.OBJ_INFO));
        // OBJ_RAW_READ: offset ngoài vùng -> 6A80; đọc từng đoạn ≤ 240
        assertEquals(Apdu.SW_WRONG_DATA, sw(Apdu.command(Apdu.INS_OBJ_RAW_READ, 1, 0, new byte[] {0, 34}, true)));
        byte[] part = Apdu.data(simA.transmit(Apdu.command(Apdu.INS_OBJ_RAW_READ, 1, 0, new byte[] {0, 30}, true)));
        assertArrayEquals(Arrays.copyOfRange(b.raw(), 30, 34), part);
    }

    private int sw(byte[] apdu) { return Apdu.sw(simA.transmit(apdu)); }

    @Test
    void blockBoundariesRoundTripAndMatchStorageFormula() {
        issueA();
        byte[] dek = dekOf(a.exportEscrow());
        for (int len : new int[] {1, 15, 16, 17, 191, 192, 193, 383, 384, 385, 1000, 3072}) {
            byte[] photo = random(len, 100 + len);
            a.writePhoto(photo);
            assertArrayEquals(photo, a.readPhoto(), "ảnh " + len);
            ObjectBackup b = a.readObjectRaw(Apdu.OBJ_PHOTO);
            assertEquals(len + 8 + 16 * ((len + 191) / 192), b.raw().length, "kích thước vùng lưu " + len);
            assertArrayEquals(photo, CardTestSupport.decryptObject(dek, b), "giải mã độc lập " + len);
            assertEquals(len, a.getPhotoInfo().length());
        }
        for (int len : new int[] {1, 191, 192, 193, 384, 480}) {
            byte[] info = random(len, 200 + len);
            a.writeInfo(info);
            assertArrayEquals(info, a.readInfo(), "info " + len);
            assertArrayEquals(info, CardTestSupport.decryptObject(dek, a.readObjectRaw(Apdu.OBJ_INFO)));
        }
        // plainCapacityOf là hàm ngược của objectStorageSize
        for (int len = 1; len <= 3072; len += 37) {
            assertEquals(len, Apdu.plainCapacityOf(Apdu.objectStorageSize(len)));
        }
    }

    @Test
    void prefixIsFreshOnEveryWriteAndOffsetsMustBeMultiplesOf192() {
        issueA();
        byte[] info = random(250, 7);
        a.writeInfo(info);
        byte[] r1 = a.readInfoRaw();
        a.writeInfo(info);
        byte[] r2 = a.readInfoRaw();
        assertFalse(Arrays.equals(Arrays.copyOf(r1, 8), Arrays.copyOf(r2, 8)), "prefix IV ngẫu nhiên mới mỗi lần ghi");
        assertFalse(Arrays.equals(r1, r2));
        // INFO_READ / PHOTO_READ: offset không phải bội 192 hoặc ngoài độ dài -> 6A80; chunk đọc = 192
        a.writePhoto(random(400, 8));
        assertEquals(Apdu.SW_WRONG_DATA, sw(Apdu.command(Apdu.INS_INFO_READ, 0, 100, null, true)));
        assertEquals(Apdu.SW_WRONG_DATA, sw(Apdu.command(Apdu.INS_INFO_READ, 1, 0, null, true)));
        assertEquals(Apdu.SW_WRONG_DATA, sw(Apdu.command(Apdu.INS_PHOTO_READ, 0, 16, null, true)));
        assertEquals(192, Apdu.data(simA.transmit(Apdu.command(Apdu.INS_PHOTO_READ, 0, 0, null, true))).length);
        assertEquals(400 - 384, Apdu.data(simA.transmit(Apdu.command(Apdu.INS_PHOTO_READ, 0x01, 0x80, null, true))).length);
        // PHOTO_WRITE: gói không-cuối phải đúng 192 B, offset là bội 192
        assertEquals(Apdu.SW_OK, sw(Apdu.command(Apdu.INS_PHOTO_BEGIN, 0, 0, photoBegin(300, new byte[8]), false)));
        assertEquals(Apdu.SW_WRONG_DATA, sw(Apdu.command(Apdu.INS_PHOTO_WRITE, 0, 0, new byte[100], false)));
        assertEquals(Apdu.SW_WRONG_DATA, sw(Apdu.command(Apdu.INS_PHOTO_WRITE, 0, 16, new byte[192], false)));
    }

    private static byte[] photoBegin(int len, byte[] tag) {
        byte[] d = new byte[10];
        d[0] = (byte) (len >> 8);
        d[1] = (byte) len;
        System.arraycopy(tag, 0, d, 2, 8);
        return d;
    }

    @Test
    void photoCommitRejectsWrongHash() {
        issueA();
        byte[] photo = random(300, 9);
        a.writePhoto(photo);
        // BEGIN với tag sai: thẻ ghi đủ khối nhưng COMMIT so SHA-256 thất bại (6A80) và bỏ ảnh
        assertEquals(Apdu.SW_OK, sw(Apdu.command(Apdu.INS_PHOTO_BEGIN, 0, 0, photoBegin(300, new byte[8]), false)));
        assertEquals(Apdu.SW_OK, sw(Apdu.command(Apdu.INS_PHOTO_WRITE, 0, 0, Arrays.copyOf(photo, 192), false)));
        assertEquals(Apdu.SW_OK, sw(Apdu.command(Apdu.INS_PHOTO_WRITE, 0, 192, Arrays.copyOfRange(photo, 192, 300), false)));
        assertEquals(Apdu.SW_WRONG_DATA, sw(Apdu.command(Apdu.INS_PHOTO_COMMIT, 0, 0, null, false)));
        assertFalse(a.getPhotoInfo().hasPhoto());
    }

    // ---------------------------------------------------------------- khôi phục sang thẻ mới

    @Test
    void fullRestoreOntoSecondBlankCard() throws Exception {
        // --- thẻ A: cấp phát, ghi dữ liệu; backend lưu escrow + bản mã dữ liệu + public key
        issueA();
        byte[] info = random(333, 11);
        byte[] photo = random(1234, 12);
        a.writeInfo(info);
        a.writePhoto(photo);
        Escrow escrow = a.exportEscrow();
        ObjectBackup backInfo = a.readObjectRaw(Apdu.OBJ_INFO);
        ObjectBackup backPhoto = a.readObjectRaw(Apdu.OBJ_PHOTO);
        byte[] pubA = a.getPublicKey();
        byte[] mk = mkOf(escrow);
        byte[] dek = dekOf(escrow);
        a.resetSession();
        simA.removeCard();                                     // mất thẻ A

        // --- thẻ B mới (BLANK)
        SimulatedCardTransport simB = new SimulatedCardTransport((Path) null);
        simB.insertBlankCard();
        CardService b = new CardService(simB);
        byte[] transportPub = b.beginRestore();
        assertEquals(259, transportPub.length);
        // Recovery Service (test): giải W_recovery bằng khóa Recovery -> MK -> mkT = OAEP(TransportPub, MK); xóa MK sau dùng
        byte[] mkT = CardTestSupport.oaepEncrypt(CardTestSupport.publicOf(transportPub), mk);
        assertEquals(256, mkT.length);
        UUID cardB = UUID.randomUUID();
        UUID keyB = UUID.randomUUID();
        char[] defaultB = "135790".toCharArray();
        byte[] pukB = "1122334455667788".getBytes(StandardCharsets.US_ASCII);
        List<String> trace = new ArrayList<>();
        b.setTrace(trace::add);
        b.personalizeRestore(cardB, keyB, CardTestSupport.KDF_ITER, defaultB.clone(), pukB.clone(), CardTestSupport.recoveryPublicRaw(),
                mkT, escrow.wDek());

        CardInfo ib = b.getCardInfo();
        assertEquals(cardB, ib.cardId());
        assertEquals(Apdu.STATE_INITIALIZED, ib.state());
        assertTrue(ib.pinMustChange());
        assertTrue(ib.escrowPresent());
        assertEquals(CardTestSupport.KDF_ITER, ib.kdfIter());

        // khóa RSA xác thực MỚI, độc lập với thẻ A; W_DEK giữ nguyên; W_recovery mới nhưng cùng MK
        byte[] pubB = b.getPublicKey();
        assertFalse(Arrays.equals(pubA, pubB), "thẻ mới có cặp khóa xác thực mới");
        assertEquals(keyB, b.getKeyInfo().keyId());
        Escrow escrowB = b.exportEscrow();
        assertArrayEquals(escrow.wDek(), escrowB.wDek());
        assertFalse(Arrays.equals(escrow.wRecovery(), escrowB.wRecovery()));
        assertArrayEquals(mk, mkOf(escrowB));
        assertArrayEquals(dek, dekOf(escrowB));

        // khóa vận chuyển đã bị xóa / thẻ không còn BLANK: không lấy lại, không bắt đầu khôi phục lại được
        assertEquals(Apdu.SW_CONDITIONS_NOT_SATISFIED, Apdu.sw(simB.transmit(Apdu.command(Apdu.INS_GET_TRANSPORT_KEY, 0, 0, null, true))));
        fails(b::beginRestore, ErrorCode.INVALID_STATE);
        // PIN/PUK mới: PIN của thẻ A không mở được thẻ B
        fails(() -> b.verifyPin(PIN.clone()), ErrorCode.PIN_INVALID);
        b.setCardState(Apdu.STATE_ACTIVE, pukB.clone());
        b.verifyPin(defaultB.clone());

        // backend ghi lại bản mã dữ liệu cũ (DEK giữ nguyên nên thẻ B giải được); còn PIN mặc định: ghi được, chưa đọc được
        b.writeObjectRaw(backInfo);
        b.writeObjectRaw(backPhoto);
        fails(b::readInfo, ErrorCode.PIN_CHANGE_REQUIRED);
        fails(b::readPhoto, ErrorCode.PIN_CHANGE_REQUIRED);
        b.changePin("864209".toCharArray());
        assertArrayEquals(info, b.readInfo());
        assertArrayEquals(photo, b.readPhoto());
        assertEquals(backInfo, b.readObjectRaw(Apdu.OBJ_INFO), "bản mã sau khôi phục đúng nguyên văn bản đã lưu");
        assertEquals(backPhoto, b.readObjectRaw(Apdu.OBJ_PHOTO));

        // khóa RSA MỚI của thẻ B cũng được bọc bằng MK (không thuộc escrow): hết phiên PIN thì không ký được, phải nhập PIN
        b.resetSession();
        fails(() -> b.signChallenge(AUTH_PAYLOAD), ErrorCode.INVALID_STATE);
        b.verifyPin("864209".toCharArray());
        // xác thực thẻ B bằng khóa mới: PSS hợp lệ với pubB, không hợp lệ với pubA
        byte[] sig = b.signChallenge(AUTH_PAYLOAD);
        assertTrue(CardTestSupport.pssVerify(pubB, AUTH_PAYLOAD, sig));
        assertFalse(CardTestSupport.pssVerify(pubA, AUTH_PAYLOAD, sig));
        assertNotNull(b.signTransaction(new byte[] {1, 1, 2, 0, 3}));

        // mkT / W_DEK / khóa Recovery không lọt vào trace
        String all = String.join("\n", trace);
        assertFalse(all.contains(PublicKeys.format(Arrays.copyOf(mkT, 16))));
        assertFalse(all.contains(PublicKeys.format(Arrays.copyOf(escrow.wDek(), 16))));
        assertFalse(all.contains(PublicKeys.format(Arrays.copyOf(CardTestSupport.recoveryPublicRaw(), 16))));
        assertFalse(all.contains("135790"));
        assertTrue(trace.stream().anyMatch(t -> t.contains("PERSONALIZE_RESTORE") && t.contains("ẩn")));
    }

    @Test
    void restoreWithRotatedRecoveryKeyKeepsMkAndDek() {
        issueA();
        Escrow escrow = a.exportEscrow();
        byte[] mk = mkOf(escrow);
        byte[] dek = dekOf(escrow);
        KeyPair rotated = CardTestSupport.newRsa();
        SimulatedCardTransport simB = new SimulatedCardTransport((Path) null);
        simB.insertBlankCard();
        CardService b = new CardService(simB);
        byte[] tp = b.beginRestore();
        b.personalizeRestore(UUID.randomUUID(), UUID.randomUUID(), CardTestSupport.KDF_ITER, DEFAULT_PIN.clone(), PUK.clone(),
                CardTestSupport.rawOf(rotated.getPublic()), CardTestSupport.oaepEncrypt(CardTestSupport.publicOf(tp), mk), escrow.wDek());
        Escrow eb = b.exportEscrow();
        // W_recovery mới chỉ mở được bằng khóa Recovery mới (xoay khóa); MK/DEK không đổi
        byte[] mkB = CardTestSupport.oaepDecrypt(rotated.getPrivate(), eb.wRecovery());
        assertArrayEquals(mk, mkB);
        assertArrayEquals(dek, CardTestSupport.unwrap(mkB, eb.wDek(), "SRC.DEK"));
        assertThrows(IllegalStateException.class, () -> CardTestSupport.oaepDecrypt(recovery.getPrivate(), eb.wRecovery()));
    }

    @Test
    void restoreStateMachineAndFailuresLeaveCardBlank() {
        issueA();
        Escrow escrow = a.exportEscrow();
        byte[] mk = mkOf(escrow);
        // RESTORE_BEGIN chỉ cho thẻ BLANK
        fails(a::beginRestore, ErrorCode.INVALID_STATE);

        SimulatedCardTransport simB = new SimulatedCardTransport((Path) null);
        simB.insertBlankCard();
        CardService b = new CardService(simB);
        byte[] rec = CardTestSupport.recoveryPublicRaw();
        UUID c = UUID.randomUUID(), k = UUID.randomUUID();
        // chưa RESTORE_BEGIN -> 6985
        AppException e0 = fails(() -> b.personalizeRestore(c, k, CardTestSupport.KDF_ITER, DEFAULT_PIN.clone(), PUK.clone(), rec,
                new byte[256], escrow.wDek()), ErrorCode.INVALID_STATE);
        assertEquals(Apdu.SW_CONDITIONS_NOT_SATISFIED, ((CardApduException) e0).sw());
        // GET_TRANSPORT_KEY chưa có khóa -> 6985
        b.selectApplet();
        assertEquals(Apdu.SW_CONDITIONS_NOT_SATISFIED, Apdu.sw(simB.transmit(Apdu.command(Apdu.INS_GET_TRANSPORT_KEY, 0, 0, null, true))));

        byte[] tp = b.beginRestore();
        assertEquals(Apdu.SW_INCORRECT_P1P2, Apdu.sw(simB.transmit(Apdu.command(Apdu.INS_GET_TRANSPORT_KEY, 2, 0, null, true))));
        PublicKeyHolder pk = new PublicKeyHolder(tp);
        byte[] goodMkT = CardTestSupport.oaepEncrypt(pk.key(), mk);

        // mkT rác / mkT mã bằng khóa khác -> 6A80, thẻ vẫn BLANK
        for (byte[] badMkT : new byte[][] {new byte[256], CardTestSupport.oaepEncrypt(CardTestSupport.recoveryKeyPair().getPublic(), mk)}) {
            AppException e = fails(() -> b.personalizeRestore(c, k, CardTestSupport.KDF_ITER, DEFAULT_PIN.clone(), PUK.clone(), rec,
                    badMkT, escrow.wDek()), ErrorCode.VALIDATION_ERROR);
            assertEquals(Apdu.SW_WRONG_DATA, ((CardApduException) e).sw());
            assertEquals(Apdu.STATE_BLANK, b.getCardInfo().state());
        }
        // MK đúng nhưng W_DEK hỏng (tag sai) -> 6A80, vẫn BLANK
        byte[] badWDek = escrow.wDek().clone();
        badWDek[59] ^= 1;
        AppException e1 = fails(() -> b.personalizeRestore(c, k, CardTestSupport.KDF_ITER, DEFAULT_PIN.clone(), PUK.clone(), rec,
                goodMkT, badWDek), ErrorCode.VALIDATION_ERROR);
        assertEquals(Apdu.SW_WRONG_DATA, ((CardApduException) e1).sw());
        assertEquals(Apdu.STATE_BLANK, b.getCardInfo().state());
        // MK của một thẻ khác với W_DEK của thẻ này (tag sai) -> từ chối
        SimulatedCardTransport simC = new SimulatedCardTransport((Path) null);
        simC.insertBlankCard();
        CardService other = new CardService(simC);
        CardTestSupport.personalize(other, UUID.randomUUID(), UUID.randomUUID(), DEFAULT_PIN, PUK);
        byte[] otherMk = mkOf(other.exportEscrow());
        fails(() -> b.personalizeRestore(c, k, CardTestSupport.KDF_ITER, DEFAULT_PIN.clone(), PUK.clone(), rec,
                CardTestSupport.oaepEncrypt(pk.key(), otherMk), escrow.wDek()), ErrorCode.VALIDATION_ERROR);
        // tham số sai ở phía desktop
        fails(() -> b.personalizeRestore(c, k, 999, DEFAULT_PIN.clone(), PUK.clone(), rec, goodMkT, escrow.wDek()), ErrorCode.VALIDATION_ERROR);
        fails(() -> b.personalizeRestore(c, k, CardTestSupport.KDF_ITER, DEFAULT_PIN.clone(), PUK.clone(), rec, new byte[10], escrow.wDek()),
                ErrorCode.VALIDATION_ERROR);
        // khóa vận chuyển vẫn còn sau các lần lỗi: lần đúng thành công
        b.personalizeRestore(c, k, CardTestSupport.KDF_ITER, DEFAULT_PIN.clone(), PUK.clone(), rec, goodMkT, escrow.wDek());
        assertEquals(Apdu.STATE_INITIALIZED, b.getCardInfo().state());
        assertArrayEquals(mk, mkOf(b.exportEscrow()));
        // thẻ đã cá thể hóa: không PERSONALIZE_RESTORE / PERSONALIZE lại
        fails(() -> b.personalizeRestore(c, k, CardTestSupport.KDF_ITER, DEFAULT_PIN.clone(), PUK.clone(), rec, goodMkT, escrow.wDek()),
                ErrorCode.INVALID_STATE);
        fails(() -> CardTestSupport.personalize(b, c, k, DEFAULT_PIN, PUK), ErrorCode.INVALID_STATE);
    }

    /** Bọc khóa public dạng thô để tránh lặp. */
    private record PublicKeyHolder(byte[] raw) {
        java.security.PublicKey key() { return CardTestSupport.publicOf(raw); }
    }

    @Test
    void transportKeySurvivesCardReinsertionUntilRestoreCompletes(@TempDir Path dir) {
        issueA();
        Escrow escrow = a.exportEscrow();
        byte[] mk = mkOf(escrow);
        Path f = dir.resolve("sim-card.bin");
        SimulatedCardTransport s1 = new SimulatedCardTransport(f);
        s1.insertBlankCard();
        byte[] tp = new CardService(s1).beginRestore();
        // rút/cắm lại (tệp mô phỏng EEPROM): khóa vận chuyển còn
        SimulatedCardTransport s2 = new SimulatedCardTransport(f);
        s2.insertCard();
        CardService b = new CardService(s2);
        assertEquals(Apdu.STATE_BLANK, b.getCardInfo().state());
        b.personalizeRestore(UUID.randomUUID(), UUID.randomUUID(), CardTestSupport.KDF_ITER, DEFAULT_PIN.clone(), PUK.clone(),
                CardTestSupport.recoveryPublicRaw(), CardTestSupport.oaepEncrypt(CardTestSupport.publicOf(tp), mk), escrow.wDek());
        // và sau khi xong, khóa vận chuyển bị xóa khỏi tệp: nạp lại vẫn là thẻ INITIALIZED, escrow giữ nguyên
        SimulatedCardTransport s3 = new SimulatedCardTransport(f);
        s3.insertCard();
        CardService b3 = new CardService(s3);
        assertEquals(Apdu.STATE_INITIALIZED, b3.getCardInfo().state());
        assertEquals(escrow.wDek().length, b3.exportEscrow().wDek().length);
        assertArrayEquals(escrow.wDek(), b3.exportEscrow().wDek());
    }

    @Test
    void restoreOfAnotherCardsBackupIsRejected() {
        // dữ liệu mã bằng DEK của thẻ A không nhận được trên thẻ B có DEK khác
        issueA();
        a.writeInfo(random(100, 21));
        ObjectBackup backup = a.readObjectRaw(Apdu.OBJ_INFO);
        SimulatedCardTransport simB = new SimulatedCardTransport((Path) null);
        simB.insertBlankCard();
        CardService b = new CardService(simB);
        CardTestSupport.personalize(b, UUID.randomUUID(), UUID.randomUUID(), DEFAULT_PIN, PUK);
        b.verifyPin(DEFAULT_PIN.clone());
        AppException e = fails(() -> b.writeObjectRaw(backup), ErrorCode.CARD_ERROR);
        assertEquals(Apdu.SW_WRONG_DATA, ((CardApduException) e).sw());
        assertFalse(b.getInfoStatus().present());
    }

    @Test
    void exportEscrowRawParameterChecks() {
        CardTestSupport.personalize(a, CARD_A, KEY_A, DEFAULT_PIN, PUK);
        a.selectApplet();
        assertEquals(Apdu.SW_INCORRECT_P1P2, sw(Apdu.command(Apdu.INS_EXPORT_ESCROW, 2, 0, null, true)));
        assertEquals(Apdu.SW_WRONG_LENGTH, sw(Apdu.command(Apdu.INS_EXPORT_ESCROW, 0, 0, new byte[1], true)));
        assertEquals(Apdu.SW_WRONG_LENGTH, sw(Apdu.command(Apdu.INS_RESTORE_BEGIN, 0, 0, new byte[1], false)));
        byte[] r = simA.transmit(Apdu.command(Apdu.INS_EXPORT_ESCROW, 0, 0, null, true));
        assertEquals(256 + 2, r.length);
    }

    // ---------------------------------------------------------------- tiện ích

    private static byte[] concat(byte[] x, byte[] y) {
        byte[] r = Arrays.copyOf(x, x.length + y.length);
        System.arraycopy(y, 0, r, x.length, y.length);
        return r;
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
}
