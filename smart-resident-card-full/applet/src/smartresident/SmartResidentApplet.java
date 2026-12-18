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
import javacard.security.AESKey;
import javacard.security.CryptoException;
import javacard.security.HMACKey;
import javacard.security.KeyBuilder;
import javacard.security.KeyPair;
import javacard.security.MessageDigest;
import javacard.security.RSAPrivateCrtKey;
import javacard.security.RSAPublicKey;
import javacard.security.RandomData;
import javacard.security.Signature;
import javacardx.crypto.AEADCipher;
import javacardx.crypto.Cipher;

/**
 * Smart Resident Card applet v2 (bản đồ án) - cài đặt đúng docs/APDU_SPEC.md (v2) và docs/KEY_MANAGEMENT.md.
 *
 * Applet AID : F0 53 52 43 41 52 44 01      Package AID : F0 53 52 43 41 52 44
 * CLA        : 0xB0 (CLA khác -> 6E00)       Chỉ dùng short APDU (Lc <= 255, nhận trọn trong một lần)
 *
 * Cây khóa (xem KEY_MANAGEMENT.md):
 *   PIN/PUK --PBKDF2-HMAC-SHA256(salt, kdfIter)--> KEK_PIN / KEK_PUK (32 B)  bọc  MK  (AES-256-GCM)  => W_PIN / W_PUK
 *   MK (AES-256 ngẫu nhiên) bọc DEK (AES-256 ngẫu nhiên) => W_DEK ;  RecoveryPub --RSA-OAEP-SHA256--> W_recovery = OAEP(MK)
 *   DEK mã hóa ảnh + thông tin cư dân theo khối 192 B AES-256-GCM (IV = prefix8 || idx, AAD "SRC.OBJ"...).
 *   RSA-2048 xác thực (ký RSASSA-PSS) sinh trên thẻ, không bao giờ xuất ra. Private key (CRT: P,Q,DP1,DQ1,PQ = 5 x 128 B) được bọc
 *   bằng MK: W_AUTH = iv[12] || ct[640] || tag[16] (AES-256-GCM, AAD "SRC.AUTH"); khóa persistent bị clearKey() ngay sau khi bọc.
 *   Chỉ sau PIN đúng (PIN -> KEK_PIN -> MK) thẻ giải W_AUTH vào một khóa RSA CRT TRANSIENT (xóa khi hết phiên PIN) rồi mới ký được.
 * Verifier cho OwnerPIN: V = SHA-256(0x56 || KEK) (để thẻ đếm số lần sai; V không suy ngược ra KEK).
 *
 * Trạng thái: 00 BLANK, 01 INITIALIZED, 02 ACTIVE, 03 BLOCKED.   Cờ: bit0 PIN_MUST_CHANGE, bit1 ESCROW_PRESENT.
 * Lưu ý simulator: Signature.ALG_RSA_SHA_256_PKCS1_PSS làm sập jcsw ở sign() => KHÔNG BAO GIỜ dùng; thẻ tự dựng EMSA-PSS
 * rồi ký bằng Cipher.ALG_RSA_NOPAD. HMACKey: tham số keyLength của buildKey là số BIT (LENGTH_HMAC_SHA_256_BLOCK_64 = 8 byte!).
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
    private static final byte INS_STAGE_WRITE = (byte) 0x62;
    private static final byte INS_EXPORT_ESCROW = (byte) 0x63;
    private static final byte INS_RESTORE_BEGIN = (byte) 0x64;
    private static final byte INS_GET_TRANSPORT_KEY = (byte) 0x65;
    private static final byte INS_PERSONALIZE_RESTORE = (byte) 0x66;
    private static final byte INS_GET_PHOTO_INFO = (byte) 0x70;
    private static final byte INS_PHOTO_BEGIN = (byte) 0x71;
    private static final byte INS_PHOTO_WRITE = (byte) 0x72;
    private static final byte INS_PHOTO_COMMIT = (byte) 0x73;
    private static final byte INS_PHOTO_READ = (byte) 0x74;
    private static final byte INS_PHOTO_DELETE = (byte) 0x75;
    private static final byte INS_INFO_WRITE = (byte) 0x80;
    private static final byte INS_INFO_COMMIT = (byte) 0x81;
    private static final byte INS_INFO_READ = (byte) 0x82;
    private static final byte INS_INFO_STATUS = (byte) 0x83;
    private static final byte INS_INFO_DELETE = (byte) 0x85;
    private static final byte INS_OBJ_RAW_READ = (byte) 0x90;
    private static final byte INS_OBJ_RAW_BEGIN = (byte) 0x91;
    private static final byte INS_OBJ_RAW_WRITE = (byte) 0x92;
    private static final byte INS_OBJ_RAW_COMMIT = (byte) 0x93;

    private static final byte STATE_BLANK = (byte) 0x00;
    private static final byte STATE_INITIALIZED = (byte) 0x01;
    private static final byte STATE_ACTIVE = (byte) 0x02;
    private static final byte STATE_BLOCKED = (byte) 0x03;

    private static final byte FLAG_PIN_MUST_CHANGE = (byte) 0x01;
    private static final byte FLAG_ESCROW_PRESENT = (byte) 0x02;

    private static final byte VER_MAJOR = (byte) 2;
    private static final byte VER_MINOR = (byte) 0;
    private static final byte ALG_RSA2048_PSS_SHA256 = (byte) 0x03;

    private static final byte TYPE_INFO = (byte) 1;
    private static final byte TYPE_PHOTO = (byte) 2;

    private static final byte PIN_TRY_LIMIT = (byte) 3;
    private static final byte PUK_TRY_LIMIT = (byte) 5;
    private static final short PIN_MIN = (short) 6;
    private static final short PIN_MAX = (short) 8;
    private static final short PUK_MIN = (short) 8;
    private static final short PUK_MAX = (short) 16;
    private static final short KDF_ITER_MIN = (short) 1000;   // u16, so sánh không dấu bằng cách tách theo dấu của short
    private static final short ID_LEN = (short) 16;
    private static final short SALT_LEN = (short) 16;
    private static final short KEY_LEN = (short) 32;          // MK, DEK, KEK, verifier
    private static final short GCM_IV = (short) 12;
    private static final short GCM_TAG = (short) 16;
    private static final short WRAP_LEN = (short) 60;         // iv[12] || ct[32] || tag[16]
    private static final short RSA_MOD_LEN = (short) 256;
    private static final short RSA_EXP_LEN = (short) 3;
    private static final short RECPUB_LEN = (short) 259;      // modulus[256] || exponent[3]
    private static final short AUTH_COMP = (short) 128;       // mỗi thành phần CRT (P,Q,DP1,DQ1,PQ) của RSA-2048
    private static final short AUTH_PT_LEN = (short) 640;     // 5 x 128
    private static final short W_AUTH_LEN = (short) 668;      // iv[12] || ct[640] || tag[16]
    private static final short PAYLOAD_MIN = (short) 5;
    private static final short PAYLOAD_MAX = (short) 240;

    private static final short CHUNK = (short) 192;           // khối dữ liệu GCM
    private static final short CHUNK_STRIDE = (short) 208;    // 192 + tag 16
    private static final short OBJ_PREFIX = (short) 8;
    private static final short AAD_OBJ_LEN = (short) 20;
    private static final short PHOTO_MAX = (short) 3072;
    private static final short PHOTO_RESERVE = (short) 256;   // dự phòng bộ nhớ bền cho thao tác khác
    private static final short INFO_MAX = (short) 480;
    private static final short RAW_READ_MAX = (short) 240;
    private static final short RAW_WRITE_MAX = (short) 190;
    private static final short TAG8_LEN = (short) 8;

    private static final short STAGE_SIZE = (short) 608;
    private static final short TMP_LEN = (short) 400;

    // Bố cục RAM tạm (tmp) cho từng nhóm thao tác (các nhóm không chạy đồng thời)
    private static final short T_OFF = (short) 0;            // KDF: T (32)
    private static final short U_OFF = (short) 32;           // KDF: U (32)
    private static final short V_OFF = (short) 64;           // verifier (32)
    private static final short VIN_OFF = (short) 96;         // 0x56 || T (33)
    private static final short SB_OFF = (short) 160;         // salt || INT(1) (20)
    private static final short W_OFF = (short) 192;          // bản bọc 60 B
    private static final short PT_OFF = (short) 256;         // khóa rõ 32 B
    private static final short VPIN_OFF = (short) 296;       // verifier PIN lưu tạm (32)
    private static final short VPUK_OFF = (short) 328;       // verifier PUK lưu tạm (32)
    private static final short SALTN_OFF = (short) 360;      // salt mới (16)
    private static final short C_OUT = (short) 0;            // khối giải mã (192)
    private static final short C_IV = (short) 200;           // IV 12
    private static final short C_AAD = (short) 216;          // AAD 20
    private static final short C_DIG = (short) 240;          // SHA-256 (32)
    private static final short P_MPRIME = (short) 256;       // PSS: M' = 0^8 || mHash || salt (72)
    private static final short P_MHASH = (short) 264;
    private static final short P_SALT = (short) 296;
    private static final short P_H = (short) 328;            // PSS: H (32), liền sau là bộ đếm MGF1 (4)
    private static final short P_CTR = (short) 360;
    private static final short P_MASK = (short) 364;         // đầu ra MGF1 (32)

    private static final short SW_VERIFY_FAILED = (short) 0x63C0;
    private static final short SW_AUTH_BLOCKED = (short) 0x6983;

    private static final byte[] RSA_F4 = { (byte) 0x01, (byte) 0x00, (byte) 0x01 };
    private static final byte[] ZERO8 = { 0, 0, 0, 0, 0, 0, 0, 0 };
    // AAD (nhãn ASCII)
    private static final byte[] AAD_MK_PIN = { 'S', 'R', 'C', '.', 'M', 'K', '.', 'P', 'I', 'N' };
    private static final byte[] AAD_MK_PUK = { 'S', 'R', 'C', '.', 'M', 'K', '.', 'P', 'U', 'K' };
    private static final byte[] AAD_DEK = { 'S', 'R', 'C', '.', 'D', 'E', 'K' };
    private static final byte[] AAD_OBJ = { 'S', 'R', 'C', '.', 'O', 'B', 'J' };
    private static final byte[] AAD_AUTH = { 'S', 'R', 'C', '.', 'A', 'U', 'T', 'H' };

    // ---- Trạng thái persistent (EEPROM) ------------------------------------
    private final OwnerPIN pin;               // lưu verifier V (32 B) của PIN
    private final OwnerPIN puk;
    private final byte[] cardId;
    private final byte[] keyId;
    private final KeyPair keyPair;            // RSA xác thực: chỉ dùng sinh khóa + giữ public; private persistent luôn bị clearKey()
    private final RSAPrivateCrtKey authPriv;  // RAM (TRANSIENT_DESELECT): private key RSA xác thực, chỉ nạp sau PIN đúng
    private final RSAPublicKey pubKey;
    private KeyPair transportKp;              // khóa vận chuyển (chỉ khi RESTORE), cấp phát khi cần
    private boolean transportReady;
    private final RSAPublicKey recPub;        // khóa công khai Recovery (nạp từ stage)
    private byte state;
    private byte flags;
    private boolean hasKey;
    private short kdfIter;                    // u16

    private final byte[] saltPin;
    private final byte[] saltPuk;
    private final byte[] wPin;
    private final byte[] wPuk;
    private final byte[] wDek;
    private final byte[] wRecovery;
    private final byte[] wAuth;               // W_AUTH: private key RSA xác thực bọc bằng MK (668 B)

    // Thông tin cư dân: prefix[8] || (ct||tag)*  (tối đa 8 + 480 + 3*16 = 536 B)
    private final byte[] infoObj;
    private short infoLen;
    private boolean infoRawActive;
    private short infoRawLen;
    private short infoRawWritten;

    // Ảnh: cùng định dạng, cấp phát theo nhu cầu
    private byte[] photo;
    private short photoLen;                   // > 0 = ảnh hợp lệ
    private final byte[] photoTag;
    private boolean photoUploading;           // ghi dở (cả thường lẫn raw)
    private boolean photoRaw;                 // phiên ghi dở là kiểu raw
    private boolean photoVerified;
    private short photoExpect;
    private short photoWritten;               // thường: số byte rõ đã nhận; raw: số byte vùng lưu đã nhận
    private final byte[] photoExpectTag;

    // ---- Đối tượng làm việc ------------------------------------------------
    private final Signature hmac;
    private final HMACKey hmacKey;            // RAM
    private final MessageDigest sha256;
    private final MessageDigest photoHash;
    private final AEADCipher gcm;
    private final Cipher oaep;
    private final Cipher rsaRaw;
    private final RandomData rnd;
    private final AESKey mkKey;               // RAM
    private final AESKey dekKey;              // RAM
    private final AESKey kekKey;              // RAM
    private final boolean[] mkReady;          // RAM: MK + DEK đã mở (sau VERIFY_PIN)
    private final byte[] tmp;                 // RAM
    private final byte[] stage;               // RAM
    private final short[] stageLen;           // RAM

    private SmartResidentApplet() {
        pin = new OwnerPIN(PIN_TRY_LIMIT, (byte) KEY_LEN);
        puk = new OwnerPIN(PUK_TRY_LIMIT, (byte) KEY_LEN);
        cardId = new byte[ID_LEN];
        keyId = new byte[ID_LEN];
        state = STATE_BLANK;
        flags = (byte) 0;
        hasKey = false;
        kdfIter = (short) 0;
        saltPin = new byte[SALT_LEN];
        saltPuk = new byte[SALT_LEN];
        wPin = new byte[WRAP_LEN];
        wPuk = new byte[WRAP_LEN];
        wDek = new byte[WRAP_LEN];
        wRecovery = new byte[RSA_MOD_LEN];
        wAuth = new byte[W_AUTH_LEN];
        infoObj = new byte[(short) (OBJ_PREFIX + INFO_MAX + 48)];
        infoLen = (short) 0;
        photoTag = new byte[TAG8_LEN];
        photoExpectTag = new byte[TAG8_LEN];

        keyPair = new KeyPair(KeyPair.ALG_RSA_CRT, KeyBuilder.LENGTH_RSA_2048);
        pubKey = (RSAPublicKey) keyPair.getPublic();
        pubKey.setExponent(RSA_F4, (short) 0, RSA_EXP_LEN);   // đặt trước genKeyPair
        recPub = (RSAPublicKey) KeyBuilder.buildKey(KeyBuilder.TYPE_RSA_PUBLIC, KeyBuilder.LENGTH_RSA_2048, false);
        authPriv = (RSAPrivateCrtKey) KeyBuilder.buildKey(KeyBuilder.TYPE_RSA_CRT_PRIVATE_TRANSIENT_DESELECT,
                KeyBuilder.LENGTH_RSA_2048, false);

        // HMACKey: keyLength tính theo BIT; 128 bit = 16 byte chứa đủ PIN (<= 8) và PUK (<= 16)
        hmacKey = (HMACKey) KeyBuilder.buildKey(KeyBuilder.TYPE_HMAC_TRANSIENT_DESELECT, (short) 128, false);
        hmac = Signature.getInstance(Signature.ALG_HMAC_SHA_256, false);
        sha256 = MessageDigest.getInstance(MessageDigest.ALG_SHA_256, false);
        photoHash = MessageDigest.getInstance(MessageDigest.ALG_SHA_256, false);
        gcm = (AEADCipher) Cipher.getInstance(AEADCipher.CIPHER_AES_GCM, Cipher.PAD_NULL, false);
        oaep = Cipher.getInstance(Cipher.CIPHER_RSA, Cipher.PAD_PKCS1_OAEP_SHA256, false);
        rsaRaw = Cipher.getInstance(Cipher.ALG_RSA_NOPAD, false);
        rnd = RandomData.getInstance(RandomData.ALG_SECURE_RANDOM);
        mkKey = (AESKey) KeyBuilder.buildKey(KeyBuilder.TYPE_AES_TRANSIENT_DESELECT, KeyBuilder.LENGTH_AES_256, false);
        dekKey = (AESKey) KeyBuilder.buildKey(KeyBuilder.TYPE_AES_TRANSIENT_DESELECT, KeyBuilder.LENGTH_AES_256, false);
        kekKey = (AESKey) KeyBuilder.buildKey(KeyBuilder.TYPE_AES_TRANSIENT_DESELECT, KeyBuilder.LENGTH_AES_256, false);
        mkReady = JCSystem.makeTransientBooleanArray((short) 1, JCSystem.CLEAR_ON_DESELECT);
        tmp = JCSystem.makeTransientByteArray(TMP_LEN, JCSystem.CLEAR_ON_DESELECT);
        stage = JCSystem.makeTransientByteArray(STAGE_SIZE, JCSystem.CLEAR_ON_DESELECT);
        stageLen = JCSystem.makeTransientShortArray((short) 1, JCSystem.CLEAR_ON_DESELECT);
    }

    public static void install(byte[] bArray, short bOffset, byte bLength) {
        new SmartResidentApplet().register(bArray, (short) (bOffset + 1), bArray[bOffset]);
    }

    /** SELECT luôn thành công (kể cả khi thẻ chưa cá thể hóa). */
    public boolean select() {
        return true;
    }

    /** Hủy phiên PIN, MK, DEK, KEK khỏi RAM khi applet bị bỏ chọn. */
    public void deselect() {
        clearSession();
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
                    sign(apdu, false);
                    break;
                case INS_SIGN_TRANSACTION:
                    sign(apdu, true);
                    break;
                case INS_RESET_SESSION:
                    clearSession();
                    puk.reset();
                    break;
                case INS_PERSONALIZE:
                    personalize(apdu, false);
                    break;
                case INS_SET_CARD_STATE:
                    setCardState(apdu);
                    break;
                case INS_STAGE_WRITE:
                    stageWrite(apdu);
                    break;
                case INS_EXPORT_ESCROW:
                    exportEscrow(apdu);
                    break;
                case INS_RESTORE_BEGIN:
                    restoreBegin();
                    break;
                case INS_GET_TRANSPORT_KEY:
                    getTransportKey(apdu);
                    break;
                case INS_PERSONALIZE_RESTORE:
                    personalize(apdu, true);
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
                case INS_INFO_WRITE:
                    infoWrite(apdu);
                    break;
                case INS_INFO_COMMIT:
                    infoCommit(apdu);
                    break;
                case INS_INFO_READ:
                    infoRead(apdu);
                    break;
                case INS_INFO_STATUS:
                    infoStatus(apdu);
                    break;
                case INS_INFO_DELETE:
                    infoDelete();
                    break;
                case INS_OBJ_RAW_READ:
                    objRawRead(apdu);
                    break;
                case INS_OBJ_RAW_BEGIN:
                    objRawBegin(apdu);
                    break;
                case INS_OBJ_RAW_WRITE:
                    objRawWrite(apdu);
                    break;
                case INS_OBJ_RAW_COMMIT:
                    objRawCommit(apdu);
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
        } catch (RuntimeException e) {
            cleanupAfterError(buf);
            ISOException.throwIt(ISO7816.SW_UNKNOWN);
        }
    }

    // ------------------------------------------------------------------ helpers

    /** Hủy giao dịch dở dang, xóa APDU buffer (có thể còn PIN/PUK), RAM tạm và stage khi có lỗi. */
    private void cleanupAfterError(byte[] buf) {
        if (JCSystem.getTransactionDepth() != (byte) 0) {
            JCSystem.abortTransaction();
        }
        Util.arrayFillNonAtomic(buf, (short) 0, (short) buf.length, (byte) 0);
        Util.arrayFillNonAtomic(tmp, (short) 0, TMP_LEN, (byte) 0);
        Util.arrayFillNonAtomic(stage, (short) 0, STAGE_SIZE, (byte) 0);
        stageLen[0] = (short) 0;
    }

    private static void wipeData(byte[] buf, short lc) {
        Util.arrayFillNonAtomic(buf, ISO7816.OFFSET_CDATA, lc, (byte) 0);
    }

    private void wipeTmp() {
        Util.arrayFillNonAtomic(tmp, (short) 0, TMP_LEN, (byte) 0);
    }

    /** Hủy phiên PIN và mọi khóa trong RAM (kể cả private key RSA xác thực đã nạp). */
    private void clearSession() {
        pin.reset();
        mkReady[0] = false;
        authPriv.clearKey();
        mkKey.clearKey();
        dekKey.clearKey();
        kekKey.clearKey();
        hmacKey.clearKey();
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

    /** Phiên PIN hợp lệ: OwnerPIN đã xác thực và MK/DEK/khóa RSA xác thực đã nạp vào RAM. */
    private boolean pinSessionOk() {
        return pin.isValidated() && mkReady[0];
    }

    /** Ghi dữ liệu: thẻ dùng được + đã VERIFY_PIN (MK/DEK trong RAM). Cho phép khi còn PIN_MUST_CHANGE. */
    private void requireWrite() {
        requirePinUsable();
        if (!pinSessionOk()) {
            ISOException.throwIt(ISO7816.SW_SECURITY_STATUS_NOT_SATISFIED);
        }
    }

    /** Đọc dữ liệu: như ghi nhưng còn PIN_MUST_CHANGE thì 6985. */
    private void requireRead() {
        requireWrite();
        if ((flags & FLAG_PIN_MUST_CHANGE) != 0) {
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

    private static boolean kdfIterValid(short it) {
        // u16 trong [1000, 65535]: số "âm" khi xem như short (>= 0x8000) luôn hợp lệ
        return it < (short) 0 || it >= KDF_ITER_MIN;
    }

    /** Số byte vùng lưu cho đối tượng dài len: prefix 8 + len + 16 * ceil(len/192). */
    private static short storageSize(short len) {
        short chunks = (short) ((short) (len + 191) / CHUNK);
        return (short) (OBJ_PREFIX + len + (short) (16 * chunks));
    }

    /** Số byte bản rõ tối đa chứa được trong vùng lưu dài areaLen. */
    private static short capacityOf(short areaLen) {
        short body = (short) (areaLen - OBJ_PREFIX);
        if (body <= (short) 0) {
            return (short) 0;
        }
        short full = (short) (body / CHUNK_STRIDE);
        short rem = (short) (body - (short) (full * CHUNK_STRIDE));
        short cap = (short) (full * CHUNK);
        if (rem > GCM_TAG) {
            cap = (short) (cap + rem - GCM_TAG);
        }
        return cap;
    }

    // ------------------------------------------------------------------ KDF (PBKDF2-HMAC-SHA256 trên thẻ)

    /**
     * PBKDF2-HMAC-SHA256 (dkLen 32 = đúng 1 block) với mật khẩu ASCII pw, salt 16 B, iter vòng (u16, iter >= 1).
     * Kết quả KEK = T ở tmp[T_OFF..+32). Vòng lặp dùng bộ đếm short so sánh bằng != nên đúng với mọi u16.
     */
    private void pbkdf2(byte[] pw, short pwOff, short pwLen, byte[] salt, short saltOff, short iter) {
        if (iter == (short) 0) {
            ISOException.throwIt(ISO7816.SW_UNKNOWN);
        }
        hmacKey.setKey(pw, pwOff, pwLen);
        hmac.init(hmacKey, Signature.MODE_SIGN);
        Util.arrayCopyNonAtomic(salt, saltOff, tmp, SB_OFF, SALT_LEN);
        tmp[(short) (SB_OFF + 16)] = (byte) 0;
        tmp[(short) (SB_OFF + 17)] = (byte) 0;
        tmp[(short) (SB_OFF + 18)] = (byte) 0;
        tmp[(short) (SB_OFF + 19)] = (byte) 1;
        hmac.sign(tmp, SB_OFF, (short) 20, tmp, U_OFF);                       // U1
        Util.arrayCopyNonAtomic(tmp, U_OFF, tmp, T_OFF, KEY_LEN);              // T = U1
        for (short i = 1; i != iter; i++) {
            hmac.sign(tmp, U_OFF, KEY_LEN, tmp, U_OFF);                        // Ui = HMAC(P, Ui-1)
            for (short j = 0; j < KEY_LEN; j++) {
                tmp[(short) (T_OFF + j)] ^= tmp[(short) (U_OFF + j)];
            }
        }
        hmacKey.clearKey();
        Util.arrayFillNonAtomic(tmp, U_OFF, KEY_LEN, (byte) 0);
        Util.arrayFillNonAtomic(tmp, SB_OFF, (short) 20, (byte) 0);
    }

    /** Dẫn xuất KEK từ PIN/PUK: nạp kekKey (RAM), đặt verifier V = SHA-256(0x56 || KEK) ở tmp[V_OFF..+32), xóa T. */
    private void derive(byte[] pw, short pwOff, short pwLen, byte[] salt, short saltOff, short iter) {
        pbkdf2(pw, pwOff, pwLen, salt, saltOff, iter);
        kekKey.setKey(tmp, T_OFF);
        tmp[VIN_OFF] = (byte) 0x56;
        Util.arrayCopyNonAtomic(tmp, T_OFF, tmp, (short) (VIN_OFF + 1), KEY_LEN);
        sha256.reset();
        sha256.doFinal(tmp, VIN_OFF, (short) 33, tmp, V_OFF);
        Util.arrayFillNonAtomic(tmp, T_OFF, KEY_LEN, (byte) 0);
        Util.arrayFillNonAtomic(tmp, VIN_OFF, (short) 33, (byte) 0);
    }

    // ------------------------------------------------------------------ AES-256-GCM: bọc / giải bọc khóa

    /** Bọc khóa 32 B src[srcOff..) bằng k -> dst[dstOff..+60) = iv[12] || ct[32] || tag[16], IV ngẫu nhiên. */
    private void wrapKey(AESKey k, byte[] aad, short aadLen, byte[] src, short srcOff, byte[] dst, short dstOff) {
        rnd.generateData(dst, dstOff, GCM_IV);
        gcm.init(k, Cipher.MODE_ENCRYPT, dst, dstOff, GCM_IV);
        gcm.updateAAD(aad, (short) 0, aadLen);
        short n = gcm.doFinal(src, srcOff, KEY_LEN, dst, (short) (dstOff + GCM_IV));
        gcm.retrieveTag(dst, (short) (dstOff + GCM_IV + n), GCM_TAG);
    }

    /** Giải bọc vào dst (RAM) rồi MỚI verifyTag; sai tag -> xóa dst, trả false (không ai được dùng plaintext). */
    private boolean unwrapKey(AESKey k, byte[] aad, short aadLen, byte[] w, short wOff, byte[] dst, short dstOff) {
        gcm.init(k, Cipher.MODE_DECRYPT, w, wOff, GCM_IV);
        gcm.updateAAD(aad, (short) 0, aadLen);
        gcm.doFinal(w, (short) (wOff + GCM_IV), KEY_LEN, dst, dstOff);
        if (!gcm.verifyTag(w, (short) (wOff + GCM_IV + KEY_LEN), GCM_TAG, GCM_TAG)) {
            Util.arrayFillNonAtomic(dst, dstOff, KEY_LEN, (byte) 0);
            return false;
        }
        return true;
    }

    // ------------------------------------------------------------------ W_AUTH: private key RSA xác thực bọc bằng MK

    /** Đọc thành phần CRT thứ i (0=P, 1=Q, 2=DP1, 3=DQ1, 4=PQ) vào dst[off..); trả độ dài thật. */
    private static short getAuthComp(RSAPrivateCrtKey k, short i, byte[] dst, short off) {
        switch (i) {
            case (short) 0:
                return k.getP(dst, off);
            case (short) 1:
                return k.getQ(dst, off);
            case (short) 2:
                return k.getDP1(dst, off);
            case (short) 3:
                return k.getDQ1(dst, off);
            default:
                return k.getPQ(dst, off);
        }
    }

    private static void setAuthComp(RSAPrivateCrtKey k, short i, byte[] src, short off, short len) {
        switch (i) {
            case (short) 0:
                k.setP(src, off, len);
                break;
            case (short) 1:
                k.setQ(src, off, len);
                break;
            case (short) 2:
                k.setDP1(src, off, len);
                break;
            case (short) 3:
                k.setDQ1(src, off, len);
                break;
            default:
                k.setPQ(src, off, len);
        }
    }

    /**
     * Bọc private key RSA vừa sinh (keyPair) bằng MK (mkKey phải đã nạp): W_AUTH = iv[12] || ct[640] || tag[16],
     * AES-256-GCM, AAD "SRC.AUTH". Mỗi thành phần được đệm trái số 0 thành đúng 128 B, mã hóa theo luồng qua tmp[0..128).
     * Xong thì xóa khóa private persistent (clearKey) và RAM tạm: chỉ còn W_AUTH.
     */
    private void wrapAuthKey() {
        RSAPrivateCrtKey k = (RSAPrivateCrtKey) keyPair.getPrivate();
        rnd.generateData(wAuth, (short) 0, GCM_IV);
        gcm.init(mkKey, Cipher.MODE_ENCRYPT, wAuth, (short) 0, GCM_IV);
        gcm.updateAAD(AAD_AUTH, (short) 0, (short) 8);
        for (short i = 0; i < 5; i++) {
            short n = getAuthComp(k, i, tmp, AUTH_COMP);                    // thô, ở tmp[128..)
            if (n < (short) 1 || n > AUTH_COMP) {
                ISOException.throwIt(ISO7816.SW_UNKNOWN);
            }
            Util.arrayFillNonAtomic(tmp, (short) 0, AUTH_COMP, (byte) 0);
            Util.arrayCopyNonAtomic(tmp, AUTH_COMP, tmp, (short) (AUTH_COMP - n), n);   // căn phải 128 B
            Util.arrayFillNonAtomic(tmp, AUTH_COMP, AUTH_COMP, (byte) 0);
            short o = (short) (GCM_IV + (short) (AUTH_COMP * i));
            short w = (i == (short) 4)
                    ? gcm.doFinal(tmp, (short) 0, AUTH_COMP, wAuth, o)
                    : gcm.update(tmp, (short) 0, AUTH_COMP, wAuth, o);
            Util.arrayFillNonAtomic(tmp, (short) 0, AUTH_COMP, (byte) 0);
            if (w != AUTH_COMP) {
                k.clearKey();
                ISOException.throwIt(ISO7816.SW_UNKNOWN);
            }
        }
        gcm.retrieveTag(wAuth, (short) (GCM_IV + AUTH_PT_LEN), GCM_TAG);
        k.clearKey();                                                       // private key persistent không còn nữa
        if (k.isInitialized()) {
            ISOException.throwIt(ISO7816.SW_UNKNOWN);
        }
    }

    /**
     * Giải W_AUTH bằng MK (mkKey đã nạp) và nạp vào khóa RSA CRT transient authPriv; chỉ trả true khi tag GCM đạt và
     * khóa đã đủ 5 thành phần. Thất bại -> xóa khóa, xóa RAM tạm, false. Plaintext từng thành phần chỉ ở tmp[0..128).
     */
    private boolean loadAuthKey() {
        boolean ok = false;
        try {
            gcm.init(mkKey, Cipher.MODE_DECRYPT, wAuth, (short) 0, GCM_IV);
            gcm.updateAAD(AAD_AUTH, (short) 0, (short) 8);
            ok = true;
            for (short i = 0; i < 5 && ok; i++) {
                short o = (short) (GCM_IV + (short) (AUTH_COMP * i));
                short w = (i == (short) 4)
                        ? gcm.doFinal(wAuth, o, AUTH_COMP, tmp, (short) 0)
                        : gcm.update(wAuth, o, AUTH_COMP, tmp, (short) 0);
                if (w != AUTH_COMP) {
                    ok = false;
                } else {
                    setAuthComp(authPriv, i, tmp, (short) 0, AUTH_COMP);
                }
                Util.arrayFillNonAtomic(tmp, (short) 0, AUTH_COMP, (byte) 0);
            }
            ok = ok && gcm.verifyTag(wAuth, (short) (GCM_IV + AUTH_PT_LEN), GCM_TAG, GCM_TAG) && authPriv.isInitialized();
        } catch (CardRuntimeException e) {
            ok = false;
        } catch (RuntimeException e) {
            ok = false;
        }
        Util.arrayFillNonAtomic(tmp, (short) 0, AUTH_COMP, (byte) 0);
        if (!ok) {
            authPriv.clearKey();
        }
        return ok;
    }

    // ------------------------------------------------------------------ AES-256-GCM: đối tượng dữ liệu theo khối 192 B

    /** Dựng IV_i = prefix8 || i(u32) và AAD_i = "SRC.OBJ" || type || len[2] || i[2] || tag8 trong tmp. */
    private void buildIvAad(byte[] area, short idx, byte type, short len, byte[] tag, short tagOff) {
        Util.arrayCopyNonAtomic(area, (short) 0, tmp, C_IV, OBJ_PREFIX);
        tmp[(short) (C_IV + 8)] = (byte) 0;
        tmp[(short) (C_IV + 9)] = (byte) 0;
        Util.setShort(tmp, (short) (C_IV + 10), idx);
        Util.arrayCopyNonAtomic(AAD_OBJ, (short) 0, tmp, C_AAD, (short) 7);
        tmp[(short) (C_AAD + 7)] = type;
        Util.setShort(tmp, (short) (C_AAD + 8), len);
        Util.setShort(tmp, (short) (C_AAD + 10), idx);
        Util.arrayCopyNonAtomic(tag, tagOff, tmp, (short) (C_AAD + 12), TAG8_LEN);
    }

    /** Mã hóa khối idx (n byte rõ trong src) bằng DEK vào area tại 8 + 208*idx: ct || tag. */
    private void encChunk(byte[] area, short idx, byte type, short len, byte[] tag, short tagOff,
                          byte[] src, short srcOff, short n) {
        buildIvAad(area, idx, type, len, tag, tagOff);
        short o = (short) (OBJ_PREFIX + (short) (CHUNK_STRIDE * idx));
        gcm.init(dekKey, Cipher.MODE_ENCRYPT, tmp, C_IV, GCM_IV);
        gcm.updateAAD(tmp, C_AAD, AAD_OBJ_LEN);
        gcm.doFinal(src, srcOff, n, area, o);
        gcm.retrieveTag(area, (short) (o + n), GCM_TAG);
    }

    /** Giải mã khối idx vào dst (RAM) rồi verifyTag; sai tag -> xóa dst, false. */
    private boolean decChunk(byte[] area, short idx, byte type, short len, byte[] tag, short tagOff,
                             byte[] dst, short dstOff, short n) {
        buildIvAad(area, idx, type, len, tag, tagOff);
        short o = (short) (OBJ_PREFIX + (short) (CHUNK_STRIDE * idx));
        gcm.init(dekKey, Cipher.MODE_DECRYPT, tmp, C_IV, GCM_IV);
        gcm.updateAAD(tmp, C_AAD, AAD_OBJ_LEN);
        gcm.doFinal(area, o, n, dst, dstOff);
        if (!gcm.verifyTag(area, (short) (o + n), GCM_TAG, GCM_TAG)) {
            Util.arrayFillNonAtomic(dst, dstOff, n, (byte) 0);
            return false;
        }
        return true;
    }

    /** Giải mã + kiểm tag TOÀN BỘ khối; ảnh còn kiểm SHA-256 bản rõ[0..8) == tag. */
    private boolean verifyObject(byte[] area, byte type, short len, byte[] tag, short tagOff) {
        short chunks = (short) ((short) (len + 191) / CHUNK);
        if (type == TYPE_PHOTO) {
            photoHash.reset();
        }
        for (short i = 0; i < chunks; i++) {
            short n = (short) (len - (short) (CHUNK * i));
            if (n > CHUNK) {
                n = CHUNK;
            }
            if (!decChunk(area, i, type, len, tag, tagOff, tmp, C_OUT, n)) {
                return false;
            }
            if (type == TYPE_PHOTO) {
                if ((short) (i + 1) == chunks) {
                    photoHash.doFinal(tmp, C_OUT, n, tmp, C_DIG);
                } else {
                    photoHash.update(tmp, C_OUT, n);
                }
            }
        }
        Util.arrayFillNonAtomic(tmp, C_OUT, CHUNK, (byte) 0);
        if (type == TYPE_PHOTO) {
            return Util.arrayCompare(tmp, C_DIG, tag, tagOff, TAG8_LEN) == (byte) 0;
        }
        return true;
    }

    // ------------------------------------------------------------------ commands: thông tin / trạng thái

    private void getCardInfo(APDU apdu) {
        byte[] buf = apdu.getBuffer();
        Util.arrayCopyNonAtomic(cardId, (short) 0, buf, (short) 0, ID_LEN);
        buf[16] = VER_MAJOR;
        buf[17] = VER_MINOR;
        buf[18] = state;
        buf[19] = flags;
        buf[20] = pin.getTriesRemaining();
        buf[21] = puk.getTriesRemaining();
        Util.setShort(buf, (short) 22, kdfIter);
        apdu.setOutgoingAndSend((short) 0, (short) 24);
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
        mkReady[0] = false;
        mkKey.clearKey();
        dekKey.clearKey();
        authPriv.clearKey();
        short off = (short) (ISO7816.OFFSET_CDATA + 1);
        derive(buf, off, n, saltPin, (short) 0, kdfIter);        // KEK_PIN + verifier
        boolean ok = pin.check(tmp, V_OFF, (byte) KEY_LEN);
        wipeData(buf, lc);
        if (!ok) {
            clearSession();
            throwVerifyFailed(pin);
        }
        // PIN đúng: giải W_PIN -> MK (verifyTag trước khi dùng), rồi W_DEK -> DEK, rồi W_AUTH -> khóa RSA xác thực (RAM)
        if (!unwrapKey(kekKey, AAD_MK_PIN, (short) 10, wPin, (short) 0, tmp, PT_OFF)) {
            clearSession();
            ISOException.throwIt(ISO7816.SW_UNKNOWN);
        }
        mkKey.setKey(tmp, PT_OFF);
        if (!unwrapKey(mkKey, AAD_DEK, (short) 7, wDek, (short) 0, tmp, PT_OFF)) {
            clearSession();
            ISOException.throwIt(ISO7816.SW_UNKNOWN);
        }
        dekKey.setKey(tmp, PT_OFF);
        wipeTmp();
        if (!loadAuthKey()) {
            clearSession();
            ISOException.throwIt(ISO7816.SW_UNKNOWN);
        }
        kekKey.clearKey();
        wipeTmp();
        mkReady[0] = true;
    }

    private void changePin(APDU apdu) {
        requirePinUsable();
        byte[] buf = apdu.getBuffer();
        short lc = receive(apdu);
        short n = (short) (buf[ISO7816.OFFSET_CDATA] & 0x00FF);
        if (lc != (short) (n + 1)) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        if (!pinSessionOk()) {
            ISOException.throwIt(ISO7816.SW_SECURITY_STATUS_NOT_SATISFIED);
        }
        short off = (short) (ISO7816.OFFSET_CDATA + 1);
        if (n < PIN_MIN || n > PIN_MAX || !allDigits(buf, off, n)) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
        rnd.generateData(tmp, SALTN_OFF, SALT_LEN);
        derive(buf, off, n, tmp, SALTN_OFF, kdfIter);            // KEK mới + verifier mới
        mkKey.getKey(tmp, PT_OFF);
        wrapKey(kekKey, AAD_MK_PIN, (short) 10, tmp, PT_OFF, tmp, W_OFF);
        Util.arrayFillNonAtomic(tmp, PT_OFF, KEY_LEN, (byte) 0);
        JCSystem.beginTransaction();
        Util.arrayCopy(tmp, SALTN_OFF, saltPin, (short) 0, SALT_LEN);
        Util.arrayCopy(tmp, W_OFF, wPin, (short) 0, WRAP_LEN);
        pin.update(tmp, V_OFF, (byte) KEY_LEN);
        flags = (byte) (flags & ~FLAG_PIN_MUST_CHANGE);
        JCSystem.commitTransaction();
        // update() xóa trạng thái đã xác thực -> giữ phiên bằng PIN mới (MK/DEK/khóa RSA xác thực vẫn trong RAM)
        pin.check(tmp, V_OFF, (byte) KEY_LEN);
        kekKey.clearKey();
        wipeTmp();
        wipeData(buf, lc);
    }

    private void unblockPin(APDU apdu) {
        requirePinUsable();
        byte[] buf = apdu.getBuffer();
        short lc = receive(apdu);
        short pukLen = (short) (buf[ISO7816.OFFSET_CDATA] & 0x00FF);
        if (pukLen < PUK_MIN || pukLen > PUK_MAX || lc < (short) (pukLen + 2)) {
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
        clearSession();
        derive(buf, pukOff, pukLen, saltPuk, (short) 0, kdfIter); // KEK_PUK + verifier
        if (!puk.check(tmp, V_OFF, (byte) KEY_LEN)) {
            wipeData(buf, lc);
            clearSession();
            throwVerifyFailed(puk);
        }
        puk.reset();                                               // không giữ phiên PUK
        if (!unwrapKey(kekKey, AAD_MK_PUK, (short) 10, wPuk, (short) 0, tmp, PT_OFF)) {
            clearSession();
            ISOException.throwIt(ISO7816.SW_UNKNOWN);
        }
        mkKey.setKey(tmp, PT_OFF);                                 // MK khôi phục từ W_PUK
        Util.arrayFillNonAtomic(tmp, PT_OFF, KEY_LEN, (byte) 0);
        if (!loadAuthKey()) {                                      // kiểm tra W_AUTH giải được bằng MK (khóa RSA bị xóa ở clearSession cuối lệnh)
            clearSession();
            ISOException.throwIt(ISO7816.SW_UNKNOWN);
        }
        rnd.generateData(tmp, SALTN_OFF, SALT_LEN);
        derive(buf, newOff, n, tmp, SALTN_OFF, kdfIter);           // KEK_PIN mới
        mkKey.getKey(tmp, PT_OFF);
        wrapKey(kekKey, AAD_MK_PIN, (short) 10, tmp, PT_OFF, tmp, W_OFF);
        Util.arrayFillNonAtomic(tmp, PT_OFF, KEY_LEN, (byte) 0);
        JCSystem.beginTransaction();
        Util.arrayCopy(tmp, SALTN_OFF, saltPin, (short) 0, SALT_LEN);
        Util.arrayCopy(tmp, W_OFF, wPin, (short) 0, WRAP_LEN);
        pin.update(tmp, V_OFF, (byte) KEY_LEN);
        pin.resetAndUnblock();
        flags = (byte) (flags & ~FLAG_PIN_MUST_CHANGE);
        JCSystem.commitTransaction();
        clearSession();                                            // pinVerified = false, xóa MK/DEK/KEK khỏi RAM
        wipeTmp();
        wipeData(buf, lc);
    }

    private void getPublicKey(APDU apdu) {
        if (!hasKey) {
            ISOException.throwIt(ISO7816.SW_FILE_NOT_FOUND); // 6A82
        }
        byte[] buf = apdu.getBuffer();
        short len;
        if (buf[ISO7816.OFFSET_P1] == (byte) 0) {
            len = pubKey.getModulus(buf, (short) 0);
            if (len != RSA_MOD_LEN) {
                ISOException.throwIt(ISO7816.SW_UNKNOWN);
            }
        } else if (buf[ISO7816.OFFSET_P1] == (byte) 1) {
            len = pubKey.getExponent(buf, (short) 0);
            if (len != RSA_EXP_LEN) {
                ISOException.throwIt(ISO7816.SW_UNKNOWN);
            }
        } else {
            ISOException.throwIt(ISO7816.SW_INCORRECT_P1P2);
            return;
        }
        apdu.setOutgoingAndSend((short) 0, len);
    }

    private void getKeyInfo(APDU apdu) {
        if (!hasKey) {
            ISOException.throwIt(ISO7816.SW_FILE_NOT_FOUND);
        }
        byte[] buf = apdu.getBuffer();
        short m = pubKey.getModulus(tmp, (short) 0);
        short e = pubKey.getExponent(tmp, m);
        if (m != RSA_MOD_LEN || e != RSA_EXP_LEN) {
            ISOException.throwIt(ISO7816.SW_UNKNOWN);
        }
        Util.arrayCopyNonAtomic(keyId, (short) 0, buf, (short) 0, ID_LEN);
        buf[16] = ALG_RSA2048_PSS_SHA256;
        buf[17] = (byte) 0x08; // 2048 bit = 0x0800
        buf[18] = (byte) 0x00;
        sha256.reset();
        sha256.doFinal(tmp, (short) 0, (short) (m + e), buf, (short) 19);
        apdu.setOutgoingAndSend((short) 0, (short) 51);
    }

    // ------------------------------------------------------------------ ký RSASSA-PSS (tự dựng EMSA-PSS)

    /**
     * SIGN_CHALLENGE (INS 40): state ACTIVE, CẦN phiên PIN (6982; khóa RSA chỉ được giải sau PIN), cho phép khi còn
     * PIN_MUST_CHANGE, chỉ operation = 0001 (CARD_AUTH).
     * SIGN_TRANSACTION (INS 41): state ACTIVE, đã PIN, hết PIN_MUST_CHANGE, operation 0003..0007.
     * Payload bắt đầu 01 01 02 op[2] (version, tag operation_code, len 2, op).
     */
    private void sign(APDU apdu, boolean tx) {
        if (state != STATE_ACTIVE) {
            ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
        }
        if (!pinSessionOk()) {
            ISOException.throwIt(ISO7816.SW_SECURITY_STATUS_NOT_SATISFIED);
        }
        if (tx && (flags & FLAG_PIN_MUST_CHANGE) != 0) {
            ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
        }
        if (!hasKey) {
            ISOException.throwIt(ISO7816.SW_FILE_NOT_FOUND);
        }
        byte[] buf = apdu.getBuffer();
        short lc = receive(apdu);
        if (lc < PAYLOAD_MIN || lc > PAYLOAD_MAX) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        short p = ISO7816.OFFSET_CDATA;
        if (buf[p] != (byte) 1 || buf[(short) (p + 1)] != (byte) 1 || buf[(short) (p + 2)] != (byte) 2) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
        short op = Util.getShort(buf, (short) (p + 3));
        if (tx) {
            if (op < (short) 3 || op > (short) 7) {
                ISOException.throwIt(ISO7816.SW_WRONG_DATA);
            }
        } else if (op != (short) 1) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
        short sigLen = signPss(buf, p, lc);
        Util.arrayCopyNonAtomic(tmp, (short) 0, buf, (short) 0, sigLen);
        wipeTmp();
        apdu.setOutgoingAndSend((short) 0, sigLen);
    }

    /** EMSA-PSS (SHA-256, MGF1-SHA-256, salt 32, emBits 2047) + RSA thô bằng khóa riêng; chữ ký 256 B ở tmp[0..256). */
    private short signPss(byte[] msg, short off, short len) {
        if (!authPriv.isInitialized()) {
            ISOException.throwIt(ISO7816.SW_SECURITY_STATUS_NOT_SATISFIED);   // khóa riêng chỉ có trong phiên PIN
        }
        sha256.reset();
        sha256.doFinal(msg, off, len, tmp, P_MHASH);                               // mHash
        Util.arrayFillNonAtomic(tmp, P_MPRIME, (short) 8, (byte) 0);
        rnd.generateData(tmp, P_SALT, (short) 32);                                  // salt ngẫu nhiên mỗi lần ký
        sha256.reset();
        sha256.doFinal(tmp, P_MPRIME, (short) 72, tmp, P_H);                        // H = SHA256(0^8 || mHash || salt)
        Util.arrayFillNonAtomic(tmp, (short) 0, (short) 190, (byte) 0);             // DB = 0^190 || 01 || salt (223 B)
        tmp[190] = (byte) 1;
        Util.arrayCopyNonAtomic(tmp, P_SALT, tmp, (short) 191, (short) 32);
        tmp[P_CTR] = (byte) 0;
        tmp[(short) (P_CTR + 1)] = (byte) 0;
        tmp[(short) (P_CTR + 2)] = (byte) 0;
        for (short i = 0; i < 7; i++) {                                             // maskedDB = DB xor MGF1(H, 223)
            tmp[(short) (P_CTR + 3)] = (byte) i;
            sha256.reset();
            sha256.doFinal(tmp, P_H, (short) 36, tmp, P_MASK);
            short n = (i == (short) 6) ? (short) 31 : (short) 32;
            for (short j = 0; j < n; j++) {
                tmp[(short) (i * 32 + j)] ^= tmp[(short) (P_MASK + j)];
            }
        }
        tmp[0] &= (byte) 0x7F;                                                      // emBits = 2047
        Util.arrayCopyNonAtomic(tmp, P_H, tmp, (short) 223, (short) 32);
        tmp[255] = (byte) 0xBC;
        rsaRaw.init(authPriv, Cipher.MODE_ENCRYPT);
        return rsaRaw.doFinal(tmp, (short) 0, RSA_MOD_LEN, tmp, (short) 0);
    }

    // ------------------------------------------------------------------ cá thể hóa / khôi phục

    /**
     * PERSONALIZE (INS 60) và PERSONALIZE_RESTORE (INS 66).
     * data = card_id[16] key_id[16] kdfIter[2] pinLen pin pukLen puk.
     * PERSONALIZE: stage = RecoveryPub[259]; sinh MK/DEK mới. RESTORE: stage = RecoveryPub[259] mkT[256] W_DEK[60].
     */
    private void personalize(APDU apdu, boolean restore) {
        if (state != STATE_BLANK) {
            ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
        }
        if (restore && !transportReady) {
            ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
        }
        byte[] buf = apdu.getBuffer();
        short lc = receive(apdu);
        short idsOff = ISO7816.OFFSET_CDATA;
        short iterOff = (short) (idsOff + ID_LEN + ID_LEN);
        short pinLenOff = (short) (iterOff + 2);
        if (lc < (short) (ID_LEN + ID_LEN + 2 + 1 + 1)) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        short iter = Util.getShort(buf, iterOff);
        short n = (short) (buf[pinLenOff] & 0x00FF);
        short pinOff = (short) (pinLenOff + 1);
        if (lc < (short) (ID_LEN + ID_LEN + 2 + 1 + n + 1)) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        short pukLenOff = (short) (pinOff + n);
        short m = (short) (buf[pukLenOff] & 0x00FF);
        short pukOff = (short) (pukLenOff + 1);
        if (lc != (short) (ID_LEN + ID_LEN + 2 + 1 + n + 1 + m)) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        if (!kdfIterValid(iter) || n < PIN_MIN || n > PIN_MAX || !allDigits(buf, pinOff, n)
                || m < PUK_MIN || m > PUK_MAX || !allDigits(buf, pukOff, m)
                || isZero(buf, idsOff, ID_LEN) || isZero(buf, (short) (idsOff + ID_LEN), ID_LEN)) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
        short need = restore ? (short) 575 : RECPUB_LEN;
        if (restore ? stageLen[0] != need : stageLen[0] < need) {
            ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);     // thiếu public key Recovery (stage)
        }
        if ((stage[0] & 0x80) == 0 || (stage[(short) (RSA_MOD_LEN - 1)] & 0x01) == 0) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);                    // modulus RSA-2048 phải có bit cao và lẻ
        }
        recPub.setModulus(stage, (short) 0, RSA_MOD_LEN);
        recPub.setExponent(stage, RSA_MOD_LEN, RSA_EXP_LEN);

        clearSession();
        if (restore) {
            // MK = OAEP-giải-mã(mkT) bằng khóa vận chuyển; DEK = giải W_DEK bằng MK. Sai -> 6A80, thẻ vẫn BLANK.
            short got = (short) -1;
            try {
                oaep.init(transportKp.getPrivate(), Cipher.MODE_DECRYPT);
                got = oaep.doFinal(stage, RECPUB_LEN, RSA_MOD_LEN, tmp, PT_OFF);
            } catch (CryptoException e) {
                got = (short) -1;
            }
            if (got != KEY_LEN) {
                clearSession();
                ISOException.throwIt(ISO7816.SW_WRONG_DATA);
            }
            mkKey.setKey(tmp, PT_OFF);
            Util.arrayFillNonAtomic(tmp, PT_OFF, KEY_LEN, (byte) 0);
            if (!unwrapKey(mkKey, AAD_DEK, (short) 7, stage, (short) 515, tmp, PT_OFF)) {
                clearSession();
                ISOException.throwIt(ISO7816.SW_WRONG_DATA);
            }
            Util.arrayFillNonAtomic(tmp, PT_OFF, KEY_LEN, (byte) 0);       // DEK chỉ để kiểm W_DEK hợp lệ
            Util.arrayCopyNonAtomic(stage, (short) 515, wDek, (short) 0, WRAP_LEN);
        } else {
            rnd.generateData(tmp, PT_OFF, KEY_LEN);                          // MK
            mkKey.setKey(tmp, PT_OFF);
            rnd.generateData(tmp, PT_OFF, KEY_LEN);                          // DEK
            wrapKey(mkKey, AAD_DEK, (short) 7, tmp, PT_OFF, wDek, (short) 0);
            Util.arrayFillNonAtomic(tmp, PT_OFF, KEY_LEN, (byte) 0);
        }
        // Thẻ còn BLANK nên ghi trực tiếp (không cần transaction); chỉ "công bố" bằng transaction ở cuối.
        rnd.generateData(saltPin, (short) 0, SALT_LEN);
        rnd.generateData(saltPuk, (short) 0, SALT_LEN);
        derive(buf, pinOff, n, saltPin, (short) 0, iter);
        Util.arrayCopyNonAtomic(tmp, V_OFF, tmp, VPIN_OFF, KEY_LEN);
        mkKey.getKey(tmp, PT_OFF);
        wrapKey(kekKey, AAD_MK_PIN, (short) 10, tmp, PT_OFF, wPin, (short) 0);
        derive(buf, pukOff, m, saltPuk, (short) 0, iter);
        Util.arrayCopyNonAtomic(tmp, V_OFF, tmp, VPUK_OFF, KEY_LEN);
        wrapKey(kekKey, AAD_MK_PUK, (short) 10, tmp, PT_OFF, wPuk, (short) 0);
        // Bản bọc cho Recovery: W_recovery = OAEP-SHA256(RecoveryPub, MK)
        short rl = (short) 0;
        try {
            oaep.init(recPub, Cipher.MODE_ENCRYPT);
            rl = oaep.doFinal(tmp, PT_OFF, KEY_LEN, wRecovery, (short) 0);
        } catch (CryptoException e) {
            rl = (short) 0;
        }
        Util.arrayFillNonAtomic(tmp, PT_OFF, KEY_LEN, (byte) 0);
        if (rl != RSA_MOD_LEN) {
            clearSession();
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
        // Khóa RSA xác thực MỚI (không bao giờ chuyển từ thẻ cũ, không nằm trong escrow); private bị bọc bằng MK -> W_AUTH
        keyPair.genKeyPair();
        wrapAuthKey();

        JCSystem.beginTransaction();
        Util.arrayCopy(buf, idsOff, cardId, (short) 0, ID_LEN);
        Util.arrayCopy(buf, (short) (idsOff + ID_LEN), keyId, (short) 0, ID_LEN);
        kdfIter = iter;
        pin.update(tmp, VPIN_OFF, (byte) KEY_LEN);
        puk.update(tmp, VPUK_OFF, (byte) KEY_LEN);
        flags = (byte) (FLAG_PIN_MUST_CHANGE | FLAG_ESCROW_PRESENT);
        hasKey = true;
        transportReady = false;
        state = STATE_INITIALIZED;
        JCSystem.commitTransaction();

        if (transportKp != null) {
            transportKp.getPrivate().clearKey();      // xóa khóa vận chuyển (dùng một lần)
        }
        clearSession();
        puk.reset();
        Util.arrayFillNonAtomic(stage, (short) 0, STAGE_SIZE, (byte) 0);
        stageLen[0] = (short) 0;
        wipeTmp();
        wipeData(buf, lc);
    }

    /** STAGE_WRITE (INS 62): đệm RAM stage[608], P1P2 = offset (0 = bắt đầu lại, sau đó nối tiếp). */
    private void stageWrite(APDU apdu) {
        byte[] buf = apdu.getBuffer();
        short lc = receive(apdu);
        if (lc > (short) 200) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        short offset = Util.getShort(buf, ISO7816.OFFSET_P1);
        if (offset == (short) 0) {
            stageLen[0] = (short) 0;
        }
        if (offset != stageLen[0] || (short) (offset + lc) > STAGE_SIZE) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
        Util.arrayCopyNonAtomic(buf, ISO7816.OFFSET_CDATA, stage, offset, lc);
        stageLen[0] = (short) (offset + lc);
    }

    /** EXPORT_ESCROW (INS 63): P1=0 W_recovery[256], P1=1 W_DEK[60]. Chỉ là bản mã nên không cần PIN. */
    private void exportEscrow(APDU apdu) {
        if (state == STATE_BLANK) {
            ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
        }
        byte[] buf = apdu.getBuffer();
        byte p1 = buf[ISO7816.OFFSET_P1];
        if (p1 == (byte) 0) {
            Util.arrayCopyNonAtomic(wRecovery, (short) 0, buf, (short) 0, RSA_MOD_LEN);
            apdu.setOutgoingAndSend((short) 0, RSA_MOD_LEN);
        } else if (p1 == (byte) 1) {
            Util.arrayCopyNonAtomic(wDek, (short) 0, buf, (short) 0, WRAP_LEN);
            apdu.setOutgoingAndSend((short) 0, WRAP_LEN);
        } else {
            ISOException.throwIt(ISO7816.SW_INCORRECT_P1P2);
        }
    }

    /** RESTORE_BEGIN (INS 64): chỉ BLANK; sinh cặp RSA-2048 khóa vận chuyển (private không xuất). */
    private void restoreBegin() {
        if (state != STATE_BLANK) {
            ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
        }
        try {
            if (transportKp == null) {
                KeyPair kp = new KeyPair(KeyPair.ALG_RSA_CRT, KeyBuilder.LENGTH_RSA_2048);
                ((RSAPublicKey) kp.getPublic()).setExponent(RSA_F4, (short) 0, RSA_EXP_LEN);
                transportKp = kp;
            }
        } catch (SystemException e) {
            ISOException.throwIt(ISO7816.SW_FILE_FULL);
        }
        transportReady = false;
        transportKp.genKeyPair();
        transportReady = true;
    }

    /** GET_TRANSPORT_KEY (INS 65): P1=0 modulus / P1=1 exponent; chỉ sau RESTORE_BEGIN khi còn BLANK. */
    private void getTransportKey(APDU apdu) {
        if (state != STATE_BLANK || !transportReady) {
            ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
        }
        byte[] buf = apdu.getBuffer();
        RSAPublicKey tp = (RSAPublicKey) transportKp.getPublic();
        short len;
        if (buf[ISO7816.OFFSET_P1] == (byte) 0) {
            len = tp.getModulus(buf, (short) 0);
        } else if (buf[ISO7816.OFFSET_P1] == (byte) 1) {
            len = tp.getExponent(buf, (short) 0);
        } else {
            ISOException.throwIt(ISO7816.SW_INCORRECT_P1P2);
            return;
        }
        apdu.setOutgoingAndSend((short) 0, len);
    }

    /** SET_CARD_STATE (INS 61): P1 = 02 ACTIVE / 03 BLOCKED; data = pukLen puk. */
    private void setCardState(APDU apdu) {
        if (state == STATE_BLANK) {
            ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
        }
        byte[] buf = apdu.getBuffer();
        byte target = buf[ISO7816.OFFSET_P1];
        short lc = receive(apdu);
        short pukLen = (short) (buf[ISO7816.OFFSET_CDATA] & 0x00FF);
        if (pukLen < PUK_MIN || pukLen > PUK_MAX || lc != (short) (pukLen + 1)) {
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
        derive(buf, (short) (ISO7816.OFFSET_CDATA + 1), pukLen, saltPuk, (short) 0, kdfIter);
        kekKey.clearKey();
        if (!puk.check(tmp, V_OFF, (byte) KEY_LEN)) {
            wipeData(buf, lc);
            throwVerifyFailed(puk);
        }
        puk.reset();
        wipeTmp();
        wipeData(buf, lc);
        state = target; // một byte: ghi nguyên tử
        if (target == STATE_BLOCKED) {
            clearSession(); // hủy phiên PIN + khóa dữ liệu
        }
    }

    // ------------------------------------------------------------------ ảnh chân dung (AES-256-GCM theo khối 192 B)

    private void getPhotoInfo(APDU apdu) {
        byte[] buf = apdu.getBuffer();
        byte fl = (byte) 0;
        if (photoLen > (short) 0) {
            fl = (byte) 1;
        }
        if (photoUploading) {
            fl = (byte) (fl | 2);
        }
        buf[0] = fl;
        Util.setShort(buf, (short) 1, photoLen);
        if (photoLen > (short) 0) {
            Util.arrayCopyNonAtomic(photoTag, (short) 0, buf, (short) 3, TAG8_LEN);
        } else {
            Util.arrayFillNonAtomic(buf, (short) 3, TAG8_LEN, (byte) 0);
        }
        short cap = (short) 0;
        if (photo != null) {
            cap = capacityOf((short) photo.length);
        }
        Util.setShort(buf, (short) 11, cap);
        Util.setShort(buf, (short) 13, JCSystem.getAvailableMemory(JCSystem.MEMORY_TYPE_PERSISTENT));
        Util.setShort(buf, (short) 15, PHOTO_MAX);
        apdu.setOutgoingAndSend((short) 0, (short) 17);
    }

    /**
     * Mở phiên ghi ảnh (thường hoặc raw): kiểm tra bộ nhớ, cấp phát nếu vùng cũ nhỏ hơn, vô hiệu ảnh cũ.
     * Thiếu bộ nhớ -> 6A84.
     */
    private void startPhotoUpload(short len, byte[] tag, short tagOff, boolean raw) {
        short need = storageSize(len);
        byte[] fresh = null;
        if (photo == null || (short) photo.length < need) {
            short avail = JCSystem.getAvailableMemory(JCSystem.MEMORY_TYPE_PERSISTENT);
            if (avail < (short) (need + PHOTO_RESERVE)) {
                ISOException.throwIt(ISO7816.SW_FILE_FULL);
            }
            try {
                fresh = new byte[need];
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
        photoRaw = raw;
        photoVerified = false;
        photoExpect = len;
        photoWritten = (short) 0;
        Util.arrayCopy(tag, tagOff, photoExpectTag, (short) 0, TAG8_LEN);
        JCSystem.commitTransaction();
        if (!raw) {
            rnd.generateData(photo, (short) 0, OBJ_PREFIX);      // prefix IV ngẫu nhiên mới cho ảnh này
        }
        photoHash.reset();
        if (replaced && JCSystem.isObjectDeletionSupported()) {
            JCSystem.requestObjectDeletion();
        }
    }

    private void photoBegin(APDU apdu) {
        requireWrite();
        byte[] buf = apdu.getBuffer();
        short lc = receive(apdu);
        if (lc != (short) (2 + TAG8_LEN)) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        short len = Util.getShort(buf, ISO7816.OFFSET_CDATA);
        if (len < (short) 1 || len > PHOTO_MAX) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
        startPhotoUpload(len, buf, (short) (ISO7816.OFFSET_CDATA + 2), false);
    }

    /** Nhận một khối ảnh gốc (192 B, gói cuối ngắn hơn): băm SHA-256 và MÃ HÓA ngay vào EEPROM (không lưu bản rõ). */
    private void photoWrite(APDU apdu) {
        requireWrite();
        if (!photoUploading || photoRaw) {
            ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
        }
        byte[] buf = apdu.getBuffer();
        short lc = receive(apdu);
        short offset = Util.getShort(buf, ISO7816.OFFSET_P1);
        boolean last = (short) (offset + lc) == photoExpect;
        if (lc > CHUNK || offset < (short) 0 || offset != photoWritten || (short) (offset + lc) > photoExpect
                || (offset % CHUNK) != (short) 0 || (!last && lc != CHUNK)) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
        short idx = (short) (offset / CHUNK);
        if (last) {
            photoHash.doFinal(buf, ISO7816.OFFSET_CDATA, lc, tmp, C_DIG);
            photoVerified = Util.arrayCompare(tmp, C_DIG, photoExpectTag, (short) 0, TAG8_LEN) == (byte) 0;
        } else {
            photoHash.update(buf, ISO7816.OFFSET_CDATA, lc);
        }
        encChunk(photo, idx, TYPE_PHOTO, photoExpect, photoExpectTag, (short) 0, buf, ISO7816.OFFSET_CDATA, lc);
        photoWritten = (short) (offset + lc); // một short: ghi nguyên tử
        wipeData(buf, lc);
    }

    /** Chốt ảnh: thẻ đã băm bản rõ khi nhận và so với tag ở BEGIN; sai thì bỏ ảnh (6A80). */
    private void photoCommit() {
        requireWrite();
        if (!photoUploading || photoRaw || photoWritten != photoExpect) {
            ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
        }
        boolean good = photoVerified;
        JCSystem.beginTransaction();
        photoUploading = false;
        photoVerified = false;
        if (good) {
            photoLen = photoExpect;
            Util.arrayCopy(photoExpectTag, (short) 0, photoTag, (short) 0, TAG8_LEN);
        }
        JCSystem.commitTransaction();
        if (!good) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
    }

    /** Đọc ảnh: P1P2 = offset (bội 192); thẻ giải mã khối, verifyTag đạt mới trả bản rõ. */
    private void photoRead(APDU apdu) {
        requireRead();
        if (photoLen <= (short) 0) {
            ISOException.throwIt(ISO7816.SW_FILE_NOT_FOUND);
        }
        byte[] buf = apdu.getBuffer();
        short offset = Util.getShort(buf, ISO7816.OFFSET_P1);
        if (offset < (short) 0 || offset >= photoLen || (offset % CHUNK) != (short) 0) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
        short le = apdu.setOutgoing();
        short n = (short) (photoLen - offset);
        if (n > CHUNK) {
            n = CHUNK;
        }
        if (!decChunk(photo, (short) (offset / CHUNK), TYPE_PHOTO, photoLen, photoTag, (short) 0, tmp, C_OUT, n)) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
        if (le > (short) 0 && le < n) {
            n = le;
        }
        apdu.setOutgoingLength(n);
        Util.arrayCopyNonAtomic(tmp, C_OUT, buf, (short) 0, n);
        wipeTmp();
        apdu.sendBytes((short) 0, n);
    }

    /** Xóa ảnh: ghi đè 0 rồi bỏ tham chiếu để giải phóng bộ nhớ bền. */
    private void photoDelete() {
        requireWrite();
        boolean had = photo != null;
        if (had) {
            Util.arrayFillNonAtomic(photo, (short) 0, (short) photo.length, (byte) 0);
        }
        JCSystem.beginTransaction();
        photo = null;
        photoLen = (short) 0;
        photoUploading = false;
        photoRaw = false;
        photoVerified = false;
        photoExpect = (short) 0;
        photoWritten = (short) 0;
        Util.arrayFill(photoTag, (short) 0, TAG8_LEN, (byte) 0);
        JCSystem.commitTransaction();
        if (had && JCSystem.isObjectDeletionSupported()) {
            JCSystem.requestObjectDeletion();
        }
    }

    // ------------------------------------------------------------------ thông tin cư dân (AES-256-GCM theo khối 192 B)

    /** Nhận một đoạn thông tin gốc vào RAM stage (offset 0 = bắt đầu lại). Chưa ghi EEPROM cho tới INFO_COMMIT. */
    private void infoWrite(APDU apdu) {
        requireWrite();
        byte[] buf = apdu.getBuffer();
        short lc = receive(apdu);
        if (lc > (short) 200) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        short offset = Util.getShort(buf, ISO7816.OFFSET_P1);
        if (offset == (short) 0) {
            stageLen[0] = (short) 0;
        }
        if (offset != stageLen[0] || (short) (offset + lc) > INFO_MAX) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
        Util.arrayCopyNonAtomic(buf, ISO7816.OFFSET_CDATA, stage, offset, lc);
        stageLen[0] = (short) (offset + lc);
        wipeData(buf, lc);
    }

    /** Mã hóa thông tin đã nhận (stage) theo khối, tag8 = 00x8; infoLen = 0 trong lúc ghi dở. */
    private void infoCommit(APDU apdu) {
        requireWrite();
        byte[] buf = apdu.getBuffer();
        short lc = receive(apdu);
        if (lc != (short) 2) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        short len = Util.getShort(buf, ISO7816.OFFSET_CDATA);
        if (len < (short) 1 || len > INFO_MAX || len != stageLen[0]) {
            ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
        }
        infoLen = (short) 0;                                   // dữ liệu cũ vô hiệu trước khi ghi đè
        infoRawActive = false;
        rnd.generateData(infoObj, (short) 0, OBJ_PREFIX);      // prefix mới mỗi lần ghi
        short chunks = (short) ((short) (len + 191) / CHUNK);
        for (short i = 0; i < chunks; i++) {
            short n = (short) (len - (short) (CHUNK * i));
            if (n > CHUNK) {
                n = CHUNK;
            }
            encChunk(infoObj, i, TYPE_INFO, len, ZERO8, (short) 0, stage, (short) (CHUNK * i), n);
        }
        infoLen = len;                                         // một short: ghi nguyên tử -> chốt
        Util.arrayFillNonAtomic(stage, (short) 0, STAGE_SIZE, (byte) 0);
        stageLen[0] = (short) 0;
    }

    private void infoRead(APDU apdu) {
        requireRead();
        if (infoLen <= (short) 0) {
            ISOException.throwIt(ISO7816.SW_FILE_NOT_FOUND);
        }
        byte[] buf = apdu.getBuffer();
        short offset = Util.getShort(buf, ISO7816.OFFSET_P1);
        if (offset < (short) 0 || offset >= infoLen || (offset % CHUNK) != (short) 0) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
        short le = apdu.setOutgoing();
        short n = (short) (infoLen - offset);
        if (n > CHUNK) {
            n = CHUNK;
        }
        if (!decChunk(infoObj, (short) (offset / CHUNK), TYPE_INFO, infoLen, ZERO8, (short) 0, tmp, C_OUT, n)) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
        if (le > (short) 0 && le < n) {
            n = le;
        }
        apdu.setOutgoingLength(n);
        Util.arrayCopyNonAtomic(tmp, C_OUT, buf, (short) 0, n);
        wipeTmp();
        apdu.sendBytes((short) 0, n);
    }

    private void infoStatus(APDU apdu) {
        byte[] buf = apdu.getBuffer();
        buf[0] = infoLen > (short) 0 ? (byte) 1 : (byte) 0;
        Util.setShort(buf, (short) 1, infoLen);
        Util.setShort(buf, (short) 3, INFO_MAX);
        apdu.setOutgoingAndSend((short) 0, (short) 5);
    }

    private void infoDelete() {
        requireWrite();
        infoLen = (short) 0;
        infoRawActive = false;
        Util.arrayFillNonAtomic(infoObj, (short) 0, (short) infoObj.length, (byte) 0);
        Util.arrayFillNonAtomic(stage, (short) 0, STAGE_SIZE, (byte) 0);
        stageLen[0] = (short) 0;
    }

    // ------------------------------------------------------------------ OBJ_RAW (bản mã nguyên văn: sao lưu / khôi phục)

    /** OBJ_RAW_READ (INS 90): P1 = type, data offset[2]; trả <= 240 B vùng lưu. Không cần PIN (chỉ là bản mã). */
    private void objRawRead(APDU apdu) {
        byte[] buf = apdu.getBuffer();
        byte type = buf[ISO7816.OFFSET_P1];
        if (type != TYPE_INFO && type != TYPE_PHOTO) {
            ISOException.throwIt(ISO7816.SW_INCORRECT_P1P2);
        }
        short lc = receive(apdu);
        if (lc != (short) 2) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        short offset = Util.getShort(buf, ISO7816.OFFSET_CDATA);
        byte[] area;
        short len;
        if (type == TYPE_INFO) {
            area = infoObj;
            len = infoLen;
        } else {
            area = photo;
            len = photoLen;
        }
        if (len <= (short) 0 || area == null) {
            ISOException.throwIt(ISO7816.SW_FILE_NOT_FOUND);
        }
        short total = storageSize(len);
        if (offset < (short) 0 || offset >= total) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
        short le = apdu.setOutgoing();
        short n = (short) (total - offset);
        if (n > RAW_READ_MAX) {
            n = RAW_READ_MAX;
        }
        if (le > (short) 0 && le < n) {
            n = le;
        }
        apdu.setOutgoingLength(n);
        apdu.sendBytesLong(area, offset, n);
    }

    /** OBJ_RAW_BEGIN (INS 91): P1 = type; data len[2] tag[8]. Chuẩn bị nhập bản mã sao lưu. */
    private void objRawBegin(APDU apdu) {
        requireWrite();
        byte[] buf = apdu.getBuffer();
        byte type = buf[ISO7816.OFFSET_P1];
        if (type != TYPE_INFO && type != TYPE_PHOTO) {
            ISOException.throwIt(ISO7816.SW_INCORRECT_P1P2);
        }
        short lc = receive(apdu);
        if (lc != (short) (2 + TAG8_LEN)) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        short len = Util.getShort(buf, ISO7816.OFFSET_CDATA);
        short tagOff = (short) (ISO7816.OFFSET_CDATA + 2);
        if (type == TYPE_INFO) {
            if (len < (short) 1 || len > INFO_MAX || !isZero(buf, tagOff, TAG8_LEN)) {
                ISOException.throwIt(ISO7816.SW_WRONG_DATA);
            }
            JCSystem.beginTransaction();
            infoLen = (short) 0;
            infoRawActive = true;
            infoRawLen = len;
            infoRawWritten = (short) 0;
            JCSystem.commitTransaction();
        } else {
            if (len < (short) 1 || len > PHOTO_MAX) {
                ISOException.throwIt(ISO7816.SW_WRONG_DATA);
            }
            startPhotoUpload(len, buf, tagOff, true);
        }
    }

    /** OBJ_RAW_WRITE (INS 92): P1 = type; data offset[2] bytes[<=190]; nối tiếp. */
    private void objRawWrite(APDU apdu) {
        requireWrite();
        byte[] buf = apdu.getBuffer();
        byte type = buf[ISO7816.OFFSET_P1];
        if (type != TYPE_INFO && type != TYPE_PHOTO) {
            ISOException.throwIt(ISO7816.SW_INCORRECT_P1P2);
        }
        short lc = receive(apdu);
        if (lc < (short) 3 || lc > (short) (2 + RAW_WRITE_MAX)) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        short offset = Util.getShort(buf, ISO7816.OFFSET_CDATA);
        short n = (short) (lc - 2);
        byte[] area;
        short total;
        short written;
        if (type == TYPE_INFO) {
            if (!infoRawActive) {
                ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
            }
            area = infoObj;
            total = storageSize(infoRawLen);
            written = infoRawWritten;
        } else {
            if (!photoUploading || !photoRaw) {
                ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
            }
            area = photo;
            total = storageSize(photoExpect);
            written = photoWritten;
        }
        if (offset < (short) 0 || offset != written || (short) (offset + n) > total) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
        Util.arrayCopyNonAtomic(buf, (short) (ISO7816.OFFSET_CDATA + 2), area, offset, n);
        if (type == TYPE_INFO) {
            infoRawWritten = (short) (offset + n);
        } else {
            photoWritten = (short) (offset + n);
        }
        wipeData(buf, lc);
    }

    /** OBJ_RAW_COMMIT (INS 93): giải mã TOÀN BỘ khối bằng DEK hiện có và kiểm tag GCM (ảnh: cả SHA-256); sai -> 6A80, bỏ đối tượng. */
    private void objRawCommit(APDU apdu) {
        requireWrite();
        byte[] buf = apdu.getBuffer();
        byte type = buf[ISO7816.OFFSET_P1];
        if (type != TYPE_INFO && type != TYPE_PHOTO) {
            ISOException.throwIt(ISO7816.SW_INCORRECT_P1P2);
        }
        boolean good;
        if (type == TYPE_INFO) {
            if (!infoRawActive || infoRawWritten != storageSize(infoRawLen)) {
                ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
            }
            good = verifyObject(infoObj, TYPE_INFO, infoRawLen, ZERO8, (short) 0);
            JCSystem.beginTransaction();
            infoRawActive = false;
            infoLen = good ? infoRawLen : (short) 0;
            JCSystem.commitTransaction();
        } else {
            if (!photoUploading || !photoRaw || photoWritten != storageSize(photoExpect)) {
                ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
            }
            good = verifyObject(photo, TYPE_PHOTO, photoExpect, photoExpectTag, (short) 0);
            JCSystem.beginTransaction();
            photoUploading = false;
            photoRaw = false;
            photoVerified = false;
            if (good) {
                photoLen = photoExpect;
                Util.arrayCopy(photoExpectTag, (short) 0, photoTag, (short) 0, TAG8_LEN);
            } else {
                photoLen = (short) 0;
            }
            JCSystem.commitTransaction();
        }
        if (!good) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
    }
}
