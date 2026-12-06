package com.smartresident.card;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.math.BigInteger;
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
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Thẻ ảo (phần mềm) cài đúng giao thức APDU của docs/APDU_SPEC.md, hành vi như applet thật:
 * vòng đời BLANK -> PERSONALIZE (sinh cặp khóa ECDSA P-256) -> INITIALIZED -> ACTIVE/BLOCKED, PIN retry 3, PUK retry 5,
 * ký SHA256withECDSA (DER) chỉ khi ACTIVE + PIN đã verify.
 *
 * <p>Đồng thời đóng vai "reader ảo": {@link #insertBlankCard()}, {@link #insertCard()}, {@link #removeCard()}, {@link #reset()}.
 *
 * <p>Persist (mô phỏng EEPROM): mặc định bật, ghi vào {@code ~/.smartresident/sim-card.bin} sau mỗi lệnh làm thay đổi
 * trạng thái bền (khóa riêng PKCS#8 + băm PBKDF2 của PIN/PUK + bộ đếm). Định dạng nhị phân tự định nghĩa, không dùng
 * Java serialization. Đây chỉ là mô phỏng phục vụ demo — khóa riêng nằm trong tệp của người dùng, KHÔNG phải kho khóa an toàn.
 * Trạng thái phiên (applet đã SELECT, PIN đã verify) không bao giờ được lưu.
 */
public final class SimulatedCardTransport implements CardTransport {

    public static final String READER_NAME = "Simulator (phần mềm)";
    public static final Path DEFAULT_FILE = Path.of(System.getProperty("user.home"), ".smartresident", "sim-card.bin");

    private static final Logger LOG = Logger.getLogger("com.smartresident.card.sim");
    private static final int MAGIC = 0x53524353; // "SRCS"
    private static final int FILE_VERSION = 2;   // 2: thêm ảnh chân dung (đọc được cả tệp bản 1)
    private static final int PBKDF2_ITERATIONS = 10_000;

    /** Dữ liệu bền của thẻ (mô phỏng EEPROM). */
    private static final class CardData {
        int state = Apdu.STATE_BLANK;
        int flags;
        final int verMajor = 1;
        final int verMinor = 0;
        int pinTries = Apdu.PIN_MAX_TRIES;
        int pukTries = Apdu.PUK_MAX_TRIES;
        byte[] cardId = new byte[16];
        byte[] keyId = new byte[16];
        PrivateKey privateKey;
        byte[] privateKeyPkcs8;
        byte[] publicRaw;
        byte[] pinSalt;
        byte[] pinHash;
        byte[] pukSalt;
        byte[] pukHash;
        // ảnh chân dung (mô phỏng applet): photo là vùng đã cấp phát (EEPROM), photoLen > 0 khi ảnh hợp lệ
        byte[] photo;
        int photoLen;
        byte[] photoTag = new byte[Apdu.PHOTO_TAG_LEN];
        boolean photoUploading;
        int photoExpect;
        int photoWritten;
        byte[] photoExpectTag = new byte[Apdu.PHOTO_TAG_LEN];

        boolean hasKey() { return privateKey != null; }
    }

    private final SecureRandom random = new SecureRandom();
    private final List<Runnable> changeListeners = new CopyOnWriteArrayList<>();
    private Path file;
    private boolean persist;

    private CardData card;          // thẻ vật lý hiện có (null = chưa có thẻ nào)
    private boolean inserted;
    private boolean selected;
    private boolean pinVerified;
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
                return sw(Apdu.SW_CLA_NOT_SUPPORTED);
            }
            if (!selected) {
                return sw(Apdu.SW_INS_NOT_SUPPORTED); // applet chưa được SELECT
            }
            return switch (ins) {
                case Apdu.INS_GET_CARD_INFO -> noData(data) ? cardInfo() : sw(Apdu.SW_WRONG_LENGTH);
                case Apdu.INS_GET_CARD_STATE -> noData(data) ? ok(new byte[] {(byte) card.state}) : sw(Apdu.SW_WRONG_LENGTH);
                case Apdu.INS_VERIFY_PIN -> verifyPin(data);
                case Apdu.INS_CHANGE_PIN -> changePin(data);
                case Apdu.INS_UNBLOCK_PIN -> unblockPin(data);
                case Apdu.INS_GET_PUBLIC_KEY -> noData(data) ? getPublicKey() : sw(Apdu.SW_WRONG_LENGTH);
                case Apdu.INS_GET_KEY_INFO -> noData(data) ? getKeyInfo() : sw(Apdu.SW_WRONG_LENGTH);
                case Apdu.INS_SIGN_CHALLENGE, Apdu.INS_SIGN_TRANSACTION -> sign(data);
                case Apdu.INS_RESET_SESSION -> {
                    pinVerified = false;
                    yield sw(Apdu.SW_OK);
                }
                case Apdu.INS_PERSONALIZE -> personalize(data);
                case Apdu.INS_SET_CARD_STATE -> setCardState(p1, data);
                case Apdu.INS_GET_PHOTO_INFO -> noData(data) ? photoInfo() : sw(Apdu.SW_WRONG_LENGTH);
                case Apdu.INS_PHOTO_BEGIN -> photoBegin(data);
                case Apdu.INS_PHOTO_WRITE -> photoWrite((p1 << 8) | p2, data);
                case Apdu.INS_PHOTO_COMMIT -> noData(data) ? photoCommit() : sw(Apdu.SW_WRONG_LENGTH);
                case Apdu.INS_PHOTO_READ -> photoRead((p1 << 8) | p2);
                case Apdu.INS_PHOTO_DELETE -> noData(data) ? photoDelete() : sw(Apdu.SW_WRONG_LENGTH);
                default -> sw(Apdu.SW_INS_NOT_SUPPORTED);
            };
        } finally {
            Arrays.fill(data, (byte) 0);
        }
    }

    private static boolean noData(byte[] d) { return d.length == 0; }

    private byte[] doSelect(int p1, byte[] data) {
        if (p1 != 0x04) {
            return sw(Apdu.SW_NOT_FOUND);
        }
        if (!Arrays.equals(data, Apdu.AID)) {
            return sw(Apdu.SW_NOT_FOUND);
        }
        selected = true;
        pinVerified = false;
        return sw(Apdu.SW_OK);
    }

    private byte[] cardInfo() {
        byte[] r = new byte[22];
        System.arraycopy(card.cardId, 0, r, 0, 16);
        r[16] = (byte) card.verMajor;
        r[17] = (byte) card.verMinor;
        r[18] = (byte) card.state;
        r[19] = (byte) card.flags;
        r[20] = (byte) card.pinTries;
        r[21] = (byte) card.pukTries;
        return ok(r);
    }

    private boolean pinUsable() { return card.state == Apdu.STATE_INITIALIZED || card.state == Apdu.STATE_ACTIVE; }

    private byte[] verifyPin(byte[] d) throws GeneralSecurityException {
        if (!pinUsable()) {
            return sw(Apdu.SW_CONDITIONS_NOT_SATISFIED);
        }
        if (d.length < 1 || (d[0] & 0xFF) + 1 != d.length || !validPinLen(d[0] & 0xFF)) {
            return sw(Apdu.SW_WRONG_LENGTH);
        }
        int n = d[0] & 0xFF;
        if (!Apdu.isDigits(d, 1, n)) {
            return sw(Apdu.SW_WRONG_DATA);
        }
        if (card.pinTries == 0) {
            pinVerified = false;
            return sw(Apdu.SW_AUTH_BLOCKED);
        }
        if (secretMatches(card.pinSalt, card.pinHash, d, 1, n)) {
            card.pinTries = Apdu.PIN_MAX_TRIES;
            pinVerified = true;
            dirty = true;
            return sw(Apdu.SW_OK);
        }
        pinVerified = false;
        card.pinTries--;
        dirty = true;
        return card.pinTries == 0 ? sw(Apdu.SW_AUTH_BLOCKED) : sw(Apdu.SW_VERIFY_FAILED_BASE | card.pinTries);
    }

    private byte[] changePin(byte[] d) throws GeneralSecurityException {
        if (!pinUsable() || !pinVerified) {
            return sw(pinUsable() ? Apdu.SW_SECURITY_NOT_SATISFIED : Apdu.SW_CONDITIONS_NOT_SATISFIED);
        }
        if (d.length < 1 || (d[0] & 0xFF) + 1 != d.length) {
            return sw(Apdu.SW_WRONG_LENGTH);
        }
        int n = d[0] & 0xFF;
        if (!Apdu.isPinFormat(d, 1, n)) {
            return sw(Apdu.SW_WRONG_DATA);
        }
        setPin(d, 1, n);
        card.flags &= ~Apdu.FLAG_PIN_MUST_CHANGE;
        card.pinTries = Apdu.PIN_MAX_TRIES;
        dirty = true;
        return sw(Apdu.SW_OK);
    }

    private byte[] unblockPin(byte[] d) throws GeneralSecurityException {
        if (!pinUsable()) {
            return sw(Apdu.SW_CONDITIONS_NOT_SATISFIED);
        }
        if (d.length < 2 || (d[0] & 0xFF) != Apdu.PUK_LEN) {
            return sw(Apdu.SW_WRONG_LENGTH);
        }
        int pukLen = d[0] & 0xFF;
        int newOff = 1 + pukLen + 1;
        if (d.length < newOff || d.length != newOff + (d[1 + pukLen] & 0xFF)) {
            return sw(Apdu.SW_WRONG_LENGTH);
        }
        int newLen = d[1 + pukLen] & 0xFF;
        if (!Apdu.isPinFormat(d, newOff, newLen) || !Apdu.isDigits(d, 1, pukLen)) {
            return sw(Apdu.SW_WRONG_DATA);
        }
        if (card.pukTries == 0) {
            return sw(Apdu.SW_AUTH_BLOCKED);
        }
        if (!secretMatches(card.pukSalt, card.pukHash, d, 1, pukLen)) {
            card.pukTries--;
            dirty = true;
            return card.pukTries == 0 ? sw(Apdu.SW_AUTH_BLOCKED) : sw(Apdu.SW_VERIFY_FAILED_BASE | card.pukTries);
        }
        setPin(d, newOff, newLen);
        card.pinTries = Apdu.PIN_MAX_TRIES;
        card.pukTries = Apdu.PUK_MAX_TRIES;
        card.flags &= ~Apdu.FLAG_PIN_MUST_CHANGE;
        pinVerified = false;
        dirty = true;
        return sw(Apdu.SW_OK);
    }

    private byte[] getPublicKey() {
        if (!card.hasKey()) {
            return sw(Apdu.SW_NOT_FOUND);
        }
        return ok(card.publicRaw.clone());
    }

    private byte[] getKeyInfo() throws GeneralSecurityException {
        if (!card.hasKey()) {
            return sw(Apdu.SW_NOT_FOUND);
        }
        byte[] r = new byte[51];
        System.arraycopy(card.keyId, 0, r, 0, 16);
        r[16] = Apdu.ALG_ECDSA_P256_SHA256;
        r[17] = 0x01;
        r[18] = 0x00; // 256 = 0x0100
        byte[] fp = MessageDigest.getInstance("SHA-256").digest(card.publicRaw);
        System.arraycopy(fp, 0, r, 19, 32);
        return ok(r);
    }

    private byte[] sign(byte[] payload) throws GeneralSecurityException {
        if (card.state != Apdu.STATE_ACTIVE) {
            return sw(Apdu.SW_CONDITIONS_NOT_SATISFIED);
        }
        if (!pinVerified) {
            return sw(Apdu.SW_SECURITY_NOT_SATISFIED);
        }
        if (payload.length < 1 || payload.length > Apdu.MAX_PAYLOAD) {
            return sw(Apdu.SW_WRONG_LENGTH);
        }
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initSign(card.privateKey, random);
        s.update(payload);
        return ok(s.sign());
    }

    private byte[] personalize(byte[] d) throws GeneralSecurityException {
        if (card.state != Apdu.STATE_BLANK) {
            return sw(Apdu.SW_CONDITIONS_NOT_SATISFIED);
        }
        if (d.length < 16 + 16 + 1) {
            return sw(Apdu.SW_WRONG_LENGTH);
        }
        int pinLen = d[32] & 0xFF;
        if (d.length != 33 + pinLen + Apdu.PUK_LEN || !validPinLen(pinLen)) {
            return sw(Apdu.SW_WRONG_LENGTH);
        }
        if (!Apdu.isDigits(d, 33, pinLen) || !Apdu.isDigits(d, 33 + pinLen, Apdu.PUK_LEN)
                || allZero(d, 0, 16) || allZero(d, 16, 16)) {
            return sw(Apdu.SW_WRONG_DATA);
        }
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"), random);
        KeyPair kp = g.generateKeyPair();
        CardData c = card;
        c.cardId = Arrays.copyOfRange(d, 0, 16);
        c.keyId = Arrays.copyOfRange(d, 16, 32);
        c.privateKey = kp.getPrivate();
        c.privateKeyPkcs8 = kp.getPrivate().getEncoded();
        c.publicRaw = rawPoint((ECPublicKey) kp.getPublic());
        setPin(d, 33, pinLen);
        c.pukSalt = new byte[16];
        random.nextBytes(c.pukSalt);
        c.pukHash = hashSecret(c.pukSalt, d, 33 + pinLen, Apdu.PUK_LEN);
        c.pinTries = Apdu.PIN_MAX_TRIES;
        c.pukTries = Apdu.PUK_MAX_TRIES;
        c.flags = Apdu.FLAG_PIN_MUST_CHANGE;
        c.state = Apdu.STATE_INITIALIZED;
        pinVerified = false;
        dirty = true;
        return sw(Apdu.SW_OK);
    }

    private byte[] setCardState(int newState, byte[] d) throws GeneralSecurityException {
        if (newState != Apdu.STATE_ACTIVE && newState != Apdu.STATE_BLOCKED) {
            return sw(Apdu.SW_WRONG_DATA);
        }
        if (d.length != 1 + Apdu.PUK_LEN || (d[0] & 0xFF) != Apdu.PUK_LEN) {
            return sw(Apdu.SW_WRONG_LENGTH);
        }
        if (!Apdu.isDigits(d, 1, Apdu.PUK_LEN)) {
            return sw(Apdu.SW_WRONG_DATA);
        }
        int cur = card.state;
        boolean allowed = newState == Apdu.STATE_ACTIVE
                ? (cur == Apdu.STATE_INITIALIZED || cur == Apdu.STATE_BLOCKED)
                : (cur == Apdu.STATE_INITIALIZED || cur == Apdu.STATE_ACTIVE);
        if (!allowed) {
            return sw(Apdu.SW_CONDITIONS_NOT_SATISFIED);
        }
        if (card.pukTries == 0) {
            return sw(Apdu.SW_AUTH_BLOCKED);
        }
        if (!secretMatches(card.pukSalt, card.pukHash, d, 1, Apdu.PUK_LEN)) {
            card.pukTries--;
            dirty = true;
            return card.pukTries == 0 ? sw(Apdu.SW_AUTH_BLOCKED) : sw(Apdu.SW_VERIFY_FAILED_BASE | card.pukTries);
        }
        card.pukTries = Apdu.PUK_MAX_TRIES;
        card.state = newState;
        pinVerified = false;
        dirty = true;
        return sw(Apdu.SW_OK);
    }

    // ------------------------------------------------------------------ tiện ích nội bộ

    // ---- ảnh chân dung: cùng quy tắc với applet (xem SmartResidentApplet) ----

    private int photoFree() { return Math.max(0, persistentMemory - (card.photo == null ? 0 : card.photo.length)); }

    private byte[] photoInfo() {
        CardData c = card;
        byte[] r = new byte[Apdu.PHOTO_INFO_LEN];
        r[0] = (byte) ((c.photoLen > 0 ? 1 : 0) | (c.photoUploading ? 2 : 0));
        r[1] = (byte) (c.photoLen >> 8);
        r[2] = (byte) c.photoLen;
        if (c.photoLen > 0) {
            System.arraycopy(c.photoTag, 0, r, 3, Apdu.PHOTO_TAG_LEN);
        }
        int cap = c.photo == null ? 0 : c.photo.length;
        int free = Math.min(photoFree(), 0x7FFF);
        r[11] = (byte) (cap >> 8);
        r[12] = (byte) cap;
        r[13] = (byte) (free >> 8);
        r[14] = (byte) free;
        r[15] = (byte) (Apdu.PHOTO_MAX >> 8);
        r[16] = (byte) Apdu.PHOTO_MAX;
        return ok(r);
    }

    private byte[] photoWritable() {
        if (!pinUsable()) {
            return sw(Apdu.SW_CONDITIONS_NOT_SATISFIED);
        }
        return pinVerified ? null : sw(Apdu.SW_SECURITY_NOT_SATISFIED);
    }

    private byte[] photoBegin(byte[] d) {
        byte[] err = photoWritable();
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
        CardData c = card;
        if (c.photo == null || c.photo.length < len) {
            if (photoFree() < len + Apdu.PHOTO_RESERVE) {
                return sw(Apdu.SW_FILE_FULL);
            }
            c.photo = new byte[len];   // vùng cũ (nếu có) được giải phóng (mô phỏng requestObjectDeletion)
        }
        c.photoLen = 0;
        c.photoUploading = true;
        c.photoExpect = len;
        c.photoWritten = 0;
        System.arraycopy(d, 2, c.photoExpectTag, 0, Apdu.PHOTO_TAG_LEN);
        dirty = true;
        return sw(Apdu.SW_OK);
    }

    private byte[] photoWrite(int offset, byte[] d) {
        byte[] err = photoWritable();
        if (err != null) {
            return err;
        }
        CardData c = card;
        if (!c.photoUploading) {
            return sw(Apdu.SW_CONDITIONS_NOT_SATISFIED);
        }
        if (d.length < 1 || offset != c.photoWritten || offset + d.length > c.photoExpect) {
            return sw(Apdu.SW_WRONG_DATA);
        }
        System.arraycopy(d, 0, c.photo, offset, d.length);
        c.photoWritten += d.length;
        return sw(Apdu.SW_OK);
    }

    private byte[] photoCommit() throws GeneralSecurityException {
        byte[] err = photoWritable();
        if (err != null) {
            return err;
        }
        CardData c = card;
        if (!c.photoUploading || c.photoWritten != c.photoExpect) {
            return sw(Apdu.SW_CONDITIONS_NOT_SATISFIED);
        }
        byte[] h = MessageDigest.getInstance("SHA-256").digest(Arrays.copyOf(c.photo, c.photoExpect));
        c.photoUploading = false;
        dirty = true;
        if (!MessageDigest.isEqual(Arrays.copyOf(h, Apdu.PHOTO_TAG_LEN), c.photoExpectTag)) {
            return sw(Apdu.SW_WRONG_DATA);   // ảnh hỏng khi truyền: không công bố
        }
        c.photoLen = c.photoExpect;
        System.arraycopy(c.photoExpectTag, 0, c.photoTag, 0, Apdu.PHOTO_TAG_LEN);
        return sw(Apdu.SW_OK);
    }

    private byte[] photoRead(int offset) {
        CardData c = card;
        if (c.photoLen <= 0) {
            return sw(Apdu.SW_NOT_FOUND);
        }
        if (offset >= c.photoLen) {
            return sw(Apdu.SW_WRONG_DATA);
        }
        int n = Math.min(Apdu.PHOTO_CHUNK + 40, c.photoLen - offset);   // applet trả tối đa 240 byte mỗi lần
        return ok(Arrays.copyOfRange(c.photo, offset, offset + n));
    }

    private byte[] photoDelete() {
        byte[] err = photoWritable();
        if (err != null) {
            return err;
        }
        CardData c = card;
        c.photo = null;   // giải phóng vùng nhớ
        c.photoLen = 0;
        c.photoUploading = false;
        c.photoExpect = 0;
        c.photoWritten = 0;
        Arrays.fill(c.photoTag, (byte) 0);
        dirty = true;
        return sw(Apdu.SW_OK);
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
        pinVerified = false;
    }

    private void removeLocked() {
        inserted = false;
        resetSessionLocked();
        epoch++;
    }

    private void setPin(byte[] src, int off, int len) throws GeneralSecurityException {
        card.pinSalt = new byte[16];
        random.nextBytes(card.pinSalt);
        card.pinHash = hashSecret(card.pinSalt, src, off, len);
    }

    private static byte[] hashSecret(byte[] salt, byte[] src, int off, int len) throws GeneralSecurityException {
        char[] chars = new char[len];
        for (int i = 0; i < len; i++) {
            chars[i] = (char) (src[off + i] & 0xFF);
        }
        PBEKeySpec spec = new PBEKeySpec(chars, salt, PBKDF2_ITERATIONS, 256);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } finally {
            spec.clearPassword();
            Arrays.fill(chars, '\0');
        }
    }

    private static boolean secretMatches(byte[] salt, byte[] hash, byte[] src, int off, int len)
            throws GeneralSecurityException {
        if (salt == null || hash == null) {
            return false;
        }
        byte[] h = hashSecret(salt, src, off, len);
        try {
            return MessageDigest.isEqual(h, hash);
        } finally {
            Arrays.fill(h, (byte) 0);
        }
    }

    private static byte[] rawPoint(ECPublicKey k) {
        byte[] r = new byte[65];
        r[0] = 0x04;
        copyFixed(k.getW().getAffineX(), r, 1);
        copyFixed(k.getW().getAffineY(), r, 33);
        return r;
    }

    private static void copyFixed(BigInteger v, byte[] dst, int off) {
        byte[] b = v.toByteArray();
        int srcOff = Math.max(0, b.length - 32);
        int len = b.length - srcOff;
        System.arraycopy(b, srcOff, dst, off + 32 - len, len);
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
            out.write(c.publicRaw);
            out.writeShort(c.privateKeyPkcs8.length);
            out.write(c.privateKeyPkcs8);
            out.write(c.pinSalt);
            out.write(c.pinHash);
            out.write(c.pukSalt);
            out.write(c.pukHash);
        }
        // v2: ảnh chân dung (chỉ ảnh đã commit; phiên ghi dở không được lưu)
        boolean hasPhoto = c.photoLen > 0 && c.photo != null;
        out.writeBoolean(hasPhoto);
        if (hasPhoto) {
            out.writeShort(c.photoLen);
            out.writeShort(c.photo.length);
            out.write(c.photoTag);
            out.write(c.photo, 0, c.photo.length);
        }
        out.flush();
        return bos.toByteArray();
    }

    /** Nạp thẻ từ tệp; lỗi/hỏng -> null (coi như chưa có thẻ), không ném. */
    private CardData load() {
        if (file == null || !Files.isRegularFile(file)) {
            return null;
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(Files.readAllBytes(file)))) {
            if (in.readInt() != MAGIC) {
                throw new IOException("sai định dạng");
            }
            int version = in.readUnsignedByte();
            if (version != 1 && version != FILE_VERSION) {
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
                c.publicRaw = in.readNBytes(65);
                int n = in.readUnsignedShort();
                if (n < 1 || n > 512) {
                    throw new IOException("độ dài khóa");
                }
                c.privateKeyPkcs8 = in.readNBytes(n);
                c.pinSalt = in.readNBytes(16);
                c.pinHash = in.readNBytes(32);
                c.pukSalt = in.readNBytes(16);
                c.pukHash = in.readNBytes(32);
                c.privateKey = KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(c.privateKeyPkcs8));
            } else if (c.state != Apdu.STATE_BLANK) {
                throw new IOException("thẻ đã cá thể hóa nhưng thiếu khóa");
            }
            if (version >= 2 && in.readBoolean()) {
                int len = in.readUnsignedShort();
                int cap = in.readUnsignedShort();
                if (len < 1 || len > Apdu.PHOTO_MAX || cap < len || cap > Apdu.PHOTO_MAX) {
                    throw new IOException("ảnh ngoài miền");
                }
                c.photoLen = len;
                c.photoTag = in.readNBytes(Apdu.PHOTO_TAG_LEN);
                c.photo = in.readNBytes(cap);
                if (c.photoTag.length != Apdu.PHOTO_TAG_LEN || c.photo.length != cap) {
                    throw new IOException("ảnh bị cắt cụt");
                }
            }
            if (c.cardId.length != 16 || c.keyId.length != 16
                    || (c.hasKey() && (c.publicRaw.length != 65 || c.pinHash.length != 32 || c.pukHash.length != 32))) {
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
