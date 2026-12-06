package smartresident;

import javacard.framework.APDU;
import javacard.framework.Applet;
import javacard.framework.CardRuntimeException;
import javacard.framework.ISO7816;
import javacard.framework.ISOException;
import javacard.framework.JCSystem;
import javacard.framework.OwnerPIN;
import javacard.framework.SystemException;
import javacard.framework.Util;
import javacard.security.ECPrivateKey;
import javacard.security.ECPublicKey;
import javacard.security.KeyBuilder;
import javacard.security.KeyPair;
import javacard.security.MessageDigest;
import javacard.security.Signature;

/**
 * Smart Resident Card applet (bản đồ án) - cài đặt theo docs/APDU_SPEC.md.
 *
 * Applet AID : F0 53 52 43 41 52 44 01      Package AID : F0 53 52 43 41 52 44
 * CLA        : 0xB0 (CLA khác -> 6E00)       Chỉ dùng short APDU (Lc <= 255)
 *
 * Thuật toán : ECDSA secp256r1 (P-256) + SHA-256 (Signature.ALG_ECDSA_SHA_256),
 *              chữ ký DER; public key = điểm không nén 65 byte 04||X||Y.
 *              Private key sinh trên thẻ trong PERSONALIZE, KHÔNG BAO GIỜ xuất ra.
 *
 * Trạng thái thẻ : 00 BLANK, 01 INITIALIZED, 02 ACTIVE, 03 BLOCKED
 * Cờ (flags)     : bit0 = PIN_MUST_CHANGE (đặt khi PERSONALIZE; xóa khi CHANGE_PIN/UNBLOCK_PIN)
 * PIN : 6-8 chữ số ASCII, retry 3 (OwnerPIN)   PUK : 8 chữ số ASCII, retry 5 (OwnerPIN)
 *
 * INS  Tên              Data vào                                   Data ra
 * 10   GET_CARD_INFO    -                                          card_id[16] verMajor verMinor state flags pinTries pukTries (22 B)
 * 11   GET_CARD_STATE   -                                          state[1]
 * 20   VERIFY_PIN       pinLen[1] pin                              -         sai: 63Cx / 6983 (hết lượt) ; 6985 nếu chưa INITIALIZED/ACTIVE
 * 21   CHANGE_PIN       newLen[1] newPin                           -         cần PIN đã verify (6982); format sai 6A80
 * 22   UNBLOCK_PIN      pukLen[1] puk newLen[1] newPin             -         PUK sai 63Cx / 6983
 * 30   GET_PUBLIC_KEY   -                                          04||X||Y (65 B)    chưa có key: 6A82
 * 31   GET_KEY_INFO     -                                          key_id[16] alg(01) keySizeBits(0100) SHA-256(pubkey)[32] (51 B)
 * 40   SIGN_CHALLENGE   payload (1..240 B)                         chữ ký DER (<= 72 B)  cần ACTIVE (6985) + PIN (6982)
 * 41   SIGN_TRANSACTION payload (1..240 B)                         chữ ký DER            như 40
 * 50   RESET_SESSION    -                                          -         xóa trạng thái PIN, luôn 9000
 * 60   PERSONALIZE      card_id[16] key_id[16] pinLen[1] pin puk[8]  -       chỉ khi BLANK (6985); sinh khóa trên thẻ
 * 61   SET_CARD_STATE   P1=02|03 ; pukLen[1] puk                   -         cần PUK đúng; ACTIVE từ INITIALIZED/BLOCKED
 *
 * Ảnh chân dung (JPEG 64x64 xám, <= 3072 B; vùng nhớ bền cấp phát THEO NHU CẦU, xóa là giải phóng):
 * 70   GET_PHOTO_INFO   -                                          flags[1] len[2] tag[8] capacity[2] freeMem[2] maxPhoto[2] (17 B)
 *                                                                  flags: bit0 = có ảnh hợp lệ, bit1 = đang ghi dở; tag = 8 byte đầu SHA-256(ảnh)
 * 71   PHOTO_BEGIN      len[2] tag[8]                              -         cần PIN; ảnh cũ bị xóa; thiếu bộ nhớ -> 6A84
 * 72   PHOTO_WRITE      P1P2 = offset ; data (1..200 B)            -         cần PIN + đã BEGIN; offset phải nối tiếp (6A80)
 * 73   PHOTO_COMMIT     -                                          -         cần PIN; thẻ băm SHA-256 và so với tag (sai -> 6A80, ảnh bị bỏ)
 * 74   PHOTO_READ       P1P2 = offset ; Le                         <= 240 B ảnh; không cần PIN; chưa có ảnh: 6A82
 * 75   PHOTO_DELETE     -                                          -         cần PIN; xóa ảnh + giải phóng bộ nhớ
 *
 * SW: 9000 OK, 63Cx sai (còn x lần), 6983 bị khóa, 6982 chưa PIN, 6985 điều kiện không thỏa,
 *     6A80 dữ liệu sai, 6A82 chưa có khóa, 6700 sai độ dài, 6D00 INS lạ, 6E00 CLA lạ, 6F00 lỗi khác.
 *
 * SELECT luôn trả 9000 (kể cả thẻ BLANK) để GET_CARD_INFO đọc được.
 * Giới hạn demo: PIN đi dạng rõ trong APDU (cần secure messaging ở thẻ thật).
 */
