package com.smartresident.card;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.PSSParameterSpec;
import java.security.spec.RSAKeyGenParameterSpec;
import java.security.spec.RSAPrivateCrtKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Thẻ ảo (phần mềm) cài đúng giao thức APDU v2 của docs/APDU_SPEC.md, cùng máy trạng thái và mã SW như applet thật:
 * BLANK -&gt; PERSONALIZE (hoặc RESTORE_BEGIN + PERSONALIZE_RESTORE) -&gt; INITIALIZED -&gt; ACTIVE/BLOCKED, PIN retry 3, PUK retry 5.
 *
 * <p>Mật mã (JCE, byte-compatible với applet): KEK_PIN/KEK_PUK = PBKDF2-HMAC-SHA256 (salt 16 B, {@code kdfIter} vòng, 32 B);
 * verifier {@code V = SHA-256(0x56 ‖ T)}; bọc khóa AES-256-GCM {@code iv[12] ‖ ct[32] ‖ tag[16]} với AAD ASCII
 * ({@code SRC.MK.PIN}, {@code SRC.MK.PUK}, {@code SRC.DEK}); dữ liệu (ảnh/thông tin) mã hóa theo khối 192 B bằng AES-256-GCM
 * (IV = prefix[8] ‖ i, AAD = {@code "SRC.OBJ" ‖ type ‖ len ‖ i ‖ tag8}); W_recovery và mkT = RSA-OAEP SHA-256/MGF1-SHA-256;
 * chữ ký RSASSA-PSS (SHA-256, MGF1-SHA-256, salt 32 B). Khóa riêng RSA xác thực được sinh lúc PERSONALIZE rồi chỉ lưu dạng bọc
 * {@code W_AUTH = iv[12] ‖ AES-256-GCM(MK, P‖Q‖DP1‖DQ1‖PQ: 5 × 128 B)‖tag} (668 B) với AAD {@code SRC.AUTH} (khóa gốc bị xóa); nó chỉ được giải bọc vào RAM
 * sau VERIFY_PIN thành công (cùng lúc MK/DEK) nên SIGN_CHALLENGE cần PIN đã xác thực. Khóa này KHÔNG nằm trong escrow/W_recovery.
 *
 * <p>Đồng thời đóng vai "reader ảo": {@link #insertBlankCard()}, {@link #insertCard()}, {@link #removeCard()}, {@link #reset()}.
 *
 * <p>Persist (mô phỏng EEPROM): mặc định bật, ghi vào {@code ~/.smartresident/sim-card.bin} sau mỗi lệnh làm thay đổi
 * trạng thái bền (salt/verifier/bản bọc khóa gồm W_AUTH, bản mã dữ liệu, bộ đếm; KHÔNG có khóa riêng RSA ở dạng rõ). Định dạng nhị
 * phân tự định nghĩa (FILE_VERSION 5; tệp phiên bản cũ bị bỏ và thẻ bắt đầu BLANK), không dùng Java serialization. Đây chỉ là mô
 * phỏng phục vụ demo, KHÔNG phải kho khóa an toàn: khóa riêng RSA/MK/DEK chỉ an toàn bằng PIN (PBKDF2) như trên thẻ thật; chỉ
 * khóa vận chuyển tạm của RESTORE_BEGIN (đến PERSONALIZE_RESTORE) còn nằm rõ trong tệp. MK/DEK/khóa RSA đã giải bọc/phiên PIN
 * không bao giờ được lưu.
 */
public final class SimulatedCardTransport implements CardTransport {

    public static final String READER_NAME = "Simulator (phần mềm)";
    public static final Path DEFAULT_FILE = Path.of(System.getProperty("user.home"), ".smartresident", "sim-card.bin");

    private static final Logger LOG = Logger.getLogger("com.smartresident.card.sim");
    private static final int MAGIC = 0x53524353; // "SRCS"
    private static final int FILE_VERSION = 5;   // 5: khóa RSA xác thực chỉ lưu bọc (W_AUTH, AAD SRC.AUTH); tệp cũ -> BLANK

    private static final byte[] AAD_MK_PIN = ascii("SRC.MK.PIN");
    private static final byte[] AAD_MK_PUK = ascii("SRC.MK.PUK");
    private static final byte[] AAD_DEK = ascii("SRC.DEK");
    private static final byte[] AAD_AUTH = ascii("SRC.AUTH");
    private static final byte[] AAD_OBJ = ascii("SRC.OBJ");
    private static final int VERIFIER_TAG = 0x56;

    /** Một đối tượng dữ liệu mã hóa trên thẻ (EEPROM): vùng lưu {@code prefix[8] ‖ (ct ‖ tag)*}. */
    private static final class Obj {
        byte[] region;                       // vùng đã cấp phát (có thể lớn hơn kích thước đối tượng hiện tại)
        int len;                             // 0 = chưa có (hoặc đang ghi dở)
        byte[] tag8 = new byte[Apdu.PHOTO_TAG_LEN];
    }

    /** Dữ liệu bền của thẻ (mô phỏng EEPROM). */
    private static final class CardData {
        int state = Apdu.STATE_BLANK;
        int flags;
        int pinTries = Apdu.PIN_MAX_TRIES;
        int pukTries = Apdu.PUK_MAX_TRIES;
        byte[] cardId = new byte[16];
        byte[] keyId = new byte[16];
        int kdfIter;
        byte[] wAuth;                        // W_AUTH (668 B) = iv[12] ‖ AES-GCM(MK, P‖Q‖DP1‖DQ1‖PQ) ‖ tag[16]; AAD "SRC.AUTH"
        byte[] publicRaw;
        byte[] saltPin, saltPuk;
        byte[] verPin, verPuk;               // SHA-256(0x56 ‖ T)
        byte[] wPin, wPuk, wDek;             // 60 B
        byte[] wRecovery;                    // 256 B
        final Obj info = new Obj();
        final Obj photo = new Obj();
        // khóa vận chuyển (chỉ sau RESTORE_BEGIN, trước PERSONALIZE_RESTORE)
        PrivateKey transportKey;
        byte[] transportPkcs8;
        byte[] transportPub;

        boolean hasKey() { return wAuth != null; }
    }

    private final SecureRandom random = new SecureRandom();
    private final List<Runnable> changeListeners = new CopyOnWriteArrayList<>();
    private Path file;
    private boolean persist;

    private CardData card;          // thẻ vật lý hiện có (null = chưa có thẻ nào)
    private boolean inserted;
    private boolean selected;
    // --- RAM của applet (xóa khi deselect / RESET_SESSION)
    private boolean pinVerified;
    private byte[] mk;                  // chỉ có sau VERIFY_PIN thành công
    private byte[] dek;
    private PrivateKey authKey;         // khóa riêng RSA đã giải bọc (transient): chỉ sau VERIFY_PIN thành công
    private final byte[] stage = new byte[Apdu.STAGE_SIZE];
    private int stagedLen;
    // phiên ghi đối tượng (PHOTO_* hoặc OBJ_RAW_*)
    private int upType;                 // 0 = không có; 1/2 = loại đối tượng đang ghi
    private boolean upRaw;
    private int upLen;
    private byte[] upTag = new byte[Apdu.PHOTO_TAG_LEN];
    private int upWritten;
    private MessageDigest upDigest;     // chỉ khi ghi ảnh bằng PHOTO_WRITE
    private boolean upDigestOk;
    private long epoch;
    private int removeCountdown = -1;
    private boolean dirty;
    /** Bộ nhớ bền còn trống (byte) khi chưa cấp phát ảnh — mô phỏng EEPROM của thẻ; chỉnh được để thử trường hợp hết bộ nhớ. */
    private int persistentMemory = 12 * 1024;
    private volatile String writeError;
    private volatile String loadError;

    /** Thẻ ảo mặc định: persist bật, file {@link #DEFAULT_FILE}. */
    public SimulatedCardTransport() { this(DEFAULT_FILE); }

    /** @param persistFile null = không lưu (thuần bộ nhớ). */
    public SimulatedCardTransport(Path persistFile) {
        this.file = persistFile;
        this.persist = persistFile != null;
    }

    // ------------------------------------------------------------------ điều khiển "reader ảo"

    /** Cắm một thẻ trống mới (thay thế thẻ hiện có). */
    public void insertBlankCard() {
        synchronized (this) {
            card = new CardData();
            inserted = true;
            resetSessionLocked();
            epoch++;
            dirty = true;
            saveIfDirty();
        }
        fireChanged();
    }

    /** Cắm thẻ đã có (nạp từ tệp persist nếu bộ nhớ chưa có); nếu chưa từng có thẻ thì cắm thẻ trống. */
    public void insertCard() {
        synchronized (this) {
            if (inserted) {
                return;
            }
            if (card == null && persist) {
                card = load();
            }
            if (card == null) {
                card = new CardData();
                dirty = true;
                saveIfDirty();
            }
            inserted = true;
            resetSessionLocked();
            epoch++;
        }
        fireChanged();
    }

    /** Rút thẻ (dữ liệu bền vẫn giữ để cắm lại). */
    public void removeCard() {
        synchronized (this) {
            if (!inserted) {
                return;
            }
            removeLocked();
        }
        fireChanged();
    }

    /** Reset thẻ (như tắt/bật nguồn): hủy phiên (applet chưa SELECT, PIN chưa verify); dữ liệu bền giữ nguyên. */
    public void reset() {
        synchronized (this) {
            resetSessionLocked();
            epoch++;
        }
        fireChanged();
    }

    /** Xóa sạch: bỏ thẻ hiện có, xóa tệp persist, thay bằng thẻ trống mới (giữ trạng thái cắm/rút). */
    public void factoryReset() {
        synchronized (this) {
            card = new CardData();
            resetSessionLocked();
            epoch++;
            if (persist && file != null) {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException e) {
                    recordPersistError("xóa", e);
                }
            }
        }
        fireChanged();
    }

    /** Đặt tổng bộ nhớ bền còn trống (byte) của thẻ ảo khi chưa có ảnh; dùng để thử cảnh báo "không đủ bộ nhớ". */
    public synchronized void setPersistentMemory(int bytes) { this.persistentMemory = Math.max(0, bytes); }

    public synchronized int persistentMemory() { return persistentMemory; }

    public synchronized boolean isCardInserted() { return inserted; }

    /** Trạng thái thẻ (byte như GET_CARD_STATE) hoặc -1 nếu chưa có thẻ trong bộ nhớ. Dùng cho UI demo/test. */
    public synchronized int currentCardState() { return card == null ? -1 : card.state; }

    public synchronized boolean isPersistEnabled() { return persist; }

    /** Bật/tắt lưu EEPROM mô phỏng. Khi bật sẽ ghi trạng thái hiện tại ngay. */
    public synchronized void setPersistEnabled(boolean enabled) {
        this.persist = enabled && file != null;
        if (persist && card != null) {
            dirty = true;
            saveIfDirty();
        }
    }

    public synchronized void setPersistFile(Path f) {
        this.file = f;
        this.persist = f != null;
    }

    public synchronized Path persistFile() { return file; }

    /** Lỗi persist gần nhất (null nếu không có) — không chứa dữ liệu bí mật. */
    public String lastPersistError() { return writeError != null ? writeError : loadError; }

    /** Giả lập mất thẻ giữa chừng: sau n lệnh APDU nữa thẻ bị rút (n=0: lệnh kế tiếp đã thấy mất thẻ). */
    public synchronized void removeCardAfterCommands(int n) { removeCountdown = n; }

    /** Đăng ký callback khi trạng thái cắm/rút/reset thay đổi (gọi từ thread thực hiện thao tác). */
    public void addChangeListener(Runnable r) { changeListeners.add(r); }

    public void removeChangeListener(Runnable r) { changeListeners.remove(r); }

    private void fireChanged() {
        for (Runnable r : changeListeners) {
            try {
                r.run();
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "Change listener lỗi", e);
            }
        }
    }

    // ------------------------------------------------------------------ CardTransport

    @Override
    public String readerName() { return READER_NAME; }

    @Override
    public synchronized boolean isCardPresent() { return inserted; }

    @Override
    public synchronized long sessionEpoch() { return epoch; }

    @Override
    public void close() { /* thẻ ảo luôn sẵn sàng; không có tài nguyên để giải phóng */ }

    @Override
    public byte[] transmit(byte[] apdu) throws AppException {
        boolean removedNow = false;
        byte[] resp;
        synchronized (this) {
            if (inserted && removeCountdown == 0) {
                removeCountdown = -1;
                removeLocked();
                removedNow = true;
            } else if (inserted && removeCountdown > 0) {
                removeCountdown--;
            }
            if (!inserted) {
                resp = null;
            } else {
                try {
                    resp = process(apdu);
                } catch (RuntimeException | GeneralSecurityException e) {
                    LOG.log(Level.WARNING, "Thẻ ảo: lỗi nội bộ khi xử lý APDU", e);
                    resp = sw(Apdu.SW_UNKNOWN);
                }
                saveIfDirty();
            }
        }
        if (removedNow) {
            fireChanged();
        }
        if (resp == null) {
            throw new AppException(ErrorCode.CARD_NOT_PRESENT);
        }
        return resp;
    }

    // ------------------------------------------------------------------ xử lý APDU

    private byte[] process(byte[] apdu) throws GeneralSecurityException {
        if (apdu == null || apdu.length < 4) {
            return sw(Apdu.SW_WRONG_LENGTH);
        }
        int cla = apdu[0] & 0xFF;
        int ins = apdu[1] & 0xFF;
        int p1 = apdu[2] & 0xFF;
        int p2 = apdu[3] & 0xFF;
        byte[] data = new byte[0];
        if (apdu.length > 5) {
            int lc = apdu[4] & 0xFF;
            if (apdu.length != 5 + lc && apdu.length != 6 + lc) {
                return sw(Apdu.SW_WRONG_LENGTH);
            }
            data = Arrays.copyOfRange(apdu, 5, 5 + lc);
        }
        try {
            if (cla == 0x00 && ins == 0xA4) {
                return doSelect(p1, data);
            }
            if (cla != Apdu.CLA) {
                wipeStage();
                return sw(Apdu.SW_CLA_NOT_SUPPORTED);
            }
            if (!selected) {
                return sw(Apdu.SW_INS_NOT_SUPPORTED); // applet chưa được SELECT
            }
            byte[] resp = switch (ins) {
                case Apdu.INS_GET_CARD_INFO -> noData(data) ? cardInfo() : sw(Apdu.SW_WRONG_LENGTH);
                case Apdu.INS_GET_CARD_STATE -> noData(data) ? ok(new byte[] {(byte) card.state}) : sw(Apdu.SW_WRONG_LENGTH);
                case Apdu.INS_VERIFY_PIN -> verifyPin(data);
                case Apdu.INS_CHANGE_PIN -> changePin(data);
                case Apdu.INS_UNBLOCK_PIN -> unblockPin(data);
                case Apdu.INS_GET_PUBLIC_KEY -> noData(data) ? getPublicKey(p1) : sw(Apdu.SW_WRONG_LENGTH);
                case Apdu.INS_GET_KEY_INFO -> noData(data) ? getKeyInfo() : sw(Apdu.SW_WRONG_LENGTH);
                case Apdu.INS_SIGN_CHALLENGE -> signChallenge(data);
                case Apdu.INS_SIGN_TRANSACTION -> signTransaction(data);
                case Apdu.INS_RESET_SESSION -> {
                    clearSession();
                    yield sw(Apdu.SW_OK);
                }
                case Apdu.INS_PERSONALIZE -> personalize(data, false);
                case Apdu.INS_SET_CARD_STATE -> setCardState(p1, data);
                case Apdu.INS_STAGE_WRITE -> stageWrite((p1 << 8) | p2, data);
                case Apdu.INS_EXPORT_ESCROW -> noData(data) ? exportEscrow(p1) : sw(Apdu.SW_WRONG_LENGTH);
                case Apdu.INS_RESTORE_BEGIN -> noData(data) ? restoreBegin() : sw(Apdu.SW_WRONG_LENGTH);
                case Apdu.INS_GET_TRANSPORT_KEY -> noData(data) ? getTransportKey(p1) : sw(Apdu.SW_WRONG_LENGTH);
                case Apdu.INS_PERSONALIZE_RESTORE -> personalize(data, true);
                case Apdu.INS_GET_PHOTO_INFO -> noData(data) ? photoInfo() : sw(Apdu.SW_WRONG_LENGTH);
                case Apdu.INS_PHOTO_BEGIN -> photoBegin(data);
                case Apdu.INS_PHOTO_WRITE -> photoWrite((p1 << 8) | p2, data);
                case Apdu.INS_PHOTO_COMMIT -> noData(data) ? photoCommit() : sw(Apdu.SW_WRONG_LENGTH);
                case Apdu.INS_PHOTO_READ -> photoRead((p1 << 8) | p2);
                case Apdu.INS_PHOTO_DELETE -> noData(data) ? photoDelete() : sw(Apdu.SW_WRONG_LENGTH);
                case Apdu.INS_INFO_WRITE -> infoWrite((p1 << 8) | p2, data);
                case Apdu.INS_INFO_COMMIT -> infoCommit(data);
                case Apdu.INS_INFO_READ -> infoRead((p1 << 8) | p2);
                case Apdu.INS_INFO_STATUS -> noData(data) ? infoStatus() : sw(Apdu.SW_WRONG_LENGTH);
                case Apdu.INS_INFO_DELETE -> noData(data) ? infoDelete() : sw(Apdu.SW_WRONG_LENGTH);
                case Apdu.INS_OBJ_RAW_READ -> objRawRead(p1, data);
                case Apdu.INS_OBJ_RAW_BEGIN -> objRawBegin(p1, data);
                case Apdu.INS_OBJ_RAW_WRITE -> objRawWrite(p1, data);
                case Apdu.INS_OBJ_RAW_COMMIT -> noData(data) ? objRawCommit(p1) : sw(Apdu.SW_WRONG_LENGTH);
                default -> sw(Apdu.SW_INS_NOT_SUPPORTED);
            };
            if (swOf(resp) != Apdu.SW_OK) {
                wipeStage();   // APDU_SPEC 6b.3: mọi lỗi xóa stage; STAGE_WRITE/INFO_WRITE dở dang phải ghi lại từ offset 0
            }
            return resp;
        } finally {
            Arrays.fill(data, (byte) 0);
        }
    }

    private static boolean noData(byte[] d) { return d.length == 0; }

    /** SW (2 byte cuối) của một phản hồi. */
    private static int swOf(byte[] resp) {
        return ((resp[resp.length - 2] & 0xFF) << 8) | (resp[resp.length - 1] & 0xFF);
    }

    /** Xóa stage RAM (không đụng phiên ghi ảnh dở: ở applet đó là cờ EEPROM). */
    private void wipeStage() {
        Arrays.fill(stage, (byte) 0);
        stagedLen = 0;
    }

    private byte[] doSelect(int p1, byte[] data) {
        if (p1 != 0x04) {
            return sw(Apdu.SW_NOT_FOUND);
        }
        if (!Arrays.equals(data, Apdu.AID)) {
            return sw(Apdu.SW_NOT_FOUND);
        }
        selected = true;
        clearSession();
        wipeVolatile();
        return sw(Apdu.SW_OK);
    }

    private byte[] cardInfo() {
        byte[] r = new byte[Apdu.CARD_INFO_LEN];
        System.arraycopy(card.cardId, 0, r, 0, 16);
        r[16] = Apdu.APPLET_VER_MAJOR;
        r[17] = Apdu.APPLET_VER_MINOR;
        r[18] = (byte) card.state;
        r[19] = (byte) card.flags;
        r[20] = (byte) card.pinTries;
        r[21] = (byte) card.pukTries;
        r[22] = (byte) (card.kdfIter >> 8);
        r[23] = (byte) card.kdfIter;
        return ok(r);
    }

    private boolean pinUsable() { return card.state == Apdu.STATE_INITIALIZED || card.state == Apdu.STATE_ACTIVE; }

    private boolean mustChange() { return (card.flags & Apdu.FLAG_PIN_MUST_CHANGE) != 0; }

    // ------------------------------------------------------------------ PIN / PUK

    private byte[] verifyPin(byte[] d) throws GeneralSecurityException {
        if (!pinUsable()) {
            return sw(Apdu.SW_CONDITIONS_NOT_SATISFIED);
        }
        if (d.length < 1 || (d[0] & 0xFF) + 1 != d.length || !validPinLen(d[0] & 0xFF)) {
            return sw(Apdu.SW_WRONG_LENGTH);
        }
        int n = d[0] & 0xFF;
        if (card.pinTries == 0) {
            clearSession();   // PIN khóa: phiên PIN đang mở (nếu có) và khóa RSA bị hủy
            return sw(Apdu.SW_AUTH_BLOCKED);
        }
        // như applet: không kiểm chữ số ở VERIFY_PIN, ký tự lạ chỉ là PIN sai (tốn một lần PBKDF2 đầy đủ)
        byte[] t = kdf(d, 1, n, card.saltPin, card.kdfIter);
        byte[] v = verifier(t);
        boolean good = MessageDigest.isEqual(v, card.verPin);
        Arrays.fill(v, (byte) 0);
        if (good) {
            byte[] m = unwrap(t, card.wPin, AAD_MK_PIN);
            byte[] k = m == null ? null : unwrap(m, card.wDek, AAD_DEK);
            byte[] pk = k == null ? null : unwrapVar(m, card.wAuth, AAD_AUTH);   // thứ tự: W_PIN, W_DEK, W_AUTH
            Arrays.fill(t, (byte) 0);
            clearSession();
            PrivateKey ak = pk == null ? null : authKeyFromComponents(pk, card.publicRaw);
            wipe(pk);
            if (k == null || ak == null) {
                wipe(m);
                wipe(k);
                return sw(Apdu.SW_UNKNOWN);   // verifier khớp nhưng tag GCM của W_PIN/W_DEK/W_AUTH sai (EEPROM hỏng): 6F00 (6b.6)
            }
            card.pinTries = Apdu.PIN_MAX_TRIES;
            pinVerified = true;
            mk = m;
            dek = k;
            authKey = ak;
            dirty = true;
            return sw(Apdu.SW_OK);
        }
        Arrays.fill(t, (byte) 0);
        clearSession();
        card.pinTries--;
        dirty = true;
        return card.pinTries == 0 ? sw(Apdu.SW_AUTH_BLOCKED) : sw(Apdu.SW_VERIFY_FAILED_BASE | card.pinTries);
    }

    private byte[] changePin(byte[] d) throws GeneralSecurityException {
        if (!pinUsable()) {
            return sw(Apdu.SW_CONDITIONS_NOT_SATISFIED);
        }
        if (d.length < 1 || (d[0] & 0xFF) + 1 != d.length) {
            return sw(Apdu.SW_WRONG_LENGTH);
        }
        if (!pinVerified || mk == null) {
            return sw(Apdu.SW_SECURITY_NOT_SATISFIED);
        }
        int n = d[0] & 0xFF;
        if (!Apdu.isPinFormat(d, 1, n)) {
            return sw(Apdu.SW_WRONG_DATA);
        }
        setPin(d, 1, n, mk);   // salt mới, KEK mới, ghi lại W_PIN + verifier; MK/DEK/dữ liệu không đổi
        card.flags &= ~Apdu.FLAG_PIN_MUST_CHANGE;
        card.pinTries = Apdu.PIN_MAX_TRIES;
        dirty = true;
        return sw(Apdu.SW_OK);
    }

    private byte[] unblockPin(byte[] d) throws GeneralSecurityException {
        if (!pinUsable()) {
            return sw(Apdu.SW_CONDITIONS_NOT_SATISFIED);
        }
        if (d.length < 2) {
            return sw(Apdu.SW_WRONG_LENGTH);
        }
        int pukLen = d[0] & 0xFF;
        if (pukLen < Apdu.PUK_MIN_LEN || pukLen > Apdu.PUK_MAX_LEN || d.length < 1 + pukLen + 1) {
            return sw(Apdu.SW_WRONG_LENGTH);
        }
        int newLen = d[1 + pukLen] & 0xFF;
        int newOff = 1 + pukLen + 1;
        if (d.length != newOff + newLen) {
            return sw(Apdu.SW_WRONG_LENGTH);
        }
        // định dạng PIN mới (và PUK) kiểm TRƯỚC khi trừ lượt PUK
        if (!Apdu.isPinFormat(d, newOff, newLen)) {
            return sw(Apdu.SW_WRONG_DATA);
        }
        if (card.pukTries == 0) {
            return sw(Apdu.SW_AUTH_BLOCKED);
        }
        clearSession();   // như applet: phiên PIN/MK/DEK bị hủy trước khi thử PUK
        byte[] t = kdf(d, 1, pukLen, card.saltPuk, card.kdfIter);
        byte[] v = verifier(t);
        boolean good = MessageDigest.isEqual(v, card.verPuk);
        Arrays.fill(v, (byte) 0);
        if (!good) {
            Arrays.fill(t, (byte) 0);
            card.pukTries--;
            dirty = true;
            return card.pukTries == 0 ? sw(Apdu.SW_AUTH_BLOCKED) : sw(Apdu.SW_VERIFY_FAILED_BASE | card.pukTries);
        }
        byte[] m = unwrap(t, card.wPuk, AAD_MK_PUK);   // KEK_PUK mở MK
        Arrays.fill(t, (byte) 0);
        byte[] chk = m == null ? null : unwrapVar(m, card.wAuth, AAD_AUTH);   // kiểm toàn vẹn W_AUTH (không nạp khóa vào RAM)
        if (m == null || chk == null) {
            wipe(m);
            wipe(chk);
            return sw(Apdu.SW_UNKNOWN);   // verifier PUK khớp nhưng tag W_PUK/W_AUTH sai: 6F00 (6b.6)
        }
        wipe(chk);
        setPin(d, newOff, newLen, m);                  // KEK mới từ PIN mới -> W_PIN mới; dữ liệu không đổi
        wipe(m);
        card.pinTries = Apdu.PIN_MAX_TRIES;
        card.pukTries = Apdu.PUK_MAX_TRIES;
        card.flags &= ~Apdu.FLAG_PIN_MUST_CHANGE;
        clearSession();
        dirty = true;
        return sw(Apdu.SW_OK);
    }

    private byte[] setCardState(int newState, byte[] d) throws GeneralSecurityException {
        if (card.state == Apdu.STATE_BLANK) {
            return sw(Apdu.SW_CONDITIONS_NOT_SATISFIED);
        }
        if (d.length < 1) {
            return sw(Apdu.SW_WRONG_LENGTH);
        }
        int pukLen = d[0] & 0xFF;
        if (pukLen < Apdu.PUK_MIN_LEN || pukLen > Apdu.PUK_MAX_LEN || d.length != 1 + pukLen) {
            return sw(Apdu.SW_WRONG_LENGTH);
        }
        int cur = card.state;
        if (newState == Apdu.STATE_ACTIVE) {
            if (cur != Apdu.STATE_INITIALIZED && cur != Apdu.STATE_BLOCKED) {
                return sw(Apdu.SW_CONDITIONS_NOT_SATISFIED);
            }
        } else if (newState == Apdu.STATE_BLOCKED) {
            if (cur != Apdu.STATE_INITIALIZED && cur != Apdu.STATE_ACTIVE) {
                return sw(Apdu.SW_CONDITIONS_NOT_SATISFIED);
            }
        } else {
            return sw(Apdu.SW_WRONG_DATA);
        }
        if (card.pukTries == 0) {
            return sw(Apdu.SW_AUTH_BLOCKED);
        }
        byte[] t = kdf(d, 1, pukLen, card.saltPuk, card.kdfIter);
        byte[] v = verifier(t);
        boolean good = MessageDigest.isEqual(v, card.verPuk);
        Arrays.fill(v, (byte) 0);
        Arrays.fill(t, (byte) 0);
        if (!good) {
            card.pukTries--;
            dirty = true;
            return card.pukTries == 0 ? sw(Apdu.SW_AUTH_BLOCKED) : sw(Apdu.SW_VERIFY_FAILED_BASE | card.pukTries);
        }
        card.pukTries = Apdu.PUK_MAX_TRIES;
        card.state = newState;
        if (newState == Apdu.STATE_BLOCKED) {
            clearSession();   // chỉ BLOCKED hủy phiên PIN + khóa dữ liệu (như applet)
        }
        dirty = true;
        return sw(Apdu.SW_OK);
    }

    // ------------------------------------------------------------------ khóa xác thực RSA

    private byte[] getPublicKey(int p1) {
        if (!card.hasKey()) {
            return sw(Apdu.SW_NOT_FOUND);
        }
        if (p1 == 0) {
            return ok(Arrays.copyOfRange(card.publicRaw, 0, Apdu.RSA_MODULUS_LEN));
        }
        if (p1 == 1) {
            return ok(Arrays.copyOfRange(card.publicRaw, Apdu.RSA_MODULUS_LEN, Apdu.PUBLIC_KEY_LEN));
        }
        return sw(Apdu.SW_INCORRECT_P1P2);
    }

    private byte[] getKeyInfo() throws GeneralSecurityException {
        if (!card.hasKey()) {
            return sw(Apdu.SW_NOT_FOUND);
        }
        byte[] r = new byte[51];
        System.arraycopy(card.keyId, 0, r, 0, 16);
        r[16] = Apdu.ALG_RSA2048_PSS_SHA256;
        r[17] = 0x08;
        r[18] = 0x00; // 2048 = 0x0800
        byte[] fp = MessageDigest.getInstance("SHA-256").digest(card.publicRaw);
        System.arraycopy(fp, 0, r, 19, 32);
        return ok(r);
    }

    /**
     * SIGN_CHALLENGE: xác thực THẺ — ACTIVE + PIN đã verify (khóa riêng RSA chỉ được giải bọc sau VERIFY_PIN; chưa có -> 6982),
     * operation = CARD_AUTH. Vẫn chạy khi PIN_MUST_CHANGE đang bật (khác SIGN_TRANSACTION).
     */
    private byte[] signChallenge(byte[] payload) throws GeneralSecurityException {
        if (card.state != Apdu.STATE_ACTIVE) {
            return sw(Apdu.SW_CONDITIONS_NOT_SATISFIED);
        }
        if (!pinVerified || authKey == null) {
            return sw(Apdu.SW_SECURITY_NOT_SATISFIED);
        }
        if (payload.length < 5 || payload.length > Apdu.MAX_PAYLOAD) {
            return sw(Apdu.SW_WRONG_LENGTH);
        }
        int op = operationOf(payload);
        if (op != 0x0001) {
            return sw(Apdu.SW_WRONG_DATA);
        }
        return ok(pssSign(payload));
    }

    /** SIGN_TRANSACTION: ACTIVE + PIN đã verify + PIN_MUST_CHANGE = 0, operation 0003..0007. */
    private byte[] signTransaction(byte[] payload) throws GeneralSecurityException {
        if (card.state != Apdu.STATE_ACTIVE) {
            return sw(Apdu.SW_CONDITIONS_NOT_SATISFIED);
        }
        if (!pinVerified || authKey == null) {
            return sw(Apdu.SW_SECURITY_NOT_SATISFIED);
        }
        if (mustChange()) {
            return sw(Apdu.SW_CONDITIONS_NOT_SATISFIED);
        }
        if (payload.length < 5 || payload.length > Apdu.MAX_PAYLOAD) {
            return sw(Apdu.SW_WRONG_LENGTH);
        }
        int op = operationOf(payload);
        if (op < 0x0003 || op > 0x0007) {
            return sw(Apdu.SW_WRONG_DATA);
        }
        return ok(pssSign(payload));
    }

    /** Payload bắt đầu {@code 01 01 02 op[2]} (version, tag operation, độ dài 2); trả op hoặc -1 nếu sai. */
    private static int operationOf(byte[] p) {
        if (p[0] != 0x01 || p[1] != 0x01 || p[2] != 0x02) {
            return -1;
        }
        return ((p[3] & 0xFF) << 8) | (p[4] & 0xFF);
    }

    private byte[] pssSign(byte[] payload) throws GeneralSecurityException {
        Signature s = Signature.getInstance("RSASSA-PSS");
        s.setParameter(new PSSParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, 32, 1));
        s.initSign(authKey, random);
        s.update(payload);
        return s.sign();
    }

    // ------------------------------------------------------------------ PERSONALIZE / RESTORE / ESCROW

    private byte[] stageWrite(int offset, byte[] d) {
        if (d.length < 1 || d.length > Apdu.STAGE_CHUNK) {
            return sw(Apdu.SW_WRONG_LENGTH);
        }
        if (offset == 0) {
            stagedLen = 0;
        }
        if (offset != stagedLen || offset + d.length > Apdu.STAGE_SIZE) {
            return sw(Apdu.SW_WRONG_DATA);
        }
        System.arraycopy(d, 0, stage, offset, d.length);
        stagedLen = offset + d.length;
        return sw(Apdu.SW_OK);
    }

    /**
     * PERSONALIZE (restore=false) / PERSONALIZE_RESTORE (restore=true). Mọi phép tính xong rồi mới ghi vào thẻ (một transaction):
     * lỗi giữa chừng thì thẻ vẫn BLANK.
     */
    private byte[] personalize(byte[] d, boolean restore) throws GeneralSecurityException {
        CardData c = card;
        // Thứ tự (APDU_SPEC 6b.1): state -> Lc (6700) -> định dạng (6A80) -> stage (6985) -> modulus Recovery (6A80)
        if (c.state != Apdu.STATE_BLANK || (restore && c.transportKey == null)) {
            return sw(Apdu.SW_CONDITIONS_NOT_SATISFIED);
        }
        if (d.length < 16 + 16 + 2 + 1 + 1) {
            return sw(Apdu.SW_WRONG_LENGTH);
        }
        int kdfIter = ((d[32] & 0xFF) << 8) | (d[33] & 0xFF);
        int pinLen = d[34] & 0xFF;
        if (d.length < 35 + pinLen + 1) {
            return sw(Apdu.SW_WRONG_LENGTH);
        }
        int pukLen = d[35 + pinLen] & 0xFF;
        if (d.length != 36 + pinLen + pukLen) {
            return sw(Apdu.SW_WRONG_LENGTH);
        }
        int pinOff = 35;
        int pukOff = 36 + pinLen;
        if (kdfIter < Apdu.KDF_ITER_MIN || kdfIter > Apdu.KDF_ITER_MAX
                || !validPinLen(pinLen) || !Apdu.isDigits(d, pinOff, pinLen)
                || pukLen < Apdu.PUK_MIN_LEN || pukLen > Apdu.PUK_MAX_LEN || !Apdu.isDigits(d, pukOff, pukLen)
                || allZero(d, 0, 16) || allZero(d, 16, 16)) {
            return sw(Apdu.SW_WRONG_DATA);
        }
        int need = restore ? Apdu.PUBLIC_KEY_LEN + Apdu.W_RECOVERY_LEN + Apdu.WRAP_LEN : Apdu.PUBLIC_KEY_LEN;
        if (restore ? stagedLen != need : stagedLen < need) {
            return sw(Apdu.SW_CONDITIONS_NOT_SATISFIED);   // PERSONALIZE: stage >= 259 B; PERSONALIZE_RESTORE: đúng 575 B
        }
        PublicKey recoveryPub;
        try {
            recoveryPub = rsaPublic(Arrays.copyOfRange(stage, 0, Apdu.PUBLIC_KEY_LEN));
        } catch (GeneralSecurityException | RuntimeException e) {
            return sw(Apdu.SW_WRONG_DATA);
        }
        byte[] mkNew;
        byte[] dekNew;
        byte[] wDekNew;
        if (restore) {
            byte[] mkT = Arrays.copyOfRange(stage, Apdu.PUBLIC_KEY_LEN, Apdu.PUBLIC_KEY_LEN + Apdu.W_RECOVERY_LEN);
            wDekNew = Arrays.copyOfRange(stage, Apdu.PUBLIC_KEY_LEN + Apdu.W_RECOVERY_LEN, need);
            mkNew = oaepDecrypt(c.transportKey, mkT);
            if (mkNew == null || mkNew.length != Apdu.KEY_LEN) {
                wipe(mkNew);
                return sw(Apdu.SW_WRONG_DATA);
            }
            dekNew = unwrap(mkNew, wDekNew, AAD_DEK);
            if (dekNew == null) {
                wipe(mkNew);
                return sw(Apdu.SW_WRONG_DATA);   // thẻ vẫn BLANK
            }
        } else {
            mkNew = new byte[Apdu.KEY_LEN];
            dekNew = new byte[Apdu.KEY_LEN];
            random.nextBytes(mkNew);
            random.nextBytes(dekNew);
            wDekNew = wrap(mkNew, dekNew, AAD_DEK);
        }
        // khóa RSA xác thực: sinh MỚI (không thuộc escrow), bọc bằng MK -> W_AUTH, khóa rõ bị xóa
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(new RSAKeyGenParameterSpec(2048, RSAKeyGenParameterSpec.F4), random);
        KeyPair kp = g.generateKeyPair();
        byte[] saltPin = randomBytes(16);
        byte[] saltPuk = randomBytes(16);
        byte[] tPin = kdf(d, pinOff, pinLen, saltPin, kdfIter);
        byte[] tPuk = kdf(d, pukOff, pukLen, saltPuk, kdfIter);
        byte[] wPin = wrap(tPin, mkNew, AAD_MK_PIN);
        byte[] wPuk = wrap(tPuk, mkNew, AAD_MK_PUK);
        byte[] verPin = verifier(tPin);
        byte[] verPuk = verifier(tPuk);
        byte[] wRecovery = oaepEncrypt(recoveryPub, mkNew);
        byte[] comps = crtComponents((RSAPrivateCrtKey) kp.getPrivate());
        byte[] wAuth = wrapVar(mkNew, comps, AAD_AUTH);
        wipe(comps);
        Arrays.fill(tPin, (byte) 0);
        Arrays.fill(tPuk, (byte) 0);
        wipe(mkNew);
        wipe(dekNew);

        c.cardId = Arrays.copyOfRange(d, 0, 16);
        c.keyId = Arrays.copyOfRange(d, 16, 32);
        c.kdfIter = kdfIter;
        c.wAuth = wAuth;
        c.publicRaw = rawRsa((RSAPublicKey) kp.getPublic());
        c.saltPin = saltPin;
        c.saltPuk = saltPuk;
        c.verPin = verPin;
        c.verPuk = verPuk;
        c.wPin = wPin;
        c.wPuk = wPuk;
        c.wDek = wDekNew;
        c.wRecovery = wRecovery;
        c.transportKey = null;
        c.transportPkcs8 = null;
        c.transportPub = null;
        c.pinTries = Apdu.PIN_MAX_TRIES;
        c.pukTries = Apdu.PUK_MAX_TRIES;
        c.flags = Apdu.FLAG_PIN_MUST_CHANGE | Apdu.FLAG_ESCROW_PRESENT;
        c.state = Apdu.STATE_INITIALIZED;
        clearSession();
        wipeVolatile();
        dirty = true;
        return sw(Apdu.SW_OK);
    }

    private byte[] exportEscrow(int p1) {
        if (card.state == Apdu.STATE_BLANK || card.wRecovery == null) {
            return sw(Apdu.SW_CONDITIONS_NOT_SATISFIED);
        }
        if (p1 == 0) {
            return ok(card.wRecovery);
        }
        if (p1 == 1) {
            return ok(card.wDek);
        }
        return sw(Apdu.SW_INCORRECT_P1P2);
    }

    private byte[] restoreBegin() throws GeneralSecurityException {
        if (card.state != Apdu.STATE_BLANK) {
            return sw(Apdu.SW_CONDITIONS_NOT_SATISFIED);
        }
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(new RSAKeyGenParameterSpec(2048, RSAKeyGenParameterSpec.F4), random);
        KeyPair kp = g.generateKeyPair();
        card.transportKey = kp.getPrivate();
        card.transportPkcs8 = kp.getPrivate().getEncoded();
        card.transportPub = rawRsa((RSAPublicKey) kp.getPublic());
        dirty = true;
        return sw(Apdu.SW_OK);
    }

    private byte[] getTransportKey(int p1) {
        if (card.state != Apdu.STATE_BLANK || card.transportKey == null) {
            return sw(Apdu.SW_CONDITIONS_NOT_SATISFIED);
        }
        if (p1 == 0) {
            return ok(Arrays.copyOfRange(card.transportPub, 0, Apdu.RSA_MODULUS_LEN));
        }
        if (p1 == 1) {
            return ok(Arrays.copyOfRange(card.transportPub, Apdu.RSA_MODULUS_LEN, Apdu.PUBLIC_KEY_LEN));
        }
        return sw(Apdu.SW_INCORRECT_P1P2);
    }

    // ------------------------------------------------------------------ KDF / bọc khóa / OAEP (giống applet)

    /** T = PBKDF2-HMAC-SHA256(password = ASCII của PIN/PUK, salt, iter, 32 B). */
    private static byte[] kdf(byte[] src, int off, int len, byte[] salt, int iter) throws GeneralSecurityException {
        char[] chars = new char[len];
        for (int i = 0; i < len; i++) {
            chars[i] = (char) (src[off + i] & 0xFF);
        }
        PBEKeySpec spec = new PBEKeySpec(chars, salt, iter, 256);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } finally {
            spec.clearPassword();
            Arrays.fill(chars, '\0');
        }
    }

    /** V = SHA-256(0x56 ‖ T): verifier đưa vào bộ đếm PIN, không suy ngược ra KEK. */
    private static byte[] verifier(byte[] t) throws GeneralSecurityException {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        md.update((byte) VERIFIER_TAG);
        return md.digest(t);
    }

    /** W = iv[12] ‖ AES-256-GCM(key, plaintext 32 B, AAD)[ct 32 ‖ tag 16]. */
    private byte[] wrap(byte[] key, byte[] plain32, byte[] aad) throws GeneralSecurityException {
        byte[] iv = randomBytes(Apdu.GCM_IV_LEN);
        byte[] ct = gcm(Cipher.ENCRYPT_MODE, key, iv, aad, plain32, 0, plain32.length);
        byte[] w = new byte[Apdu.WRAP_LEN];
        System.arraycopy(iv, 0, w, 0, iv.length);
        System.arraycopy(ct, 0, w, iv.length, ct.length);
        return w;
    }

    /** Giải bọc; null nếu tag GCM sai (không nạp khóa). */
    private static byte[] unwrap(byte[] key, byte[] w, byte[] aad) throws GeneralSecurityException {
        if (w == null || w.length != Apdu.WRAP_LEN) {
            return null;
        }
        byte[] iv = Arrays.copyOfRange(w, 0, Apdu.GCM_IV_LEN);
        return gcmOrNull(key, iv, aad, w, Apdu.GCM_IV_LEN, Apdu.KEY_LEN + Apdu.GCM_TAG_LEN);
    }

    /** W_AUTH = iv[12] ‖ AES-256-GCM(key, plaintext, AAD)[ct ‖ tag 16]; độ dài thay đổi (PKCS#8 của khóa RSA). */
    private byte[] wrapVar(byte[] key, byte[] plain, byte[] aad) throws GeneralSecurityException {
        byte[] iv = randomBytes(Apdu.GCM_IV_LEN);
        byte[] ct = gcm(Cipher.ENCRYPT_MODE, key, iv, aad, plain, 0, plain.length);
        byte[] w = new byte[iv.length + ct.length];
        System.arraycopy(iv, 0, w, 0, iv.length);
        System.arraycopy(ct, 0, w, iv.length, ct.length);
        return w;
    }

    /** Giải bọc W_AUTH (668 B); null nếu tag GCM sai hoặc độ dài sai. */
    private static byte[] unwrapVar(byte[] key, byte[] w, byte[] aad) throws GeneralSecurityException {
        if (w == null || w.length != Apdu.W_AUTH_LEN) {
            return null;
        }
        byte[] iv = Arrays.copyOfRange(w, 0, Apdu.GCM_IV_LEN);
        return gcmOrNull(key, iv, aad, w, Apdu.GCM_IV_LEN, w.length - Apdu.GCM_IV_LEN);
    }

    /** P‖Q‖DP1‖DQ1‖PQ, mỗi thành phần 128 byte (số nguyên không dấu, đệm 0 bên trái). */
    private static byte[] crtComponents(RSAPrivateCrtKey k) {
        int w = Apdu.AUTH_COMPONENT_LEN;
        byte[] r = new byte[5 * w];
        copyFixed(k.getPrimeP(), r, 0, w);
        copyFixed(k.getPrimeQ(), r, w, w);
        copyFixed(k.getPrimeExponentP(), r, 2 * w, w);
        copyFixed(k.getPrimeExponentQ(), r, 3 * w, w);
        copyFixed(k.getCrtCoefficient(), r, 4 * w, w);
        return r;
    }

    /** Dựng lại khóa riêng từ 5 thành phần CRT + khóa công khai (n, e); d = e^-1 mod (p-1)(q-1). null nếu dữ liệu không hợp lệ. */
    private static PrivateKey authKeyFromComponents(byte[] comps, byte[] publicRaw) {
        try {
            int w = Apdu.AUTH_COMPONENT_LEN;
            if (comps.length != 5 * w) {
                return null;
            }
            BigInteger p = new BigInteger(1, Arrays.copyOfRange(comps, 0, w));
            BigInteger q = new BigInteger(1, Arrays.copyOfRange(comps, w, 2 * w));
            BigInteger dp = new BigInteger(1, Arrays.copyOfRange(comps, 2 * w, 3 * w));
            BigInteger dq = new BigInteger(1, Arrays.copyOfRange(comps, 3 * w, 4 * w));
            BigInteger qi = new BigInteger(1, Arrays.copyOfRange(comps, 4 * w, 5 * w));
            BigInteger n = new BigInteger(1, Arrays.copyOfRange(publicRaw, 0, Apdu.RSA_MODULUS_LEN));
            BigInteger e = new BigInteger(1, Arrays.copyOfRange(publicRaw, Apdu.RSA_MODULUS_LEN, Apdu.PUBLIC_KEY_LEN));
            BigInteger d = e.modInverse(p.subtract(BigInteger.ONE).multiply(q.subtract(BigInteger.ONE)));
            return KeyFactory.getInstance("RSA").generatePrivate(new RSAPrivateCrtKeySpec(n, e, d, p, q, dp, dq, qi));
        } catch (GeneralSecurityException | RuntimeException ex) {
            return null;
        }
    }

    private static byte[] gcm(int mode, byte[] key, byte[] iv, byte[] aad, byte[] in, int off, int len) throws GeneralSecurityException {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
        c.updateAAD(aad);
        return c.doFinal(in, off, len);
    }

    private static byte[] gcmOrNull(byte[] key, byte[] iv, byte[] aad, byte[] in, int off, int len) throws GeneralSecurityException {
        try {
            return gcm(Cipher.DECRYPT_MODE, key, iv, aad, in, off, len);
        } catch (javax.crypto.AEADBadTagException e) {
            return null;
        }
    }

    private static OAEPParameterSpec oaepSpec() {
        return new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT);
    }

    private byte[] oaepEncrypt(PublicKey pub, byte[] plain) throws GeneralSecurityException {
        Cipher c = Cipher.getInstance("RSA/ECB/OAEPPadding");
        c.init(Cipher.ENCRYPT_MODE, pub, oaepSpec(), random);
        return c.doFinal(plain);
    }

    /** Giải OAEP bằng private key của thẻ; null nếu sai. */
    private static byte[] oaepDecrypt(PrivateKey priv, byte[] ct) throws GeneralSecurityException {
        try {
            Cipher c = Cipher.getInstance("RSA/ECB/OAEPPadding");
            c.init(Cipher.DECRYPT_MODE, priv, oaepSpec());
            return c.doFinal(ct);
        } catch (javax.crypto.BadPaddingException | javax.crypto.IllegalBlockSizeException e) {
            return null;
        }
    }

    private static PublicKey rsaPublic(byte[] raw) throws GeneralSecurityException {
        BigInteger n = new BigInteger(1, Arrays.copyOfRange(raw, 0, Apdu.RSA_MODULUS_LEN));
        BigInteger e = new BigInteger(1, Arrays.copyOfRange(raw, Apdu.RSA_MODULUS_LEN, Apdu.PUBLIC_KEY_LEN));
        if (n.bitLength() != 2048 || !n.testBit(0) || e.compareTo(BigInteger.valueOf(3)) < 0 || !e.testBit(0)) {
            throw new GeneralSecurityException("khóa công khai không hợp lệ");
        }
        return KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(n, e));
    }

    /** Đặt PIN mới: salt mới, T mới, W_PIN = wrap(T, MK), verifier. */
    private void setPin(byte[] src, int off, int len, byte[] mkPlain) throws GeneralSecurityException {
        byte[] salt = randomBytes(16);
        byte[] t = kdf(src, off, len, salt, card.kdfIter);
        card.wPin = wrap(t, mkPlain, AAD_MK_PIN);
        card.verPin = verifier(t);
        card.saltPin = salt;
        Arrays.fill(t, (byte) 0);
    }

    private byte[] randomBytes(int n) {
        byte[] b = new byte[n];
        random.nextBytes(b);
        return b;
    }

    // ------------------------------------------------------------------ quyền truy cập dữ liệu

    /** Lỗi (SW) nếu chưa được GHI dữ liệu; null nếu được. Ghi cho phép khi còn PIN_MUST_CHANGE. */
    private byte[] needWrite() {
        if (!pinUsable()) {
            return sw(Apdu.SW_CONDITIONS_NOT_SATISFIED);
        }
        if (!pinVerified || dek == null) {
            return sw(Apdu.SW_SECURITY_NOT_SATISFIED);
        }
        return null;
    }

    /** Lỗi nếu chưa được ĐỌC dữ liệu: cần PIN và đã đổi PIN mặc định. */
    private byte[] needRead() {
        byte[] e = needWrite();
        if (e != null) {
            return e;
        }
        return mustChange() ? sw(Apdu.SW_CONDITIONS_NOT_SATISFIED) : null;
    }

    // ------------------------------------------------------------------ đối tượng mã hóa khối 192 B

    private static byte[] objAad(int type, int len, int block, byte[] tag8) {
        byte[] a = new byte[AAD_OBJ.length + 1 + 2 + 2 + Apdu.PHOTO_TAG_LEN];
        System.arraycopy(AAD_OBJ, 0, a, 0, AAD_OBJ.length);
        int o = AAD_OBJ.length;
        a[o++] = (byte) type;
        a[o++] = (byte) (len >> 8);
        a[o++] = (byte) len;
        a[o++] = (byte) (block >> 8);
        a[o++] = (byte) block;
        System.arraycopy(tag8, 0, a, o, Apdu.PHOTO_TAG_LEN);
        return a;
    }

    private static byte[] blockIv(byte[] region, int block) {
        byte[] iv = new byte[Apdu.GCM_IV_LEN];
        System.arraycopy(region, 0, iv, 0, Apdu.PREFIX_LEN);
        iv[8] = (byte) (block >>> 24);
        iv[9] = (byte) (block >>> 16);
        iv[10] = (byte) (block >>> 8);
        iv[11] = (byte) block;
        return iv;
    }

    private static int blockOffset(int block) { return Apdu.PREFIX_LEN + (Apdu.BLOCK + Apdu.GCM_TAG_LEN) * block; }

    /** Mã hóa khối {@code block} (bản rõ in[off..off+n)) vào {@code region}; prefix đã nằm ở region[0..8). */
    private void encryptBlock(byte[] region, int type, int len, byte[] tag8, int block, byte[] in, int off, int n)
            throws GeneralSecurityException {
        byte[] ct = gcm(Cipher.ENCRYPT_MODE, dek, blockIv(region, block), objAad(type, len, block, tag8), in, off, n);
        System.arraycopy(ct, 0, region, blockOffset(block), ct.length);
    }

    /** Giải mã + kiểm tag khối {@code block}; null nếu tag sai. */
    private byte[] decryptBlock(byte[] region, int type, int len, byte[] tag8, int block) throws GeneralSecurityException {
        int n = Math.min(Apdu.BLOCK, len - Apdu.BLOCK * block);
        return gcmOrNull(dek, blockIv(region, block), objAad(type, len, block, tag8), region, blockOffset(block), n + Apdu.GCM_TAG_LEN);
    }

    private Obj obj(int type) { return type == Apdu.OBJ_INFO ? card.info : card.photo; }

    private void freeObject(Obj o) {
        if (o.region != null) {
            Arrays.fill(o.region, (byte) 0);
        }
        o.len = 0;
        Arrays.fill(o.tag8, (byte) 0);
    }

    // ---- thông tin cư dân (type 01)

    private byte[] infoWrite(int offset, byte[] d) {
        byte[] err = needWrite();
        if (err != null) {
            return err;
        }
        if (d.length < 1 || d.length > Apdu.INFO_WRITE_CHUNK) {
            return sw(Apdu.SW_WRONG_LENGTH);
        }
        if (offset == 0) {
            stagedLen = 0;
        }
        if (offset != stagedLen || offset + d.length > Apdu.INFO_MAX) {
            return sw(Apdu.SW_WRONG_DATA);
        }
        System.arraycopy(d, 0, stage, offset, d.length);
        stagedLen = offset + d.length;
        return sw(Apdu.SW_OK);
    }

    private byte[] infoCommit(byte[] d) throws GeneralSecurityException {
        byte[] err = needWrite();
        if (err != null) {
            return err;
        }
        if (d.length != 2) {
            return sw(Apdu.SW_WRONG_LENGTH);
        }
        int len = ((d[0] & 0xFF) << 8) | (d[1] & 0xFF);
        if (len < 1 || len > Apdu.INFO_MAX || len != stagedLen) {
            return sw(Apdu.SW_CONDITIONS_NOT_SATISFIED);
        }
        Obj o = card.info;
        byte[] region = new byte[Apdu.objectStorageSize(len)];
        byte[] prefix = randomBytes(Apdu.PREFIX_LEN);
        System.arraycopy(prefix, 0, region, 0, Apdu.PREFIX_LEN);
        byte[] zero = new byte[Apdu.PHOTO_TAG_LEN];
        for (int i = 0, off = 0; off < len; i++, off += Apdu.BLOCK) {
            encryptBlock(region, Apdu.OBJ_INFO, len, zero, i, stage, off, Math.min(Apdu.BLOCK, len - off));
        }
        o.region = region;
        o.len = len;
        o.tag8 = zero;
        wipeVolatile();
        dirty = true;
        return sw(Apdu.SW_OK);
    }

    private byte[] infoRead(int offset) throws GeneralSecurityException {
        byte[] err = needRead();
        if (err != null) {
            return err;
        }
        Obj o = card.info;
        if (o.len <= 0) {
            return sw(Apdu.SW_NOT_FOUND);
        }
        if (offset >= o.len || offset % Apdu.BLOCK != 0) {
            return sw(Apdu.SW_WRONG_DATA);
        }
        byte[] plain = decryptBlock(o.region, Apdu.OBJ_INFO, o.len, o.tag8, offset / Apdu.BLOCK);
        return plain == null ? sw(Apdu.SW_WRONG_DATA) : ok(plain);
    }

    private byte[] infoStatus() {
        Obj o = card.info;
        byte[] r = new byte[Apdu.INFO_STATUS_LEN];
        r[0] = (byte) (o.len > 0 ? 1 : 0);
        r[1] = (byte) (o.len >> 8);
        r[2] = (byte) o.len;
        r[3] = (byte) (Apdu.INFO_MAX >> 8);
        r[4] = (byte) Apdu.INFO_MAX;
        return ok(r);
    }

    private byte[] infoDelete() {
        byte[] err = needWrite();
        if (err != null) {
            return err;
        }
        freeObject(card.info);
        wipeVolatile();
        dirty = true;
        return sw(Apdu.SW_OK);
    }

    // ---- ảnh chân dung (type 02)

    private int photoFree() { return Math.max(0, persistentMemory - (card.photo.region == null ? 0 : card.photo.region.length)); }

    private byte[] photoInfo() {
        Obj o = card.photo;
        byte[] r = new byte[Apdu.PHOTO_INFO_LEN];
        r[0] = (byte) ((o.len > 0 ? 1 : 0) | (upType == Apdu.OBJ_PHOTO ? 2 : 0));
        r[1] = (byte) (o.len >> 8);
        r[2] = (byte) o.len;
        if (o.len > 0) {
            System.arraycopy(o.tag8, 0, r, 3, Apdu.PHOTO_TAG_LEN);
        }
        int cap = o.region == null ? 0 : Math.min(Apdu.plainCapacityOf(o.region.length), 0xFFFF);
        int free = Math.min(photoFree(), 0x7FFF);
        r[11] = (byte) (cap >> 8);
        r[12] = (byte) cap;
        r[13] = (byte) (free >> 8);
        r[14] = (byte) free;
        r[15] = (byte) (Apdu.PHOTO_MAX >> 8);
        r[16] = (byte) Apdu.PHOTO_MAX;
        return ok(r);
    }

    /** Chuẩn bị vùng lưu cho đối tượng {@code type} dài {@code len}; trả SW lỗi hoặc null nếu xong (đối tượng cũ bị bỏ). */
    private byte[] prepareRegion(int type, int len) {
        Obj o = obj(type);
        int need = Apdu.objectStorageSize(len);
        if (type == Apdu.OBJ_PHOTO && (o.region == null || o.region.length < need)) {
            if (photoFree() < need + Apdu.PHOTO_RESERVE) {
                return sw(Apdu.SW_FILE_FULL);
            }
            o.region = new byte[need];   // vùng cũ (nếu có) được giải phóng (mô phỏng requestObjectDeletion)
        } else if (type == Apdu.OBJ_INFO && (o.region == null || o.region.length < need)) {
            o.region = new byte[need];
        }
        freeObject(o);
        byte[] prefix = randomBytes(Apdu.PREFIX_LEN);
        System.arraycopy(prefix, 0, o.region, 0, Apdu.PREFIX_LEN);   // prefix ngẫu nhiên mới cho mỗi lần ghi
        return null;
    }

    private byte[] photoBegin(byte[] d) {
        byte[] err = needWrite();
        if (err != null) {
            return err;
        }
        if (d.length != 2 + Apdu.PHOTO_TAG_LEN) {
            return sw(Apdu.SW_WRONG_LENGTH);
        }
        int len = ((d[0] & 0xFF) << 8) | (d[1] & 0xFF);
        if (len < 1 || len > Apdu.PHOTO_MAX) {
            return sw(Apdu.SW_WRONG_DATA);
        }
        byte[] e = prepareRegion(Apdu.OBJ_PHOTO, len);
        if (e != null) {
            return e;
        }
        upType = Apdu.OBJ_PHOTO;
        upRaw = false;
        upLen = len;
        upWritten = 0;
        System.arraycopy(d, 2, upTag, 0, Apdu.PHOTO_TAG_LEN);
        try {
            upDigest = MessageDigest.getInstance("SHA-256");
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException(ex);
        }
        dirty = true;
        return sw(Apdu.SW_OK);
    }

    private byte[] photoWrite(int offset, byte[] d) throws GeneralSecurityException {
        byte[] err = needWrite();
        if (err != null) {
            return err;
        }
        if (upType != Apdu.OBJ_PHOTO || upRaw) {
            return sw(Apdu.SW_CONDITIONS_NOT_SATISFIED);
        }
        if (d.length < 1) {
            return sw(Apdu.SW_WRONG_LENGTH);
        }
        boolean last = offset + d.length == upLen;
        if (d.length > Apdu.BLOCK || offset != upWritten || offset + d.length > upLen
                || offset % Apdu.BLOCK != 0 || (!last && d.length != Apdu.BLOCK)) {
            return sw(Apdu.SW_WRONG_DATA);
        }
        upDigest.update(d);
        if (last) {
            byte[] h = upDigest.digest();
            upDigestOk = MessageDigest.isEqual(Arrays.copyOf(h, Apdu.PHOTO_TAG_LEN), upTag);
        }
        encryptBlock(card.photo.region, Apdu.OBJ_PHOTO, upLen, upTag, offset / Apdu.BLOCK, d, 0, d.length);   // mã hóa ngay vào EEPROM
        upWritten += d.length;
        return sw(Apdu.SW_OK);
    }

    private byte[] photoCommit() {
        byte[] err = needWrite();
        if (err != null) {
            return err;
        }
        if (upType != Apdu.OBJ_PHOTO || upRaw || upWritten != upLen) {
            return sw(Apdu.SW_CONDITIONS_NOT_SATISFIED);
        }
        boolean good = upDigestOk;
        upType = 0;
        upDigestOk = false;
        dirty = true;
        if (!good) {
            freeObject(card.photo);
            return sw(Apdu.SW_WRONG_DATA);   // ảnh hỏng khi truyền: không công bố
        }
        card.photo.len = upLen;
        System.arraycopy(upTag, 0, card.photo.tag8, 0, Apdu.PHOTO_TAG_LEN);
        return sw(Apdu.SW_OK);
    }

    private byte[] photoRead(int offset) throws GeneralSecurityException {
        byte[] err = needRead();
        if (err != null) {
            return err;
        }
        Obj o = card.photo;
        if (o.len <= 0) {
            return sw(Apdu.SW_NOT_FOUND);
        }
        if (offset >= o.len || offset % Apdu.BLOCK != 0) {
            return sw(Apdu.SW_WRONG_DATA);
        }
        byte[] plain = decryptBlock(o.region, Apdu.OBJ_PHOTO, o.len, o.tag8, offset / Apdu.BLOCK);
        return plain == null ? sw(Apdu.SW_WRONG_DATA) : ok(plain);
    }

    private byte[] photoDelete() {
        byte[] err = needWrite();
        if (err != null) {
            return err;
        }
        freeObject(card.photo);
        card.photo.region = null;   // giải phóng vùng nhớ
        upType = 0;
        upDigestOk = false;
        dirty = true;
        return sw(Apdu.SW_OK);
    }

    // ---- OBJ_RAW_*: sao lưu bản mã / khôi phục sang thẻ mới

    private byte[] objRawRead(int type, byte[] d) {
        if (type != Apdu.OBJ_INFO && type != Apdu.OBJ_PHOTO) {
            return sw(Apdu.SW_INCORRECT_P1P2);
        }
        if (d.length != 2) {
            return sw(Apdu.SW_WRONG_LENGTH);
        }
        Obj o = obj(type);
        if (o.len <= 0) {
            return sw(Apdu.SW_NOT_FOUND);
        }
        int offset = ((d[0] & 0xFF) << 8) | (d[1] & 0xFF);
        int total = Apdu.objectStorageSize(o.len);
        if (offset >= total) {
            return sw(Apdu.SW_WRONG_DATA);
        }
        return ok(Arrays.copyOfRange(o.region, offset, offset + Math.min(Apdu.OBJ_RAW_READ_CHUNK, total - offset)));
    }

    private byte[] objRawBegin(int type, byte[] d) {
        byte[] err = needWrite();   // như applet: quyền ghi trước, rồi mới P1
        if (err != null) {
            return err;
        }
        if (type != Apdu.OBJ_INFO && type != Apdu.OBJ_PHOTO) {
            return sw(Apdu.SW_INCORRECT_P1P2);
        }
        if (d.length != 2 + Apdu.PHOTO_TAG_LEN) {
            return sw(Apdu.SW_WRONG_LENGTH);
        }
        int len = ((d[0] & 0xFF) << 8) | (d[1] & 0xFF);
        int max = type == Apdu.OBJ_INFO ? Apdu.INFO_MAX : Apdu.PHOTO_MAX;
        if (len < 1 || len > max || (type == Apdu.OBJ_INFO && !allZero(d, 2, Apdu.PHOTO_TAG_LEN))) {
            return sw(Apdu.SW_WRONG_DATA);   // thông tin cư dân: tag8 phải là 00x8
        }
        byte[] e = prepareRegion(type, len);
        if (e != null) {
            return e;
        }
        upType = type;
        upRaw = true;
        upLen = len;
        upWritten = 0;
        System.arraycopy(d, 2, upTag, 0, Apdu.PHOTO_TAG_LEN);
        dirty = true;
        return sw(Apdu.SW_OK);
    }

    private byte[] objRawWrite(int type, byte[] d) {
        byte[] err = needWrite();
        if (err != null) {
            return err;
        }
        if (type != Apdu.OBJ_INFO && type != Apdu.OBJ_PHOTO) {
            return sw(Apdu.SW_INCORRECT_P1P2);
        }
        if (d.length < 3 || d.length > 2 + Apdu.OBJ_RAW_WRITE_CHUNK) {
            return sw(Apdu.SW_WRONG_LENGTH);   // Lc 3..192
        }
        if (upType != type || !upRaw) {
            return sw(Apdu.SW_CONDITIONS_NOT_SATISFIED);
        }
        int n = d.length - 2;
        int offset = ((d[0] & 0xFF) << 8) | (d[1] & 0xFF);
        int total = Apdu.objectStorageSize(upLen);
        if (offset != upWritten || offset + n > total) {
            return sw(Apdu.SW_WRONG_DATA);
        }
        System.arraycopy(d, 2, obj(type).region, offset, n);
        upWritten += n;
        return sw(Apdu.SW_OK);
    }

    private byte[] objRawCommit(int type) throws GeneralSecurityException {
        byte[] err = needWrite();
        if (err != null) {
            return err;
        }
        if (type != Apdu.OBJ_INFO && type != Apdu.OBJ_PHOTO) {
            return sw(Apdu.SW_INCORRECT_P1P2);
        }
        if (upType != type || !upRaw || upWritten != Apdu.objectStorageSize(upLen)) {
            return sw(Apdu.SW_CONDITIONS_NOT_SATISFIED);
        }
        Obj o = obj(type);
        // giải mã TOÀN BỘ khối bằng DEK hiện có và kiểm tag GCM (ảnh: kiểm cả SHA-256 với tag8)
        boolean good = true;
        MessageDigest md = type == Apdu.OBJ_PHOTO ? MessageDigest.getInstance("SHA-256") : null;
        for (int i = 0, off = 0; off < upLen && good; i++, off += Apdu.BLOCK) {
            byte[] plain = decryptBlock(o.region, type, upLen, upTag, i);
            if (plain == null) {
                good = false;
            } else if (md != null) {
                md.update(plain);
            }
        }
        if (good && md != null) {
            good = MessageDigest.isEqual(Arrays.copyOf(md.digest(), Apdu.PHOTO_TAG_LEN), upTag);
        }
        upType = 0;
        dirty = true;
        if (!good) {
            freeObject(o);   // đối tượng bị bỏ
            return sw(Apdu.SW_WRONG_DATA);
        }
        o.len = upLen;
        System.arraycopy(upTag, 0, o.tag8, 0, Apdu.PHOTO_TAG_LEN);
        return sw(Apdu.SW_OK);
    }

    // ------------------------------------------------------------------ tiện ích

    private static byte[] ascii(String s) { return s.getBytes(StandardCharsets.US_ASCII); }

    private static void wipe(byte[] b) {
        if (b != null) {
            Arrays.fill(b, (byte) 0);
        }
    }

    private static boolean allZero(byte[] b, int off, int len) {
        for (int i = off; i < off + len; i++) {
            if (b[i] != 0) {
                return false;
            }
        }
        return true;
    }

    private static boolean validPinLen(int n) { return n >= Apdu.PIN_MIN_LEN && n <= Apdu.PIN_MAX_LEN; }

    private void resetSessionLocked() {
        selected = false;
        clearSession();
        wipeVolatile();
    }

    /** Hủy phiên PIN + xóa MK/DEK + khóa riêng RSA đã giải bọc khỏi RAM (như clearSession của applet). */
    private void clearSession() {
        pinVerified = false;
        wipe(mk);
        wipe(dek);
        mk = null;
        dek = null;
        authKey = null;   // PrivateKey của JCE không xóa được tại chỗ; bỏ tham chiếu (applet: clearKey() trên khóa transient)
    }

    /** Xóa RAM tạm (stage, phiên ghi đối tượng) — khi deselect hoặc sau khi dùng xong. */
    private void wipeVolatile() {
        Arrays.fill(stage, (byte) 0);
        stagedLen = 0;
        upType = 0;
        upRaw = false;
        upWritten = 0;
        upDigest = null;
        upDigestOk = false;
    }

    private void removeLocked() {
        inserted = false;
        resetSessionLocked();
        epoch++;
    }

    /** modulus (256 byte, không dấu) || exponent (3 byte). */
    private static byte[] rawRsa(RSAPublicKey k) {
        byte[] r = new byte[Apdu.PUBLIC_KEY_LEN];
        copyFixed(k.getModulus(), r, 0, Apdu.RSA_MODULUS_LEN);
        copyFixed(k.getPublicExponent(), r, Apdu.RSA_MODULUS_LEN, Apdu.RSA_EXPONENT_LEN);
        return r;
    }

    private static void copyFixed(BigInteger v, byte[] dst, int off, int width) {
        byte[] b = v.toByteArray();
        int srcOff = Math.max(0, b.length - width);
        int len = b.length - srcOff;
        System.arraycopy(b, srcOff, dst, off + width - len, len);
    }

    private static byte[] sw(int sw) { return new byte[] {(byte) (sw >> 8), (byte) sw}; }

    private static byte[] ok(byte[] data) {
        byte[] r = Arrays.copyOf(data, data.length + 2);
        r[data.length] = (byte) 0x90;
        r[data.length + 1] = 0x00;
        return r;
    }

    // ------------------------------------------------------------------ persist (mô phỏng EEPROM)

    private void saveIfDirty() {
        if (!dirty) {
            return;
        }
        dirty = false;
        if (!persist || file == null || card == null) {
            return;
        }
        try {
            byte[] bytes = serialize(card);
            Path parent = file.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.write(tmp, bytes);
            restrictPermissions(tmp);
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            Arrays.fill(bytes, (byte) 0);
            writeError = null;
        } catch (IOException e) {
            recordPersistError("ghi", e);
        }
    }

    private void recordPersistError(String what, IOException e) {
        writeError = "Không " + what + " được tệp thẻ ảo: " + e.getClass().getSimpleName();
        LOG.log(Level.WARNING, writeError);
    }

    private static void restrictPermissions(Path p) {
        try {
            p.toFile().setReadable(false, false);
            p.toFile().setReadable(true, true);
            p.toFile().setWritable(false, false);
            p.toFile().setWritable(true, true);
        } catch (SecurityException ignored) {
            // không chỉnh được quyền: bỏ qua (chỉ ảnh hưởng mức bảo vệ tệp demo)
        }
    }

    private static void writeObj(DataOutputStream out, Obj o) throws IOException {
        boolean has = o.len > 0 && o.region != null;
        out.writeBoolean(has);
        if (has) {
            out.writeShort(o.len);
            out.write(o.tag8);
            out.writeShort(o.region.length);
            out.write(o.region);
        }
    }

    private static void readObj(DataInputStream in, Obj o, int maxLen) throws IOException {
        if (!in.readBoolean()) {
            return;
        }
        int len = in.readUnsignedShort();
        byte[] tag = in.readNBytes(Apdu.PHOTO_TAG_LEN);
        int regionLen = in.readUnsignedShort();
        if (len < 1 || len > maxLen || tag.length != Apdu.PHOTO_TAG_LEN || regionLen < Apdu.objectStorageSize(len)
                || regionLen > Apdu.objectStorageSize(maxLen)) {
            throw new IOException("đối tượng dữ liệu ngoài miền");
        }
        byte[] region = in.readNBytes(regionLen);
        if (region.length != regionLen) {
            throw new IOException("đối tượng dữ liệu bị cắt cụt");
        }
        o.len = len;
        o.tag8 = tag;
        o.region = region;
    }

    private static void writeBlob(DataOutputStream out, byte[] b) throws IOException {
        out.writeShort(b.length);
        out.write(b);
    }

    private static byte[] readBlob(DataInputStream in, int expectedLen) throws IOException {
        int n = in.readUnsignedShort();
        if (expectedLen >= 0 && n != expectedLen) {
            throw new IOException("độ dài trường sai");
        }
        byte[] b = in.readNBytes(n);
        if (b.length != n) {
            throw new IOException("tệp bị cắt cụt");
        }
        return b;
    }

    private static byte[] serialize(CardData c) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bos);
        out.writeInt(MAGIC);
        out.writeByte(FILE_VERSION);
        out.writeByte(c.state);
        out.writeByte(c.flags);
        out.writeByte(c.pinTries);
        out.writeByte(c.pukTries);
        out.write(c.cardId);
        out.write(c.keyId);
        out.writeBoolean(c.hasKey());
        if (c.hasKey()) {
            out.writeShort(c.kdfIter);
            out.write(c.publicRaw);
            out.write(c.wAuth);
            out.write(c.saltPin);
            out.write(c.saltPuk);
            out.write(c.verPin);
            out.write(c.verPuk);
            out.write(c.wPin);
            out.write(c.wPuk);
            out.write(c.wDek);
            out.write(c.wRecovery);
        }
        writeObj(out, c.info);
        writeObj(out, c.photo);
        out.writeBoolean(c.transportKey != null);
        if (c.transportKey != null) {
            out.write(c.transportPub);
            writeBlob(out, c.transportPkcs8);
        }
        out.flush();
        return bos.toByteArray();
    }

    /** Nạp thẻ từ tệp; lỗi/hỏng/phiên bản cũ -> null (coi như chưa có thẻ, thẻ mới BLANK), không ném. */
    private CardData load() {
        if (file == null || !Files.isRegularFile(file)) {
            return null;
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(Files.readAllBytes(file)))) {
            if (in.readInt() != MAGIC) {
                throw new IOException("sai định dạng");
            }
            int version = in.readUnsignedByte();
            if (version != FILE_VERSION) {
                throw new IOException("sai phiên bản");
            }
            CardData c = new CardData();
            c.state = in.readUnsignedByte();
            c.flags = in.readUnsignedByte();
            c.pinTries = in.readUnsignedByte();
            c.pukTries = in.readUnsignedByte();
            if (c.state > Apdu.STATE_BLOCKED || c.pinTries > Apdu.PIN_MAX_TRIES || c.pukTries > Apdu.PUK_MAX_TRIES) {
                throw new IOException("giá trị ngoài miền");
            }
            c.cardId = in.readNBytes(16);
            c.keyId = in.readNBytes(16);
            if (in.readBoolean()) {
                c.kdfIter = in.readUnsignedShort();
                if (c.kdfIter < Apdu.KDF_ITER_MIN) {
                    throw new IOException("kdfIter ngoài miền");
                }
                c.publicRaw = in.readNBytes(Apdu.PUBLIC_KEY_LEN);
                c.wAuth = in.readNBytes(Apdu.W_AUTH_LEN);
                c.saltPin = in.readNBytes(16);
                c.saltPuk = in.readNBytes(16);
                c.verPin = in.readNBytes(32);
                c.verPuk = in.readNBytes(32);
                c.wPin = in.readNBytes(Apdu.WRAP_LEN);
                c.wPuk = in.readNBytes(Apdu.WRAP_LEN);
                c.wDek = in.readNBytes(Apdu.WRAP_LEN);
                c.wRecovery = in.readNBytes(Apdu.W_RECOVERY_LEN);
            } else if (c.state != Apdu.STATE_BLANK) {
                throw new IOException("thẻ đã cá thể hóa nhưng thiếu khóa");
            }
            readObj(in, c.info, Apdu.INFO_MAX);
            readObj(in, c.photo, Apdu.PHOTO_MAX);
            if (in.readBoolean()) {
                c.transportPub = in.readNBytes(Apdu.PUBLIC_KEY_LEN);
                c.transportPkcs8 = readBlob(in, -1);
                c.transportKey = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(c.transportPkcs8));
            }
            if (c.cardId.length != 16 || c.keyId.length != 16
                    || (c.hasKey() && (c.publicRaw.length != Apdu.PUBLIC_KEY_LEN || c.saltPin.length != 16 || c.saltPuk.length != 16
                    || c.verPin.length != 32 || c.verPuk.length != 32 || c.wPin.length != Apdu.WRAP_LEN
                    || c.wPuk.length != Apdu.WRAP_LEN || c.wDek.length != Apdu.WRAP_LEN || c.wAuth.length != Apdu.W_AUTH_LEN
                    || c.wRecovery.length != Apdu.W_RECOVERY_LEN))
                    || (c.transportKey != null && c.transportPub.length != Apdu.PUBLIC_KEY_LEN)) {
                throw new IOException("tệp bị cắt cụt");
            }
            return c;
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            loadError = "Không đọc được tệp thẻ ảo (" + e.getClass().getSimpleName() + "); dùng thẻ trống.";
            LOG.log(Level.WARNING, loadError);
            return null;
        }
    }
}