public class SmartResidentApplet extends Applet {

    // ---- Giao thức ----------------------------------------------------------
    private static final byte CLA_APP = (byte) 0xB0;

    private static final byte INS_GET_CARD_INFO = (byte) 0x10;
    private static final byte INS_GET_CARD_STATE = (byte) 0x11;
    private static final byte INS_VERIFY_PIN = (byte) 0x20;
    private static final byte INS_CHANGE_PIN = (byte) 0x21;
    private static final byte INS_UNBLOCK_PIN = (byte) 0x22;
    private static final byte INS_GET_PUBLIC_KEY = (byte) 0x30;
    private static final byte INS_GET_KEY_INFO = (byte) 0x31;
    private static final byte INS_SIGN_CHALLENGE = (byte) 0x40;
    private static final byte INS_SIGN_TRANSACTION = (byte) 0x41;
    private static final byte INS_RESET_SESSION = (byte) 0x50;
    private static final byte INS_PERSONALIZE = (byte) 0x60;
    private static final byte INS_SET_CARD_STATE = (byte) 0x61;
    private static final byte INS_GET_PHOTO_INFO = (byte) 0x70;
    private static final byte INS_PHOTO_BEGIN = (byte) 0x71;
    private static final byte INS_PHOTO_WRITE = (byte) 0x72;
    private static final byte INS_PHOTO_COMMIT = (byte) 0x73;
    private static final byte INS_PHOTO_READ = (byte) 0x74;
    private static final byte INS_PHOTO_DELETE = (byte) 0x75;

    private static final byte STATE_BLANK = (byte) 0x00;
    private static final byte STATE_INITIALIZED = (byte) 0x01;
    private static final byte STATE_ACTIVE = (byte) 0x02;
    private static final byte STATE_BLOCKED = (byte) 0x03;

    private static final byte FLAG_PIN_MUST_CHANGE = (byte) 0x01;

    private static final byte VER_MAJOR = (byte) 1;
    private static final byte VER_MINOR = (byte) 0;

    private static final byte ALG_ECDSA_P256_SHA256 = (byte) 0x01;

    private static final byte PIN_TRY_LIMIT = (byte) 3;
    private static final byte PUK_TRY_LIMIT = (byte) 5;
    private static final short PIN_MIN = (short) 6;
    private static final short PIN_MAX = (short) 8;
    private static final short PUK_LEN = (short) 8;
    private static final short ID_LEN = (short) 16;
    private static final short PUBKEY_LEN = (short) 65;
    private static final short PAYLOAD_MAX = (short) 240;
    private static final short TMP_LEN = (short) 80;
    private static final short PHOTO_MAX = (short) 3072;
    private static final short PHOTO_READ_MAX = (short) 240;
    private static final short PHOTO_RESERVE = (short) 256; // dự phòng bộ nhớ bền cho các thao tác khác
    private static final short PHOTO_TAG_LEN = (short) 8;

    private static final short SW_VERIFY_FAILED = (short) 0x63C0;
    private static final short SW_AUTH_BLOCKED = (short) 0x6983;

    // ---- Tham số đường cong secp256r1 (NIST P-256) -------------------------
    private static final byte[] P256_P = {
        (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0x00, (byte) 0x00, (byte) 0x00, (byte) 0x01,
        (byte) 0x00, (byte) 0x00, (byte) 0x00, (byte) 0x00, (byte) 0x00, (byte) 0x00, (byte) 0x00, (byte) 0x00,
        (byte) 0x00, (byte) 0x00, (byte) 0x00, (byte) 0x00, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF,
        (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF };
    private static final byte[] P256_A = {
        (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0x00, (byte) 0x00, (byte) 0x00, (byte) 0x01,
        (byte) 0x00, (byte) 0x00, (byte) 0x00, (byte) 0x00, (byte) 0x00, (byte) 0x00, (byte) 0x00, (byte) 0x00,
        (byte) 0x00, (byte) 0x00, (byte) 0x00, (byte) 0x00, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF,
        (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFC };
    private static final byte[] P256_B = {
        (byte) 0x5A, (byte) 0xC6, (byte) 0x35, (byte) 0xD8, (byte) 0xAA, (byte) 0x3A, (byte) 0x93, (byte) 0xE7,
        (byte) 0xB3, (byte) 0xEB, (byte) 0xBD, (byte) 0x55, (byte) 0x76, (byte) 0x98, (byte) 0x86, (byte) 0xBC,
        (byte) 0x65, (byte) 0x1D, (byte) 0x06, (byte) 0xB0, (byte) 0xCC, (byte) 0x53, (byte) 0xB0, (byte) 0xF6,
        (byte) 0x3B, (byte) 0xCE, (byte) 0x3C, (byte) 0x3E, (byte) 0x27, (byte) 0xD2, (byte) 0x60, (byte) 0x4B };
    private static final byte[] P256_G = {
        (byte) 0x04,
        (byte) 0x6B, (byte) 0x17, (byte) 0xD1, (byte) 0xF2, (byte) 0xE1, (byte) 0x2C, (byte) 0x42, (byte) 0x47,
        (byte) 0xF8, (byte) 0xBC, (byte) 0xE6, (byte) 0xE5, (byte) 0x63, (byte) 0xA4, (byte) 0x40, (byte) 0xF2,
        (byte) 0x77, (byte) 0x03, (byte) 0x7D, (byte) 0x81, (byte) 0x2D, (byte) 0xEB, (byte) 0x33, (byte) 0xA0,
        (byte) 0xF4, (byte) 0xA1, (byte) 0x39, (byte) 0x45, (byte) 0xD8, (byte) 0x98, (byte) 0xC2, (byte) 0x96,
        (byte) 0x4F, (byte) 0xE3, (byte) 0x42, (byte) 0xE2, (byte) 0xFE, (byte) 0x1A, (byte) 0x7F, (byte) 0x9B,
        (byte) 0x8E, (byte) 0xE7, (byte) 0xEB, (byte) 0x4A, (byte) 0x7C, (byte) 0x0F, (byte) 0x9E, (byte) 0x16,
        (byte) 0x2B, (byte) 0xCE, (byte) 0x33, (byte) 0x57, (byte) 0x6B, (byte) 0x31, (byte) 0x5E, (byte) 0xCE,
        (byte) 0xCB, (byte) 0xB6, (byte) 0x40, (byte) 0x68, (byte) 0x37, (byte) 0xBF, (byte) 0x51, (byte) 0xF5 };
    private static final byte[] P256_R = {
        (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0x00, (byte) 0x00, (byte) 0x00, (byte) 0x00,
        (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF,
        (byte) 0xBC, (byte) 0xE6, (byte) 0xFA, (byte) 0xAD, (byte) 0xA7, (byte) 0x17, (byte) 0x9E, (byte) 0x84,
        (byte) 0xF3, (byte) 0xB9, (byte) 0xCA, (byte) 0xC2, (byte) 0xFC, (byte) 0x63, (byte) 0x25, (byte) 0x51 };

    // ---- Trạng thái persistent (EEPROM) ------------------------------------
    private final OwnerPIN pin;
    private final OwnerPIN puk;
    private final byte[] cardId;
    private final byte[] keyId;
    private final KeyPair keyPair;
    private final ECPrivateKey privKey;
    private final ECPublicKey pubKey;
    private byte state;
    private byte flags;
    private boolean hasKey;

    // Ảnh chân dung: mảng bền được cấp phát khi ghi ảnh đầu tiên (đúng bằng độ dài ảnh), xóa ảnh thì giải phóng.
    private byte[] photo;
    private short photoLen;               // > 0 = ảnh hợp lệ (đã COMMIT)
    private final byte[] photoTag;        // 8 byte đầu SHA-256 của ảnh hợp lệ
    private boolean photoUploading;       // đã BEGIN, chưa COMMIT (ảnh dở dang không bao giờ được đọc)
    private short photoExpect;
    private short photoWritten;
    private final byte[] photoExpectTag;

    // ---- Đối tượng làm việc ------------------------------------------------
    private final Signature signer;
    private final MessageDigest sha256;
    private final byte[] tmp; // RAM: chữ ký / public key tạm

    private SmartResidentApplet() {
        pin = new OwnerPIN(PIN_TRY_LIMIT, (byte) PIN_MAX);
        puk = new OwnerPIN(PUK_TRY_LIMIT, (byte) PUK_LEN);
        cardId = new byte[ID_LEN];
        keyId = new byte[ID_LEN];
        state = STATE_BLANK;
        flags = (byte) 0;
        hasKey = false;
        photoTag = new byte[PHOTO_TAG_LEN];
        photoExpectTag = new byte[PHOTO_TAG_LEN];

        keyPair = new KeyPair(KeyPair.ALG_EC_FP, KeyBuilder.LENGTH_EC_FP_256);
        privKey = (ECPrivateKey) keyPair.getPrivate();
        pubKey = (ECPublicKey) keyPair.getPublic();
        setCurve(privKey);
        setCurve(pubKey);

        signer = Signature.getInstance(Signature.ALG_ECDSA_SHA_256, false);
        sha256 = MessageDigest.getInstance(MessageDigest.ALG_SHA_256, false);
        tmp = JCSystem.makeTransientByteArray(TMP_LEN, JCSystem.CLEAR_ON_DESELECT);
    }

    /** Đặt tham số P-256 lên một khóa EC (dùng chung cho private và public). */
    private static void setCurve(javacard.security.ECKey k) {
        k.setFieldFP(P256_P, (short) 0, (short) P256_P.length);
        k.setA(P256_A, (short) 0, (short) P256_A.length);
        k.setB(P256_B, (short) 0, (short) P256_B.length);
        k.setG(P256_G, (short) 0, (short) P256_G.length);
        k.setR(P256_R, (short) 0, (short) P256_R.length);
        k.setK((short) 1);
    }

    public static void install(byte[] bArray, short bOffset, byte bLength) {
        new SmartResidentApplet().register(bArray, (short) (bOffset + 1), bArray[bOffset]);
    }

    /** SELECT luôn thành công (kể cả khi thẻ chưa cá thể hóa). */
    public boolean select() {
        return true;
    }

    /** Hủy phiên PIN khi applet bị bỏ chọn. */
    public void deselect() {
        pin.reset();
        puk.reset();
    }

    public void process(APDU apdu) {
        if (selectingApplet()) {
            return;
        }
        byte[] buf = apdu.getBuffer();
        try {
            if (buf[ISO7816.OFFSET_CLA] != CLA_APP) {
                ISOException.throwIt(ISO7816.SW_CLA_NOT_SUPPORTED);
            }
            switch (buf[ISO7816.OFFSET_INS]) {
                case INS_GET_CARD_INFO:
                    getCardInfo(apdu);
                    break;
                case INS_GET_CARD_STATE:
                    buf[0] = state;
                    apdu.setOutgoingAndSend((short) 0, (short) 1);
                    break;
                case INS_VERIFY_PIN:
                    verifyPin(apdu);
                    break;
                case INS_CHANGE_PIN:
                    changePin(apdu);
                    break;
                case INS_UNBLOCK_PIN:
                    unblockPin(apdu);
                    break;
                case INS_GET_PUBLIC_KEY:
                    getPublicKey(apdu);
                    break;
                case INS_GET_KEY_INFO:
                    getKeyInfo(apdu);
                    break;
                case INS_SIGN_CHALLENGE:
                case INS_SIGN_TRANSACTION:
                    sign(apdu);
                    break;
                case INS_RESET_SESSION:
                    pin.reset();
                    puk.reset();
                    break;
                case INS_PERSONALIZE:
                    personalize(apdu);
                    break;
                case INS_SET_CARD_STATE:
                    setCardState(apdu);
                    break;
                case INS_GET_PHOTO_INFO:
                    getPhotoInfo(apdu);
                    break;
                case INS_PHOTO_BEGIN:
                    photoBegin(apdu);
                    break;
                case INS_PHOTO_WRITE:
                    photoWrite(apdu);
                    break;
                case INS_PHOTO_COMMIT:
                    photoCommit();
                    break;
                case INS_PHOTO_READ:
                    photoRead(apdu);
                    break;
                case INS_PHOTO_DELETE:
                    photoDelete();
                    break;
                default:
                    ISOException.throwIt(ISO7816.SW_INS_NOT_SUPPORTED);
            }
        } catch (ISOException e) {
            cleanupAfterError(buf);
            ISOException.throwIt(e.getReason());
        } catch (CardRuntimeException e) {
            cleanupAfterError(buf);
            ISOException.throwIt(ISO7816.SW_UNKNOWN);
        }
    }

    // ------------------------------------------------------------------ helpers

    /** Hủy giao dịch dở dang và xóa APDU buffer (có thể còn PIN/PUK) khi có lỗi. */
    private void cleanupAfterError(byte[] buf) {
        if (JCSystem.getTransactionDepth() != (byte) 0) {
            JCSystem.abortTransaction();
        }
        Util.arrayFillNonAtomic(buf, (short) 0, (short) buf.length, (byte) 0);
    }

    private static void wipeData(byte[] buf, short lc) {
        Util.arrayFillNonAtomic(buf, ISO7816.OFFSET_CDATA, lc, (byte) 0);
    }

    /** Nhận toàn bộ data (phải nằm trọn trong APDU buffer); trả về Lc. */
    private short receive(APDU apdu) {
        byte[] buf = apdu.getBuffer();
        short lc = (short) (buf[ISO7816.OFFSET_LC] & 0x00FF);
        short read = apdu.setIncomingAndReceive();
        if (lc == 0 || read != lc) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        return lc;
    }

    private static boolean allDigits(byte[] b, short off, short len) {
        for (short i = 0; i < len; i++) {
            byte c = b[(short) (off + i)];
            if (c < (byte) 0x30 || c > (byte) 0x39) {
                return false;
            }
        }
        return true;
    }

    private static boolean isZero(byte[] b, short off, short len) {
        for (short i = 0; i < len; i++) {
            if (b[(short) (off + i)] != (byte) 0) {
                return false;
            }
        }
        return true;
    }

    /** PIN chỉ dùng được khi thẻ INITIALIZED hoặc ACTIVE. */
    private void requirePinUsable() {
        if (state != STATE_INITIALIZED && state != STATE_ACTIVE) {
            ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
        }
    }

    /** Sai PIN/PUK: 63Cx (x = lượt còn lại), hoặc 6983 nếu vừa hết lượt. */
    private static void throwVerifyFailed(OwnerPIN p) {
        short left = p.getTriesRemaining();
        if (left <= 0) {
            ISOException.throwIt(SW_AUTH_BLOCKED);
        }
        ISOException.throwIt((short) (SW_VERIFY_FAILED + left));
    }

    // ------------------------------------------------------------------ commands

    private void getCardInfo(APDU apdu) {
        byte[] buf = apdu.getBuffer();
        Util.arrayCopyNonAtomic(cardId, (short) 0, buf, (short) 0, ID_LEN);
        buf[16] = VER_MAJOR;
        buf[17] = VER_MINOR;
        buf[18] = state;
        buf[19] = flags;
        buf[20] = pin.getTriesRemaining();
        buf[21] = puk.getTriesRemaining();
        apdu.setOutgoingAndSend((short) 0, (short) 22);
    }

    private void verifyPin(APDU apdu) {
        requirePinUsable();
        byte[] buf = apdu.getBuffer();
        short lc = receive(apdu);
        short n = (short) (buf[ISO7816.OFFSET_CDATA] & 0x00FF);
        if (n < PIN_MIN || n > PIN_MAX || lc != (short) (n + 1)) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        if (pin.getTriesRemaining() == 0) {
            ISOException.throwIt(SW_AUTH_BLOCKED);
        }
        boolean ok = pin.check(buf, (short) (ISO7816.OFFSET_CDATA + 1), (byte) n);
        wipeData(buf, lc);
        if (!ok) {
            throwVerifyFailed(pin);
        }
    }

    private void changePin(APDU apdu) {
        requirePinUsable();
        byte[] buf = apdu.getBuffer();
        short lc = receive(apdu);
        short n = (short) (buf[ISO7816.OFFSET_CDATA] & 0x00FF);
        if (lc != (short) (n + 1)) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        if (!pin.isValidated()) {
            ISOException.throwIt(ISO7816.SW_SECURITY_STATUS_NOT_SATISFIED);
        }
        short off = (short) (ISO7816.OFFSET_CDATA + 1);
        if (n < PIN_MIN || n > PIN_MAX || !allDigits(buf, off, n)) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
        JCSystem.beginTransaction();
        pin.update(buf, off, (byte) n); // đặt PIN mới + reset retry
        flags = (byte) (flags & ~FLAG_PIN_MUST_CHANGE);
        JCSystem.commitTransaction();
        // update() có thể xóa trạng thái đã xác thực -> giữ phiên bằng PIN mới.
        pin.check(buf, off, (byte) n);
        wipeData(buf, lc);
    }

    private void unblockPin(APDU apdu) {
        requirePinUsable();
        byte[] buf = apdu.getBuffer();
        short lc = receive(apdu);
        short pukLen = (short) (buf[ISO7816.OFFSET_CDATA] & 0x00FF);
        // cần tối thiểu: pukLen + puk + newLen
        if (pukLen != PUK_LEN || lc < (short) (pukLen + 2)) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        short pukOff = (short) (ISO7816.OFFSET_CDATA + 1);
        short newLenOff = (short) (pukOff + pukLen);
        short n = (short) (buf[newLenOff] & 0x00FF);
        if (lc != (short) (pukLen + n + 2)) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        short newOff = (short) (newLenOff + 1);
        // kiểm định dạng PIN mới TRƯỚC khi đụng tới bộ đếm PUK
        if (n < PIN_MIN || n > PIN_MAX || !allDigits(buf, newOff, n)) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
        if (puk.getTriesRemaining() == 0) {
            ISOException.throwIt(SW_AUTH_BLOCKED);
        }
        if (!puk.check(buf, pukOff, (byte) pukLen)) {
            wipeData(buf, lc);
            throwVerifyFailed(puk);
        }
        puk.reset(); // không giữ phiên PUK
        JCSystem.beginTransaction();
        pin.update(buf, newOff, (byte) n);
        pin.resetAndUnblock();
        flags = (byte) (flags & ~FLAG_PIN_MUST_CHANGE);
        JCSystem.commitTransaction();
        pin.reset(); // pinVerified = false
        wipeData(buf, lc);
    }

    private void getPublicKey(APDU apdu) {
        if (!hasKey) {
            ISOException.throwIt(ISO7816.SW_FILE_NOT_FOUND); // 6A82
        }
        byte[] buf = apdu.getBuffer();
        short len = pubKey.getW(buf, (short) 0);
        if (len != PUBKEY_LEN) {
            ISOException.throwIt(ISO7816.SW_UNKNOWN);
        }
        apdu.setOutgoingAndSend((short) 0, PUBKEY_LEN);
    }

    private void getKeyInfo(APDU apdu) {
        if (!hasKey) {
            ISOException.throwIt(ISO7816.SW_FILE_NOT_FOUND);
        }
        byte[] buf = apdu.getBuffer();
        short len = pubKey.getW(tmp, (short) 0);
        if (len != PUBKEY_LEN) {
            ISOException.throwIt(ISO7816.SW_UNKNOWN);
        }
        Util.arrayCopyNonAtomic(keyId, (short) 0, buf, (short) 0, ID_LEN);
        buf[16] = ALG_ECDSA_P256_SHA256;
        buf[17] = (byte) 0x01; // 256 bit = 0x0100
        buf[18] = (byte) 0x00;
        sha256.reset();
        sha256.doFinal(tmp, (short) 0, PUBKEY_LEN, buf, (short) 19);
        apdu.setOutgoingAndSend((short) 0, (short) 51);
    }

    /** SIGN_CHALLENGE / SIGN_TRANSACTION: ký nguyên văn payload bằng ECDSA-SHA256. */
    private void sign(APDU apdu) {
        if (state != STATE_ACTIVE) {
            ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
        }
        if (!pin.isValidated()) {
            ISOException.throwIt(ISO7816.SW_SECURITY_STATUS_NOT_SATISFIED);
        }
        if (!hasKey) {
            ISOException.throwIt(ISO7816.SW_FILE_NOT_FOUND);
        }
        byte[] buf = apdu.getBuffer();
        short lc = (short) (buf[ISO7816.OFFSET_LC] & 0x00FF);
        if (lc < (short) 1 || lc > PAYLOAD_MAX) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        short remaining = lc;
        short read = apdu.setIncomingAndReceive();
        short sigLen;
        signer.init(privKey, Signature.MODE_SIGN);
        while (true) {
            if (read <= 0 || read > remaining) {
                ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
            }
            remaining = (short) (remaining - read);
            if (remaining == 0) {
                sigLen = signer.sign(buf, ISO7816.OFFSET_CDATA, read, tmp, (short) 0);
                break;
            }
            signer.update(buf, ISO7816.OFFSET_CDATA, read);
            read = apdu.receiveBytes(ISO7816.OFFSET_CDATA);
        }
        Util.arrayCopyNonAtomic(tmp, (short) 0, buf, (short) 0, sigLen);
        apdu.setOutgoingAndSend((short) 0, sigLen);
    }

    private void personalize(APDU apdu) {
        if (state != STATE_BLANK) {
            ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
        }
        byte[] buf = apdu.getBuffer();
        short lc = receive(apdu);
        short idsOff = ISO7816.OFFSET_CDATA;
        short pinLenOff = (short) (idsOff + ID_LEN + ID_LEN);
        if (lc < (short) (ID_LEN + ID_LEN + 1)) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        short n = (short) (buf[pinLenOff] & 0x00FF);
        if (lc != (short) (ID_LEN + ID_LEN + 1 + n + PUK_LEN)) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        short pinOff = (short) (pinLenOff + 1);
        short pukOff = (short) (pinOff + n);
        if (n < PIN_MIN || n > PIN_MAX || !allDigits(buf, pinOff, n)
                || !allDigits(buf, pukOff, PUK_LEN)
                || isZero(buf, idsOff, ID_LEN) || isZero(buf, (short) (idsOff + ID_LEN), ID_LEN)) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }

        // Sinh khóa ngoài transaction (tốn thời gian / bộ nhớ); chưa "công bố" cho tới khi commit.
        keyPair.genKeyPair();

        JCSystem.beginTransaction();
        Util.arrayCopy(buf, idsOff, cardId, (short) 0, ID_LEN);
        Util.arrayCopy(buf, (short) (idsOff + ID_LEN), keyId, (short) 0, ID_LEN);
        pin.update(buf, pinOff, (byte) n);
        puk.update(buf, pukOff, (byte) PUK_LEN);
        flags = FLAG_PIN_MUST_CHANGE;
        hasKey = true;
        state = STATE_INITIALIZED;
        JCSystem.commitTransaction();

        pin.reset();
        puk.reset();
        wipeData(buf, lc);
    }

    private void setCardState(APDU apdu) {
        if (state == STATE_BLANK) {
            ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
        }
        byte[] buf = apdu.getBuffer();
        byte target = buf[ISO7816.OFFSET_P1];
        short lc = receive(apdu);
        short pukLen = (short) (buf[ISO7816.OFFSET_CDATA] & 0x00FF);
        if (pukLen != PUK_LEN || lc != (short) (pukLen + 1)) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        if (target == STATE_ACTIVE) {
            if (state != STATE_INITIALIZED && state != STATE_BLOCKED) {
                ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
            }
        } else if (target == STATE_BLOCKED) {
            if (state != STATE_INITIALIZED && state != STATE_ACTIVE) {
                ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
            }
        } else {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
        if (puk.getTriesRemaining() == 0) {
            ISOException.throwIt(SW_AUTH_BLOCKED);
        }
        if (!puk.check(buf, (short) (ISO7816.OFFSET_CDATA + 1), (byte) pukLen)) {
            wipeData(buf, lc);
            throwVerifyFailed(puk);
        }
        puk.reset();
        wipeData(buf, lc);
        state = target; // một byte: ghi nguyên tử
        if (target == STATE_BLOCKED) {
            pin.reset(); // hủy phiên PIN
        }
    }

    // ------------------------------------------------------------------ ảnh chân dung

    /** Ghi/xóa ảnh cần thẻ INITIALIZED/ACTIVE và PIN đã verify (chủ thẻ có mặt). */
    private void requirePhotoWriter() {
        requirePinUsable();
        if (!pin.isValidated()) {
            ISOException.throwIt(ISO7816.SW_SECURITY_STATUS_NOT_SATISFIED);
        }
    }

    private void getPhotoInfo(APDU apdu) {
        byte[] buf = apdu.getBuffer();
        byte flags = (byte) 0;
        if (photoLen > (short) 0) {
            flags = (byte) 1;
        }
        if (photoUploading) {
            flags = (byte) (flags | 2);
        }
        buf[0] = flags;
        Util.setShort(buf, (short) 1, photoLen);
        if (photoLen > (short) 0) {
            Util.arrayCopyNonAtomic(photoTag, (short) 0, buf, (short) 3, PHOTO_TAG_LEN);
        } else {
            Util.arrayFillNonAtomic(buf, (short) 3, PHOTO_TAG_LEN, (byte) 0);
        }
        short cap = (short) 0;
        if (photo != null) {
            cap = (short) photo.length;
        }
        Util.setShort(buf, (short) 11, cap);
        Util.setShort(buf, (short) 13, JCSystem.getAvailableMemory(JCSystem.MEMORY_TYPE_PERSISTENT));
        Util.setShort(buf, (short) 15, PHOTO_MAX);
        apdu.setOutgoingAndSend((short) 0, (short) 17);
    }

    /** Mở phiên ghi ảnh: kiểm tra bộ nhớ, cấp phát (nếu vùng cũ nhỏ hơn), xóa ảnh cũ. */
    private void photoBegin(APDU apdu) {
        requirePhotoWriter();
        byte[] buf = apdu.getBuffer();
        short lc = receive(apdu);
        if (lc != (short) (2 + PHOTO_TAG_LEN)) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        short len = Util.getShort(buf, ISO7816.OFFSET_CDATA);
        if (len < (short) 1 || len > PHOTO_MAX) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
        byte[] fresh = null;
        if (photo == null || (short) photo.length < len) {
            short avail = JCSystem.getAvailableMemory(JCSystem.MEMORY_TYPE_PERSISTENT);
            if (avail < (short) (len + PHOTO_RESERVE)) {
                ISOException.throwIt(ISO7816.SW_FILE_FULL);
            }
            try {
                fresh = new byte[len];
            } catch (SystemException e) {
                ISOException.throwIt(ISO7816.SW_FILE_FULL);
            }
        }
        boolean replaced = photo != null && fresh != null;
        JCSystem.beginTransaction();
        if (fresh != null) {
            photo = fresh;
        }
        photoLen = (short) 0;
        photoUploading = true;
        photoExpect = len;
        photoWritten = (short) 0;
        Util.arrayCopy(buf, (short) (ISO7816.OFFSET_CDATA + 2), photoExpectTag, (short) 0, PHOTO_TAG_LEN);
        JCSystem.commitTransaction();
        if (replaced && JCSystem.isObjectDeletionSupported()) {
            JCSystem.requestObjectDeletion(); // vùng cũ đã bỏ: xin giải phóng
        }
    }

    private void photoWrite(APDU apdu) {
        requirePhotoWriter();
        if (!photoUploading) {
            ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
        }
        byte[] buf = apdu.getBuffer();
        short offset = Util.getShort(buf, ISO7816.OFFSET_P1);
        short lc = (short) (buf[ISO7816.OFFSET_LC] & 0x00FF);
        // chỉ nhận ghi nối tiếp để ảnh không bao giờ có "lỗ" chưa ghi
        if (lc < (short) 1 || offset != photoWritten || (short) (offset + lc) > photoExpect) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
        short read = apdu.setIncomingAndReceive();
        short pos = offset;
        short remaining = lc;
        while (remaining > (short) 0) {
            if (read <= (short) 0 || read > remaining) {
                ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
            }
            Util.arrayCopyNonAtomic(buf, ISO7816.OFFSET_CDATA, photo, pos, read);
            pos = (short) (pos + read);
            remaining = (short) (remaining - read);
            if (remaining > (short) 0) {
                read = apdu.receiveBytes(ISO7816.OFFSET_CDATA);
            }
        }
        photoWritten = pos; // một short: ghi nguyên tử
    }

    /** Chốt ảnh: thẻ tự băm SHA-256 phần đã ghi và so với tag máy gửi ở BEGIN; sai thì bỏ ảnh. */
    private void photoCommit() {
        requirePhotoWriter();
        if (!photoUploading || photoWritten != photoExpect) {
            ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
        }
        sha256.reset();
        sha256.doFinal(photo, (short) 0, photoExpect, tmp, (short) 0);
        boolean good = Util.arrayCompare(tmp, (short) 0, photoExpectTag, (short) 0, PHOTO_TAG_LEN) == (byte) 0;
        JCSystem.beginTransaction();
        photoUploading = false;
        if (good) {
            photoLen = photoExpect;
            Util.arrayCopy(photoExpectTag, (short) 0, photoTag, (short) 0, PHOTO_TAG_LEN);
        }
        JCSystem.commitTransaction();
        if (!good) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
    }

    private void photoRead(APDU apdu) {
        if (photoLen <= (short) 0) {
            ISOException.throwIt(ISO7816.SW_FILE_NOT_FOUND);
        }
        byte[] buf = apdu.getBuffer();
        short offset = Util.getShort(buf, ISO7816.OFFSET_P1);
        if (offset < (short) 0 || offset >= photoLen) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
        short le = apdu.setOutgoing();
        short n = (short) (photoLen - offset);
        if (n > PHOTO_READ_MAX) {
            n = PHOTO_READ_MAX;
        }
        if (le > (short) 0 && le < n) {
            n = le;
        }
        apdu.setOutgoingLength(n);
        apdu.sendBytesLong(photo, offset, n);
    }

    /** Xóa ảnh: ghi đè 0 rồi bỏ tham chiếu để giải phóng bộ nhớ bền. */
    private void photoDelete() {
        requirePhotoWriter();
        boolean had = photo != null;
        if (had) {
            Util.arrayFillNonAtomic(photo, (short) 0, (short) photo.length, (byte) 0);
        }
        JCSystem.beginTransaction();
        photo = null;
        photoLen = (short) 0;
        photoUploading = false;
        photoExpect = (short) 0;
        photoWritten = (short) 0;
        Util.arrayFill(photoTag, (short) 0, PHOTO_TAG_LEN, (byte) 0);
        JCSystem.commitTransaction();
        if (had && JCSystem.isObjectDeletionSupported()) {
            JCSystem.requestObjectDeletion();
        }
    }
}
