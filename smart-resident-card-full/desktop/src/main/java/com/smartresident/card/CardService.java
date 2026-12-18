package com.smartresident.card;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * Đóng gói APDU của applet Smart Resident Card (docs/APDU_SPEC.md) trên một {@link CardTransport}.
 * Mỗi lệnh: dựng APDU, gửi, kiểm tra SW (không chỉ exception) rồi ánh xạ lỗi thành {@link AppException}
 * (thông báo tiếng Việt, {@link CardApduException} giữ SW). Mảng PIN/PUK do lớp này tạo ra được xóa ngay sau khi gửi;
 * mảng/char[] do người gọi truyền vào KHÔNG bị xóa — người gọi tự xóa sau khi dùng.
 *
 * <p>Đồng bộ và có thể chặn (I/O PC/SC): <b>không gọi từ EDT</b>, dùng {@code Async.run(...)}/thread nền.
 * Các lệnh được tuần tự hóa bằng một khóa nội bộ. Tự SELECT applet khi phiên với thẻ bị mất (rút/cắm, reset).
 * PIN/PUK/mkT không bao giờ xuất hiện trong thông báo lỗi hay log; APDU trace (tùy chọn) che dữ liệu lệnh 20/21/22/40/41/60–66/72/74/80/82/90–93.
 *
 * <p>Thứ tự xác thực: {@link #verifyPin} mở khóa MK/DEK và khóa riêng RSA (đã bọc bằng MK) trên thẻ, rồi {@link #signChallenge}
 * (RSA-PSS) chứng minh <b>thẻ thật</b>; {@link #signTransaction} chứng minh <b>chủ thẻ</b> + ký giao dịch. Cả hai lệnh ký đều cần
 * PIN đã xác thực (chưa: SW 6982). Hợp đồng byte: docs/APDU_SPEC.md (v2).
 */
public class CardService {

    /** Người quan sát sự kiện thẻ (do CardManager cài). Gọi trong khi service đang giữ khóa: không chặn lâu. */
    public interface Observer {
        default void onPinVerified() { }
        /** PIN session có thể đã mất (RESET_SESSION, SELECT lại sau khi mất phiên). */
        default void onSessionLost() { }
        default void onPinBlocked() { }
        default void onCardInfo(CardInfo info) { }
        default void onCardState(int state) { }
        default void onActivity() { }
        /** Lỗi tầng transport (CARD_NOT_PRESENT / READER_NOT_FOUND / CARD_ERROR). */
        default void onTransportFailure(AppException e) { }
    }

    private static final Observer NO_OBSERVER = new Observer() { };

    private final CardTransport transport;
    private final ReentrantLock lock = new ReentrantLock();
    private volatile Observer observer = NO_OBSERVER;
    private volatile Consumer<String> trace;
    private long selectedEpoch = Long.MIN_VALUE;

    public CardService(CardTransport transport) { this.transport = transport; }

    public CardTransport transport() { return transport; }

    /** Mã phiên của đường truyền: đổi khi thẻ bị rút/cắm lại hoặc reset (khi đó phiên PIN trên thẻ chắc chắn đã mất). */
    public long sessionEpoch() { return transport.sessionEpoch(); }

    public void setObserver(Observer o) { this.observer = o == null ? NO_OBSERVER : o; }

    /** Bật APDU trace (null = tắt). Dữ liệu lệnh nhạy cảm bị che. */
    public void setTrace(Consumer<String> trace) { this.trace = trace; }

    // ------------------------------------------------------------------ lệnh nghiệp vụ

    /** SELECT applet theo AID. @throws AppException APPLET_NOT_SUPPORTED nếu thẻ không có applet. */
    public void selectApplet() {
        lock.lock();
        try {
            doSelect();
        } finally {
            lock.unlock();
        }
    }

    public CardInfo getCardInfo() {
        lock.lock();
        try {
            byte[] d = exec(Apdu.INS_GET_CARD_INFO, 0, null, true);
            if (d.length != Apdu.CARD_INFO_LEN) {
                throw badResponse("GET_CARD_INFO");
            }
            ByteBuffer b = ByteBuffer.wrap(d);
            long msb = b.getLong();
            long lsb = b.getLong();
            CardInfo info = new CardInfo(new UUID(msb, lsb), d[16] & 0xFF, d[17] & 0xFF, d[18] & 0xFF,
                    d[19] & 0xFF, d[20] & 0xFF, d[21] & 0xFF, u16(d, 22));
            observer.onCardInfo(info);
            return info;
        } finally {
            lock.unlock();
        }
    }

    public byte getCardState() {
        lock.lock();
        try {
            byte[] d = exec(Apdu.INS_GET_CARD_STATE, 0, null, true);
            if (d.length != 1) {
                throw badResponse("GET_CARD_STATE");
            }
            observer.onCardState(d[0] & 0xFF);
            return d[0];
        } finally {
            lock.unlock();
        }
    }

    /** VERIFY_PIN. Sai: PIN_INVALID kèm retriesLeft (> 0); hết lượt: PIN_BLOCKED. Không bao giờ ghi PIN vào log. */
    public void verifyPin(char[] pin) {
        byte[] data = pinField(pin);
        lock.lock();
        try {
            exec(Apdu.INS_VERIFY_PIN, 0, data, false);
            observer.onPinVerified();
        } catch (AppException e) {
            if (e.code() == ErrorCode.PIN_BLOCKED) {
                observer.onPinBlocked();
            }
            throw e;
        } finally {
            Arrays.fill(data, (byte) 0);
            lock.unlock();
        }
    }

    /**
     * CHANGE_PIN (cần đã verify PIN; cho phép khi còn PIN_MUST_CHANGE). Thẻ dẫn xuất KEK mới và bọc lại MK (W_PIN);
     * MK/DEK/dữ liệu mã hóa không đổi. Thành công: xóa cờ PIN_MUST_CHANGE, phiên PIN vẫn còn.
     */
    public void changePin(char[] newPin) {
        byte[] data = pinField(newPin);
        lock.lock();
        try {
            exec(Apdu.INS_CHANGE_PIN, 0, data, false);
        } finally {
            Arrays.fill(data, (byte) 0);
            lock.unlock();
        }
        refreshInfoQuietly();
    }

    /**
     * UNBLOCK_PIN bằng PUK (8–16 chữ số ASCII): thẻ mở MK bằng KEK_PUK rồi bọc lại bằng KEK từ PIN mới (dữ liệu giữ nguyên,
     * xóa PIN_MUST_CHANGE, hủy phiên). PUK sai: PIN_INVALID (thông báo "PUK ...") kèm retriesLeft.
     */
    public void unblockPin(byte[] puk, char[] newPin) {
        checkPuk(puk);
        byte[] pinField = pinField(newPin);
        byte[] data = new byte[1 + puk.length + pinField.length];
        data[0] = (byte) puk.length;
        System.arraycopy(puk, 0, data, 1, puk.length);
        System.arraycopy(pinField, 0, data, 1 + puk.length, pinField.length);
        Arrays.fill(pinField, (byte) 0);
        lock.lock();
        try {
            exec(Apdu.INS_UNBLOCK_PIN, 0, data, false);
        } finally {
            Arrays.fill(data, (byte) 0);
            lock.unlock();
        }
        refreshInfoQuietly();
    }

    /** GET_PUBLIC_KEY: khóa công khai RSA-2048 dạng thô {@code modulus[256] || exponent[3]} (2 lệnh: P1=0 modulus, P1=1 exponent). */
    public byte[] getPublicKey() {
        lock.lock();
        try {
            byte[] mod = exec(Apdu.INS_GET_PUBLIC_KEY, 0, 0, null, true);
            byte[] exp = exec(Apdu.INS_GET_PUBLIC_KEY, 1, 0, null, true);
            if (mod.length != Apdu.RSA_MODULUS_LEN || (mod[0] & 0x80) == 0 || exp.length != Apdu.RSA_EXPONENT_LEN) {
                throw badResponse("GET_PUBLIC_KEY");
            }
            byte[] d = new byte[Apdu.PUBLIC_KEY_LEN];
            System.arraycopy(mod, 0, d, 0, mod.length);
            System.arraycopy(exp, 0, d, mod.length, exp.length);
            return d;
        } finally {
            lock.unlock();
        }
    }

    public KeyInfo getKeyInfo() {
        lock.lock();
        try {
            byte[] d = exec(Apdu.INS_GET_KEY_INFO, 0, null, true);
            if (d.length != 51) {
                throw badResponse("GET_KEY_INFO");
            }
            ByteBuffer b = ByteBuffer.wrap(d);
            UUID keyId = new UUID(b.getLong(), b.getLong());
            return new KeyInfo(keyId, d[16] & 0xFF, ((d[17] & 0xFF) << 8) | (d[18] & 0xFF), Arrays.copyOfRange(d, 19, 51));
        } finally {
            lock.unlock();
        }
    }

    /**
     * SIGN_CHALLENGE — xác thực THẺ bằng khóa riêng RSA (thẻ phải ACTIVE và đã {@link #verifyPin}: khóa riêng chỉ được giải mã sau
     * khi nhập PIN, chưa thì SECURITY_NOT_SATISFIED/6982; vẫn dùng được khi PIN_MUST_CHANGE còn bật; operation phải là CARD_AUTH 0001).
     * Trả chữ ký RSASSA-PSS (SHA-256, MGF1-SHA-256, salt 32 B) 256 byte. Chứng minh thẻ vật lý nắm khóa riêng đã đăng ký.
     */
    public byte[] signChallenge(byte[] payload) { return sign(Apdu.INS_SIGN_CHALLENGE, payload); }

    /**
     * SIGN_TRANSACTION — xác thực CHỦ THẺ + ký giao dịch (thẻ ACTIVE, đã {@link #verifyPin}, PIN_MUST_CHANGE = 0,
     * operation 0003..0007). Chưa đổi PIN mặc định: ném PIN_CHANGE_REQUIRED. Trả chữ ký RSASSA-PSS 256 byte.
     */
    public byte[] signTransaction(byte[] payload) { return sign(Apdu.INS_SIGN_TRANSACTION, payload); }

    private byte[] sign(int ins, byte[] payload) {
        if (payload == null || payload.length < 5 || payload.length > Apdu.MAX_PAYLOAD) {
            throw new AppException(ErrorCode.VALIDATION_ERROR,
                    "Dữ liệu cần ký phải dài 5–" + Apdu.MAX_PAYLOAD + " byte.");
        }
        lock.lock();
        try {
            byte[] sig = exec(ins, 0, payload, true);
            if (sig.length != Apdu.SIGNATURE_LEN) {
                throw badResponse(ins == Apdu.INS_SIGN_CHALLENGE ? "SIGN_CHALLENGE" : "SIGN_TRANSACTION");
            }
            observer.onActivity();
            return sig;
        } finally {
            lock.unlock();
        }
    }

    /** RESET_SESSION: thẻ xóa trạng thái PIN đã verify. */
    public void resetSession() {
        lock.lock();
        try {
            exec(Apdu.INS_RESET_SESSION, 0, null, false);
            observer.onSessionLost();
        } finally {
            lock.unlock();
        }
    }

    /** Như {@link #resetSession()} nhưng bỏ qua nếu đang bận/thẻ lỗi (dùng khi dọn phiên). */
    public void resetSessionQuietly() {
        if (!lock.tryLock()) {
            return;
        }
        try {
            resetSession();
        } catch (AppException ignored) {
            // thẻ đã rút/lỗi: phiên đã mất sẵn; observer đã được báo
        } finally {
            lock.unlock();
        }
    }

    /**
     * Cá thể hóa thẻ BLANK (chỉ một lần): STAGE_WRITE khóa công khai Recovery (259 B) rồi PERSONALIZE. Thẻ tự sinh cặp RSA xác thực,
     * MK, DEK; dẫn xuất KEK_PIN/KEK_PUK bằng PBKDF2-HMAC-SHA256 ({@code kdfIter} vòng, 1000–65535) và bọc khóa; tạo
     * W_recovery = OAEP(RecoveryPub, MK). Kết quả: INITIALIZED, PIN_MUST_CHANGE + ESCROW_PRESENT.
     *
     * @param initialPin             PIN mặc định (6–8 chữ số)
     * @param puk                    PUK (8–16 chữ số ASCII)
     * @param recoveryPublicKeyRaw259 khóa công khai Recovery dạng thô {@code modulus[256] || exponent[3]}
     */
    public void personalize(UUID cardId, UUID keyId, int kdfIter, char[] initialPin, byte[] puk, byte[] recoveryPublicKeyRaw259) {
        if (cardId == null || keyId == null) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Thiếu card_id hoặc key_id.");
        }
        checkKdfIter(kdfIter);
        checkRecoveryKey(recoveryPublicKeyRaw259);
        byte[] data = personalizeData(cardId, keyId, kdfIter, initialPin, puk);
        lock.lock();
        try {
            stageWriteLocked(recoveryPublicKeyRaw259);
            exec(Apdu.INS_PERSONALIZE, 0, data, false);
        } finally {
            Arrays.fill(data, (byte) 0);
            lock.unlock();
        }
        refreshInfoQuietly();
    }

    private static byte[] personalizeData(UUID cardId, UUID keyId, int kdfIter, char[] initialPin, byte[] puk) {
        checkPuk(puk);
        byte[] pinField = pinField(initialPin);
        byte[] data = new byte[32 + 2 + pinField.length + 1 + puk.length];
        ByteBuffer b = ByteBuffer.wrap(data);
        b.putLong(cardId.getMostSignificantBits()).putLong(cardId.getLeastSignificantBits());
        b.putLong(keyId.getMostSignificantBits()).putLong(keyId.getLeastSignificantBits());
        b.putShort((short) kdfIter);
        b.put(pinField).put((byte) puk.length).put(puk);
        Arrays.fill(pinField, (byte) 0);
        return data;
    }

    private static void checkKdfIter(int kdfIter) {
        if (kdfIter < Apdu.KDF_ITER_MIN || kdfIter > Apdu.KDF_ITER_MAX) {
            throw new AppException(ErrorCode.VALIDATION_ERROR,
                    "Số vòng dẫn xuất khóa (kdfIter) phải trong khoảng " + Apdu.KDF_ITER_MIN + "–" + Apdu.KDF_ITER_MAX + ".");
        }
    }

    private static void checkRecoveryKey(byte[] raw) {
        if (raw == null || raw.length != Apdu.PUBLIC_KEY_LEN) {
            throw new AppException(ErrorCode.VALIDATION_ERROR,
                    "Khóa công khai Recovery phải dài " + Apdu.PUBLIC_KEY_LEN + " byte (modulus 256 + exponent 3).");
        }
    }

    /** STAGE_WRITE: ghi {@code data} vào đệm RAM của thẻ theo các gói ≤ 200 byte, offset tuần tự. Gọi khi đang giữ khóa. */
    private void stageWriteLocked(byte[] data) {
        for (int off = 0; off < data.length; off += Apdu.STAGE_CHUNK) {
            int n = Math.min(Apdu.STAGE_CHUNK, data.length - off);
            exec(Apdu.INS_STAGE_WRITE, off >> 8, off & 0xFF, Arrays.copyOfRange(data, off, off + n), false);
        }
    }

    /**
     * EXPORT_ESCROW (không cần PIN, chỉ là bản mã): {@code W_recovery[256]} và {@code W_DEK[60]} để backend lưu.
     * Thẻ BLANK: INVALID_STATE.
     */
    public Escrow exportEscrow() {
        lock.lock();
        try {
            byte[] wr = exec(Apdu.INS_EXPORT_ESCROW, 0, null, true);
            byte[] wd = exec(Apdu.INS_EXPORT_ESCROW, 1, null, true);
            if (wr.length != Apdu.W_RECOVERY_LEN || wd.length != Apdu.WRAP_LEN) {
                throw badResponse("EXPORT_ESCROW");
            }
            return new Escrow(wr, wd);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Bước 1 khôi phục sang thẻ mới (thẻ BLANK): RESTORE_BEGIN (thẻ sinh cặp RSA-2048 "khóa vận chuyển", private không xuất) rồi
     * GET_TRANSPORT_KEY. Trả public key dạng thô 259 byte để Recovery Service tạo {@code mkT = OAEP(TransportPub, MK)}.
     */
    public byte[] beginRestore() {
        lock.lock();
        try {
            exec(Apdu.INS_RESTORE_BEGIN, 0, null, false);
            byte[] mod = exec(Apdu.INS_GET_TRANSPORT_KEY, 0, 0, null, true);
            byte[] exp = exec(Apdu.INS_GET_TRANSPORT_KEY, 1, 0, null, true);
            if (mod.length != Apdu.RSA_MODULUS_LEN || (mod[0] & 0x80) == 0 || exp.length != Apdu.RSA_EXPONENT_LEN) {
                throw badResponse("GET_TRANSPORT_KEY");
            }
            byte[] d = new byte[Apdu.PUBLIC_KEY_LEN];
            System.arraycopy(mod, 0, d, 0, mod.length);
            System.arraycopy(exp, 0, d, mod.length, exp.length);
            return d;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Bước 2 khôi phục: STAGE_WRITE {@code RecoveryPub[259] || mkT[256] || W_DEK[60]} rồi PERSONALIZE_RESTORE. Thẻ giải mkT bằng khóa
     * vận chuyển → MK, mở W_DEK → DEK (sai: thẻ vẫn BLANK), sinh cặp RSA xác thực MỚI, PIN/PUK/salt mới, W_PIN/W_PUK/W_recovery mới;
     * W_DEK giữ nguyên nên bản mã dữ liệu cũ vẫn giải được. Kết quả: INITIALIZED + PIN_MUST_CHANGE.
     */
    public void personalizeRestore(UUID cardId, UUID keyId, int kdfIter, char[] pin, byte[] puk, byte[] recoveryPublicKeyRaw259,
                                   byte[] mkTransport, byte[] wDek) {
        if (cardId == null || keyId == null) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Thiếu card_id hoặc key_id.");
        }
        checkKdfIter(kdfIter);
        checkRecoveryKey(recoveryPublicKeyRaw259);
        if (mkTransport == null || mkTransport.length != Apdu.W_RECOVERY_LEN || wDek == null || wDek.length != Apdu.WRAP_LEN) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "mkT phải dài " + Apdu.W_RECOVERY_LEN + " byte và W_DEK "
                    + Apdu.WRAP_LEN + " byte.");
        }
        byte[] data = personalizeData(cardId, keyId, kdfIter, pin, puk);
        byte[] stage = new byte[Apdu.PUBLIC_KEY_LEN + mkTransport.length + wDek.length];
        System.arraycopy(recoveryPublicKeyRaw259, 0, stage, 0, Apdu.PUBLIC_KEY_LEN);
        System.arraycopy(mkTransport, 0, stage, Apdu.PUBLIC_KEY_LEN, mkTransport.length);
        System.arraycopy(wDek, 0, stage, Apdu.PUBLIC_KEY_LEN + mkTransport.length, wDek.length);
        lock.lock();
        try {
            stageWriteLocked(stage);
            exec(Apdu.INS_PERSONALIZE_RESTORE, 0, data, false);
        } finally {
            Arrays.fill(data, (byte) 0);
            Arrays.fill(stage, (byte) 0);
            lock.unlock();
        }
        refreshInfoQuietly();
    }

    /** SET_CARD_STATE bằng PUK: state = 2 (ACTIVE) hoặc 3 (BLOCKED). */
    public void setCardState(int state, byte[] puk) {
        if (state != Apdu.STATE_ACTIVE && state != Apdu.STATE_BLOCKED) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Chỉ được chuyển thẻ sang ACTIVE (2) hoặc BLOCKED (3).");
        }
        checkPuk(puk);
        byte[] data = new byte[1 + puk.length];
        data[0] = (byte) puk.length;
        System.arraycopy(puk, 0, data, 1, puk.length);
        lock.lock();
        try {
            exec(Apdu.INS_SET_CARD_STATE, state, data, false);
        } finally {
            Arrays.fill(data, (byte) 0);
            lock.unlock();
        }
        refreshInfoQuietly();
    }

    // ------------------------------------------------------------------ ảnh chân dung

    /** GET_PHOTO_INFO: ảnh hiện có, dung lượng cấp phát, bộ nhớ bền còn trống (không cần PIN). */
    public PhotoCardInfo getPhotoInfo() {
        lock.lock();
        try {
            return photoInfoLocked();
        } finally {
            lock.unlock();
        }
    }

    private PhotoCardInfo photoInfoLocked() {
        byte[] d = exec(Apdu.INS_GET_PHOTO_INFO, 0, 0, null, true);
        if (d.length != Apdu.PHOTO_INFO_LEN) {
            throw badResponse("GET_PHOTO_INFO");
        }
        int flags = d[0] & 0xFF;
        return new PhotoCardInfo((flags & 1) != 0, (flags & 2) != 0, u16(d, 1), Arrays.copyOfRange(d, 3, 3 + Apdu.PHOTO_TAG_LEN),
                u16(d, 11), u16(d, 13), u16(d, 15));
    }

    /**
     * Ghi ảnh (JPEG 64×64 xám, ≤ {@value Apdu#PHOTO_MAX} byte) lên thẻ, chia thành nhiều APDU: BEGIN (độ dài + mã nhận dạng),
     * WRITE × n (mỗi lệnh {@value Apdu#PHOTO_CHUNK} byte, offset là bội 192; thẻ mã hóa AES-256-GCM từng khối), COMMIT (thẻ so SHA-256 bản rõ với mã nhận dạng).
     * Cần PIN đã xác thực (cho phép khi còn PIN mặc định: chỉ ghi). Kiểm tra bộ nhớ trống TRƯỚC khi ghi (lỗi rõ ràng, không đụng tới ảnh cũ trên thẻ).
     * Ảnh cũ bị xóa ngay khi BEGIN: nếu đứt giữa chừng thẻ không có ảnh (CSDL vẫn giữ bản đầy đủ để ghi lại).
     *
     * @return thông tin ảnh trên thẻ sau khi ghi (đã đối chiếu mã nhận dạng)
     */
    public PhotoCardInfo writePhoto(byte[] jpeg) {
        if (jpeg == null || jpeg.length < 1) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Ảnh trống.");
        }
        if (jpeg.length > Apdu.PHOTO_MAX) {
            throw new AppException(ErrorCode.VALIDATION_ERROR,
                    "Ảnh cho thẻ quá lớn (" + jpeg.length + " byte, tối đa " + Apdu.PHOTO_MAX + ").");
        }
        byte[] tag = photoTag(jpeg);
        lock.lock();
        try {
            PhotoCardInfo before = photoInfoLocked();
            if (before.maxPhoto() < jpeg.length) {
                throw new AppException(ErrorCode.CARD_ERROR, "Applet chỉ nhận ảnh tối đa " + before.maxPhoto() + " byte.");
            }
            if (!before.canStore(jpeg.length)) {
                throw new AppException(ErrorCode.CARD_ERROR, "Thẻ không đủ bộ nhớ để lưu ảnh: cần " + jpeg.length
                        + " byte (+" + Apdu.PHOTO_RESERVE + " dự phòng), còn trống " + before.freeMemory()
                        + " byte; thiếu " + before.shortfall(jpeg.length) + " byte.");
            }
            byte[] begin = new byte[2 + Apdu.PHOTO_TAG_LEN];
            begin[0] = (byte) (jpeg.length >> 8);
            begin[1] = (byte) jpeg.length;
            System.arraycopy(tag, 0, begin, 2, tag.length);
            exec(Apdu.INS_PHOTO_BEGIN, 0, 0, begin, false);
            for (int off = 0; off < jpeg.length; off += Apdu.PHOTO_CHUNK) {
                int n = Math.min(Apdu.PHOTO_CHUNK, jpeg.length - off);
                exec(Apdu.INS_PHOTO_WRITE, off >> 8, off & 0xFF, Arrays.copyOfRange(jpeg, off, off + n), false);
            }
            exec(Apdu.INS_PHOTO_COMMIT, 0, 0, null, false);
            PhotoCardInfo after = photoInfoLocked();
            if (!after.hasPhoto() || after.length() != jpeg.length || !Arrays.equals(after.tag(), tag)) {
                throw new AppException(ErrorCode.CARD_ERROR, "Ảnh trên thẻ không khớp sau khi ghi. Hãy ghi lại.");
            }
            observer.onActivity();
            return after;
        } finally {
            lock.unlock();
        }
    }

    /** PHOTO_READ nhiều lần: đọc toàn bộ ảnh trên thẻ (thẻ giải mã AES-GCM từng khối 192 B; CẦN PIN đã xác thực và đã đổi PIN mặc định). NOT_FOUND nếu thẻ chưa có ảnh. */
    public byte[] readPhoto() {
        lock.lock();
        try {
            PhotoCardInfo pi = photoInfoLocked();
            if (!pi.hasPhoto() || pi.length() < 1) {
                throw new AppException(ErrorCode.NOT_FOUND, "Thẻ chưa có ảnh.");
            }
            byte[] out = new byte[pi.length()];
            int off = 0;
            while (off < out.length) {
                byte[] d = exec(Apdu.INS_PHOTO_READ, off >> 8, off & 0xFF, null, true);
                if (d.length == 0 || off + d.length > out.length) {
                    throw badResponse("PHOTO_READ");
                }
                System.arraycopy(d, 0, out, off, d.length);
                off += d.length;
            }
            if (!Arrays.equals(photoTag(out), pi.tag())) {
                throw new AppException(ErrorCode.CARD_ERROR, "Ảnh đọc từ thẻ không toàn vẹn (sai mã nhận dạng).");
            }
            return out;
        } finally {
            lock.unlock();
        }
    }

    /** PHOTO_DELETE (cần PIN đã xác thực): xóa ảnh và giải phóng bộ nhớ thẻ. */
    public void deletePhoto() {
        lock.lock();
        try {
            exec(Apdu.INS_PHOTO_DELETE, 0, 0, null, false);
        } finally {
            lock.unlock();
        }
    }

    // ------------------------------------------------------------------ thông tin cư dân (AES trên thẻ)

    /** INFO_STATUS (không cần PIN): thẻ đã có thông tin chưa, độ dài gốc, dung lượng tối đa. */
    public InfoCardStatus getInfoStatus() {
        lock.lock();
        try {
            return getInfoStatusLocked();
        } finally {
            lock.unlock();
        }
    }

    private InfoCardStatus getInfoStatusLocked() {
        byte[] d = exec(Apdu.INS_INFO_STATUS, 0, 0, null, true);
        if (d.length != Apdu.INFO_STATUS_LEN) {
            throw badResponse("INFO_STATUS");
        }
        return new InfoCardStatus((d[0] & 1) != 0, u16(d, 1), u16(d, 3));
    }

    /**
     * Ghi thông tin cư dân (blob ≤ {@value Apdu#INFO_MAX} byte): INFO_WRITE × n (≤ {@value Apdu#INFO_WRITE_CHUNK} byte, offset tuần tự)
     * rồi INFO_COMMIT — thẻ tự mã hóa AES-256-GCM theo khối 192 B (DEK mở bằng PIN) và lưu bản mã. Cần PIN đã xác thực
     * (cho phép khi còn PIN mặc định: chỉ ghi, không đọc lại được).
     * Thông tin cũ chỉ bị thay khi COMMIT thành công.
     */
    public InfoCardStatus writeInfo(byte[] blob) {
        if (blob == null || blob.length < 1 || blob.length > Apdu.INFO_MAX) {
            throw new AppException(ErrorCode.VALIDATION_ERROR,
                    "Thông tin ghi lên thẻ phải dài 1–" + Apdu.INFO_MAX + " byte.");
        }
        lock.lock();
        try {
            for (int off = 0; off < blob.length; off += Apdu.INFO_WRITE_CHUNK) {
                int n = Math.min(Apdu.INFO_WRITE_CHUNK, blob.length - off);
                exec(Apdu.INS_INFO_WRITE, off >> 8, off & 0xFF, Arrays.copyOfRange(blob, off, off + n), false);
            }
            exec(Apdu.INS_INFO_COMMIT, 0, 0, new byte[] {(byte) (blob.length >> 8), (byte) blob.length}, false);
            InfoCardStatus after = getInfoStatus();
            if (!after.present() || after.length() != blob.length) {
                throw new AppException(ErrorCode.CARD_ERROR, "Thông tin trên thẻ không khớp sau khi ghi. Hãy ghi lại.");
            }
            observer.onActivity();
            return after;
        } finally {
            lock.unlock();
        }
    }

    /** INFO_READ nhiều lần (khối 192 B): thẻ giải mã và trả thông tin gốc. CẦN PIN đã xác thực + đã đổi PIN mặc định. NOT_FOUND nếu chưa có. */
    public byte[] readInfo() {
        lock.lock();
        try {
            InfoCardStatus st = getInfoStatus();
            if (!st.present() || st.length() < 1) {
                throw new AppException(ErrorCode.NOT_FOUND, "Thẻ chưa có thông tin cư dân.");
            }
            return readChunks(Apdu.INS_INFO_READ, st.length(), "INFO_READ");
        } finally {
            lock.unlock();
        }
    }

    /**
     * Bản mã thông tin cư dân đúng như lưu trên thẻ (OBJ_RAW_READ type 01, không cần PIN): {@code prefix[8] || (ct_i || tag_i)*}.
     * NOT_FOUND nếu thẻ chưa có thông tin.
     */
    public byte[] readInfoRaw() { return readObjectRaw(Apdu.OBJ_INFO).raw(); }

    /** INFO_DELETE (cần PIN đã xác thực): xóa thông tin cư dân trên thẻ. */
    public void deleteInfo() {
        lock.lock();
        try {
            exec(Apdu.INS_INFO_DELETE, 0, 0, null, false);
        } finally {
            lock.unlock();
        }
    }

    private byte[] readChunks(int ins, int total, String name) {
        byte[] out = new byte[total];
        int off = 0;
        while (off < total) {
            byte[] d = exec(ins, off >> 8, off & 0xFF, null, true);
            if (d.length == 0 || off + d.length > total) {
                throw badResponse(name);
            }
            System.arraycopy(d, 0, out, off, d.length);
            off += d.length;
        }
        return out;
    }

    // ------------------------------------------------------------------ sao lưu / khôi phục bản mã đối tượng (OBJ_RAW_*)

    /**
     * Đọc nguyên văn bản mã của đối tượng ({@link Apdu#OBJ_INFO} hoặc {@link Apdu#OBJ_PHOTO}) bằng OBJ_RAW_READ — KHÔNG cần PIN
     * (chỉ là bản mã, chỉ giải được bằng DEK) — kèm độ dài và tag8 lấy từ INFO_STATUS / GET_PHOTO_INFO. Backend lưu bản này để
     * khôi phục sang thẻ mới. NOT_FOUND nếu thẻ chưa có đối tượng.
     */
    public ObjectBackup readObjectRaw(int type) {
        if (type != Apdu.OBJ_INFO && type != Apdu.OBJ_PHOTO) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Loại đối tượng phải là 1 (thông tin) hoặc 2 (ảnh).");
        }
        lock.lock();
        try {
            int len;
            byte[] tag8;
            if (type == Apdu.OBJ_INFO) {
                InfoCardStatus st = getInfoStatusLocked();
                if (!st.present() || st.length() < 1) {
                    throw new AppException(ErrorCode.NOT_FOUND, "Thẻ chưa có thông tin cư dân.");
                }
                len = st.length();
                tag8 = new byte[Apdu.PHOTO_TAG_LEN];
            } else {
                PhotoCardInfo pi = photoInfoLocked();
                if (!pi.hasPhoto() || pi.length() < 1) {
                    throw new AppException(ErrorCode.NOT_FOUND, "Thẻ chưa có ảnh.");
                }
                len = pi.length();
                tag8 = pi.tag().clone();
            }
            int total = Apdu.objectStorageSize(len);
            byte[] raw = new byte[total];
            int off = 0;
            while (off < total) {
                byte[] d = exec(Apdu.INS_OBJ_RAW_READ, type, 0, new byte[] {(byte) (off >> 8), (byte) off}, true);
                if (d.length == 0 || off + d.length > total) {
                    throw badResponse("OBJ_RAW_READ");
                }
                System.arraycopy(d, 0, raw, off, d.length);
                off += d.length;
            }
            return new ObjectBackup(type, len, tag8, raw);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Ghi lại bản mã sao lưu lên thẻ (OBJ_RAW_BEGIN/WRITE×n/COMMIT): thẻ giải mã toàn bộ khối bằng DEK hiện có và kiểm tag GCM
     * (ảnh: kiểm cả SHA-256) — chỉ nhận khi DEK của thẻ khớp DEK đã tạo bản mã. Cần PIN đã xác thực (cho phép khi còn PIN mặc định).
     * Bản mã sai/DEK khác: CARD_ERROR, đối tượng cũ cùng loại bị bỏ.
     */
    public void writeObjectRaw(ObjectBackup b) {
        if (b == null) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Thiếu bản sao lưu.");
        }
        lock.lock();
        try {
            if (b.type() == Apdu.OBJ_PHOTO) {
                PhotoCardInfo before = photoInfoLocked();
                if (!before.canStore(b.len())) {
                    throw new AppException(ErrorCode.CARD_ERROR, "Thẻ không đủ bộ nhớ để khôi phục ảnh: còn trống "
                            + before.freeMemory() + " byte; thiếu " + before.shortfall(b.len()) + " byte.");
                }
            }
            byte[] begin = new byte[2 + Apdu.PHOTO_TAG_LEN];
            begin[0] = (byte) (b.len() >> 8);
            begin[1] = (byte) b.len();
            System.arraycopy(b.tag8(), 0, begin, 2, Apdu.PHOTO_TAG_LEN);
            exec(Apdu.INS_OBJ_RAW_BEGIN, b.type(), begin, false);
            byte[] raw = b.raw();
            for (int off = 0; off < raw.length; off += Apdu.OBJ_RAW_WRITE_CHUNK) {
                int n = Math.min(Apdu.OBJ_RAW_WRITE_CHUNK, raw.length - off);
                byte[] data = new byte[2 + n];
                data[0] = (byte) (off >> 8);
                data[1] = (byte) off;
                System.arraycopy(raw, off, data, 2, n);
                exec(Apdu.INS_OBJ_RAW_WRITE, b.type(), data, false);
            }
            exec(Apdu.INS_OBJ_RAW_COMMIT, b.type(), null, false);
            observer.onActivity();
        } finally {
            lock.unlock();
        }
    }

    /** 8 byte đầu của SHA-256(ảnh) — cùng quy ước với applet. */
    static byte[] photoTag(byte[] jpeg) {
        try {
            return Arrays.copyOf(java.security.MessageDigest.getInstance("SHA-256").digest(jpeg), Apdu.PHOTO_TAG_LEN);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static int u16(byte[] d, int off) { return ((d[off] & 0xFF) << 8) | (d[off + 1] & 0xFF); }

    // ------------------------------------------------------------------ nội bộ

    private void refreshInfoQuietly() {
        try {
            getCardInfo();
        } catch (AppException ignored) {
            // lệnh chính đã thành công; việc làm mới thông tin chỉ phục vụ trạng thái UI
        }
    }

    private static byte[] pinField(char[] pin) {
        if (pin == null || pin.length < Apdu.PIN_MIN_LEN || pin.length > Apdu.PIN_MAX_LEN) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "PIN phải gồm 6–8 chữ số.");
        }
        byte[] f = new byte[1 + pin.length];
        f[0] = (byte) pin.length;
        for (int i = 0; i < pin.length; i++) {
            if (pin[i] < '0' || pin[i] > '9') {
                Arrays.fill(f, (byte) 0);
                throw new AppException(ErrorCode.VALIDATION_ERROR, "PIN phải gồm 6–8 chữ số.");
            }
            f[1 + i] = (byte) pin[i];
        }
        return f;
    }

    private static void checkPuk(byte[] puk) {
        if (puk == null || !Apdu.isPukFormat(puk, 0, puk.length)) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "PUK phải gồm " + Apdu.PUK_MIN_LEN + "–" + Apdu.PUK_MAX_LEN + " chữ số.");
        }
    }

    private void ensureSelected() {
        if (selectedEpoch != transport.sessionEpoch()) {
            boolean hadSession = selectedEpoch != Long.MIN_VALUE;
            doSelect();
            if (hadSession) {
                observer.onSessionLost(); // thẻ đã reset/rút-cắm: PIN session không còn
            }
        }
    }

    private void doSelect() {
        byte[] resp = transmit(Apdu.selectCommand(), "SELECT", false);
        int sw = Apdu.sw(resp);
        if (sw == Apdu.SW_OK) {
            selectedEpoch = transport.sessionEpoch();
            return;
        }
        selectedEpoch = Long.MIN_VALUE;
        if (sw == Apdu.SW_NOT_FOUND || sw == 0x6A81 || sw == 0x6999 || sw == Apdu.SW_INS_NOT_SUPPORTED
                || sw == Apdu.SW_CLA_NOT_SUPPORTED || sw == 0x6A86) {
            throw new CardApduException(sw, ErrorCode.APPLET_NOT_SUPPORTED,
                    ErrorCode.APPLET_NOT_SUPPORTED.defaultMessage(), -1);
        }
        throw new CardApduException(sw, ErrorCode.CARD_ERROR,
                "Thẻ không chọn được applet (SW=" + Apdu.swHex(sw) + ").", -1);
    }

    /** Gửi lệnh applet (đã SELECT), trả data nếu SW=9000, ngược lại ném lỗi đã ánh xạ. */
    private byte[] exec(int ins, int p1, byte[] data, boolean expectResponse) {
        return exec(ins, p1, 0, data, expectResponse);
    }

    private byte[] exec(int ins, int p1, int p2, byte[] data, boolean expectResponse) {
        ensureSelected();
        byte[] apdu = Apdu.command(ins, p1, p2, data, expectResponse);
        byte[] resp;
        try {
            resp = transmit(apdu, insName(ins), isSensitive(ins));
        } finally {
            Arrays.fill(apdu, (byte) 0);
        }
        int sw = Apdu.sw(resp);
        if (sw == Apdu.SW_OK) {
            return Apdu.data(resp);
        }
        throw mapError(sw, ins);
    }

    private byte[] transmit(byte[] apdu, String name, boolean sensitive) {
        Consumer<String> t = trace;
        if (t != null) {
            t.accept("→ " + name + " " + describeCommand(apdu, sensitive));
        }
        byte[] resp;
        try {
            resp = transport.transmit(apdu);
        } catch (AppException e) {
            if (t != null) {
                t.accept("✗ " + name + " " + e.code());
            }
            observer.onTransportFailure(e);
            throw e;
        }
        if (resp == null || resp.length < 2) {
            AppException e = new AppException(ErrorCode.CARD_ERROR, "Thẻ trả về phản hồi không hợp lệ.");
            observer.onTransportFailure(e);
            throw e;
        }
        if (t != null) {
            int sw = Apdu.sw(resp);
            t.accept("← " + name + " SW=" + Apdu.swHex(sw)
                    + (resp.length > 2 ? (sensitive ? " [" + (resp.length - 2) + " byte ẩn]" : " " + Apdu.hex(Apdu.data(resp))) : ""));
        }
        return resp;
    }

    private static String describeCommand(byte[] apdu, boolean sensitive) {
        if (!sensitive || apdu.length <= 5) {
            return Apdu.hex(apdu);
        }
        return Apdu.hex(Arrays.copyOf(apdu, 4)) + " [" + (apdu[4] & 0xFF) + " byte dữ liệu ẩn]";
    }

    private static boolean isSensitive(int ins) {
        return switch (ins) {
            case Apdu.INS_VERIFY_PIN, Apdu.INS_CHANGE_PIN, Apdu.INS_UNBLOCK_PIN, Apdu.INS_PERSONALIZE,
                 Apdu.INS_SET_CARD_STATE, Apdu.INS_SIGN_CHALLENGE, Apdu.INS_SIGN_TRANSACTION,
                 Apdu.INS_STAGE_WRITE, Apdu.INS_PERSONALIZE_RESTORE, Apdu.INS_EXPORT_ESCROW,   // khóa Recovery, mkT, W_DEK, bản mã khóa
                 Apdu.INS_PHOTO_WRITE, Apdu.INS_PHOTO_READ,
                 Apdu.INS_INFO_WRITE, Apdu.INS_INFO_READ,
                 Apdu.INS_OBJ_RAW_READ, Apdu.INS_OBJ_RAW_WRITE -> true;   // ảnh/thông tin: dữ liệu cá nhân + làm gọn trace
            default -> false;
        };
    }

    private static String insName(int ins) {
        return switch (ins) {
            case Apdu.INS_GET_CARD_INFO -> "GET_CARD_INFO";
            case Apdu.INS_GET_CARD_STATE -> "GET_CARD_STATE";
            case Apdu.INS_VERIFY_PIN -> "VERIFY_PIN";
            case Apdu.INS_CHANGE_PIN -> "CHANGE_PIN";
            case Apdu.INS_UNBLOCK_PIN -> "UNBLOCK_PIN";
            case Apdu.INS_GET_PUBLIC_KEY -> "GET_PUBLIC_KEY";
            case Apdu.INS_GET_KEY_INFO -> "GET_KEY_INFO";
            case Apdu.INS_SIGN_CHALLENGE -> "SIGN_CHALLENGE";
            case Apdu.INS_SIGN_TRANSACTION -> "SIGN_TRANSACTION";
            case Apdu.INS_RESET_SESSION -> "RESET_SESSION";
            case Apdu.INS_PERSONALIZE -> "PERSONALIZE";
            case Apdu.INS_SET_CARD_STATE -> "SET_CARD_STATE";
            case Apdu.INS_GET_PHOTO_INFO -> "GET_PHOTO_INFO";
            case Apdu.INS_PHOTO_BEGIN -> "PHOTO_BEGIN";
            case Apdu.INS_PHOTO_WRITE -> "PHOTO_WRITE";
            case Apdu.INS_PHOTO_COMMIT -> "PHOTO_COMMIT";
            case Apdu.INS_PHOTO_READ -> "PHOTO_READ";
            case Apdu.INS_PHOTO_DELETE -> "PHOTO_DELETE";
            case Apdu.INS_INFO_WRITE -> "INFO_WRITE";
            case Apdu.INS_INFO_COMMIT -> "INFO_COMMIT";
            case Apdu.INS_INFO_READ -> "INFO_READ";
            case Apdu.INS_INFO_STATUS -> "INFO_STATUS";
            case Apdu.INS_INFO_DELETE -> "INFO_DELETE";
            case Apdu.INS_STAGE_WRITE -> "STAGE_WRITE";
            case Apdu.INS_EXPORT_ESCROW -> "EXPORT_ESCROW";
            case Apdu.INS_RESTORE_BEGIN -> "RESTORE_BEGIN";
            case Apdu.INS_GET_TRANSPORT_KEY -> "GET_TRANSPORT_KEY";
            case Apdu.INS_PERSONALIZE_RESTORE -> "PERSONALIZE_RESTORE";
            case Apdu.INS_OBJ_RAW_READ -> "OBJ_RAW_READ";
            case Apdu.INS_OBJ_RAW_BEGIN -> "OBJ_RAW_BEGIN";
            case Apdu.INS_OBJ_RAW_WRITE -> "OBJ_RAW_WRITE";
            case Apdu.INS_OBJ_RAW_COMMIT -> "OBJ_RAW_COMMIT";
            default -> String.format("INS_%02X", ins);
        };
    }

    private static AppException badResponse(String cmd) {
        return new AppException(ErrorCode.CARD_ERROR, "Thẻ trả về dữ liệu không đúng định dạng cho lệnh " + cmd + ".");
    }

    /** Ánh xạ SW lỗi -> AppException (mục 7.4). */
    private AppException mapError(int sw, int ins) {
        if (sw == Apdu.SW_CONDITIONS_NOT_SATISFIED
                && (ins == Apdu.INS_PHOTO_READ || ins == Apdu.INS_INFO_READ || ins == Apdu.INS_SIGN_TRANSACTION)) {
            AppException pc = pinChangeRequired(sw, ins);
            if (pc != null) {
                return pc;
            }
        }
        if (ins >= Apdu.INS_OBJ_RAW_READ && ins <= Apdu.INS_OBJ_RAW_COMMIT) {
            AppException re = mapRawError(sw);
            if (re != null) {
                return re;
            }
        }
        if (ins >= Apdu.INS_GET_PHOTO_INFO && ins <= Apdu.INS_PHOTO_DELETE) {
            AppException pe = mapPhotoError(sw, ins);
            if (pe != null) {
                return pe;
            }
        }
        if (ins >= Apdu.INS_INFO_WRITE && ins <= Apdu.INS_INFO_DELETE) {
            AppException ie = mapInfoError(sw);
            if (ie != null) {
                return ie;
            }
        }
        boolean puk = ins == Apdu.INS_UNBLOCK_PIN || ins == Apdu.INS_SET_CARD_STATE;
        String what = puk ? "PUK" : "PIN";
        if ((sw & 0xFFF0) == Apdu.SW_VERIFY_FAILED_BASE) {
            int left = sw & 0x0F;
            if (left == 0) {
                return new CardApduException(sw, ErrorCode.PIN_BLOCKED,
                        what + " đã bị khóa do nhập sai quá số lần cho phép."
                                + (puk ? " Cần thay thẻ hoặc xử lý qua quản trị." : " Cần dùng PUK để mở khóa."), 0);
            }
            return new CardApduException(sw, ErrorCode.PIN_INVALID, what + " không đúng. Còn " + left + " lần thử.", left);
        }
        return switch (sw) {
            case Apdu.SW_AUTH_BLOCKED -> new CardApduException(sw, ErrorCode.PIN_BLOCKED,
                    what + " đã bị khóa. " + (puk ? "Cần thay thẻ hoặc xử lý qua quản trị." : "Cần dùng PUK để mở khóa hoặc thay thẻ."), 0);
            case Apdu.SW_SECURITY_NOT_SATISFIED -> new CardApduException(sw, ErrorCode.INVALID_STATE,
                    "Chưa xác thực PIN. Hãy nhập PIN trước khi thực hiện thao tác này.", -1);
            case Apdu.SW_CONDITIONS_NOT_SATISFIED -> conditionsNotSatisfied(sw, ins);
            case Apdu.SW_WRONG_LENGTH -> new CardApduException(sw, ErrorCode.VALIDATION_ERROR,
                    "Độ dài dữ liệu gửi tới thẻ không hợp lệ.", -1);
            case Apdu.SW_WRONG_DATA -> new CardApduException(sw, ErrorCode.VALIDATION_ERROR,
                    "Dữ liệu gửi tới thẻ không hợp lệ (kiểm tra định dạng PIN/PUK, khóa, số vòng dẫn xuất).", -1);
            case Apdu.SW_NOT_FOUND -> (ins == Apdu.INS_GET_PUBLIC_KEY || ins == Apdu.INS_GET_KEY_INFO)
                    ? new CardApduException(sw, ErrorCode.NOT_FOUND, "Thẻ chưa có khóa (chưa được cá thể hóa).", -1)
                    : new CardApduException(sw, ErrorCode.APPLET_NOT_SUPPORTED, ErrorCode.APPLET_NOT_SUPPORTED.defaultMessage(), -1);
            case Apdu.SW_INS_NOT_SUPPORTED, Apdu.SW_CLA_NOT_SUPPORTED -> new CardApduException(sw,
                    ErrorCode.APPLET_NOT_SUPPORTED, ErrorCode.APPLET_NOT_SUPPORTED.defaultMessage(), -1);
            default -> new CardApduException(sw, ErrorCode.CARD_ERROR,
                    "Thẻ trả về lỗi (SW=" + Apdu.swHex(sw) + ").", -1);
        };
    }

    /** Lỗi riêng của nhóm lệnh ảnh (0x70–0x75); null = dùng cách ánh xạ chung. */
    private AppException mapPhotoError(int sw, int ins) {
        return switch (sw) {
            case Apdu.SW_FILE_FULL -> new CardApduException(sw, ErrorCode.CARD_ERROR,
                    "Thẻ không đủ bộ nhớ bền để lưu ảnh. Hãy xóa ảnh cũ hoặc dùng ảnh nhỏ hơn.", -1);
            case Apdu.SW_NOT_FOUND -> new CardApduException(sw, ErrorCode.NOT_FOUND, "Thẻ chưa có ảnh.", -1);
            case Apdu.SW_INS_NOT_SUPPORTED -> new CardApduException(sw, ErrorCode.APPLET_NOT_SUPPORTED,
                    "Applet trên thẻ là bản cũ, chưa hỗ trợ ảnh chân dung. Hãy nạp lại applet (CAP) phiên bản mới.", -1);
            case Apdu.SW_WRONG_DATA -> new CardApduException(sw, ErrorCode.CARD_ERROR,
                    "Thẻ từ chối dữ liệu ảnh (sai thứ tự, sai độ dài hoặc sai mã kiểm tra). Hãy ghi lại ảnh.", -1);
            case Apdu.SW_CONDITIONS_NOT_SATISFIED -> new CardApduException(sw, ErrorCode.INVALID_STATE,
                    "Thẻ chưa sẵn sàng nhận ảnh (thẻ chưa phát hành, bị khóa hoặc không có phiên ghi ảnh đang mở).", -1);
            default -> null;
        };
    }

    /** Lỗi riêng của nhóm lệnh thông tin cư dân (0x80–0x85); null = dùng cách ánh xạ chung. */
    private AppException mapInfoError(int sw) {
        return switch (sw) {
            case Apdu.SW_NOT_FOUND -> new CardApduException(sw, ErrorCode.NOT_FOUND, "Thẻ chưa có thông tin cư dân.", -1);
            case Apdu.SW_INS_NOT_SUPPORTED -> new CardApduException(sw, ErrorCode.APPLET_NOT_SUPPORTED,
                    "Applet trên thẻ là bản cũ, chưa hỗ trợ thông tin cư dân mã hóa. Hãy nạp lại applet (CAP) phiên bản mới.", -1);
            case Apdu.SW_WRONG_DATA -> new CardApduException(sw, ErrorCode.CARD_ERROR,
                    "Thẻ từ chối dữ liệu thông tin (sai thứ tự hoặc sai độ dài). Hãy ghi lại.", -1);
            case Apdu.SW_CONDITIONS_NOT_SATISFIED -> new CardApduException(sw, ErrorCode.INVALID_STATE,
                    "Thẻ chưa sẵn sàng (thẻ chưa phát hành/bị khóa) hoặc dữ liệu chưa ghi đủ.", -1);
            default -> null;
        };
    }

    /** Lỗi riêng của nhóm sao lưu/khôi phục bản mã (0x90–0x93); null = dùng cách ánh xạ chung. */
    private AppException mapRawError(int sw) {
        return switch (sw) {
            case Apdu.SW_NOT_FOUND -> new CardApduException(sw, ErrorCode.NOT_FOUND, "Thẻ chưa có đối tượng dữ liệu này.", -1);
            case Apdu.SW_FILE_FULL -> new CardApduException(sw, ErrorCode.CARD_ERROR,
                    "Thẻ không đủ bộ nhớ bền để khôi phục dữ liệu.", -1);
            case Apdu.SW_WRONG_DATA -> new CardApduException(sw, ErrorCode.CARD_ERROR,
                    "Thẻ từ chối bản mã sao lưu (sai thứ tự/độ dài, hoặc không giải mã được bằng khóa dữ liệu của thẻ này).", -1);
            case Apdu.SW_CONDITIONS_NOT_SATISFIED -> new CardApduException(sw, ErrorCode.INVALID_STATE,
                    "Thẻ chưa sẵn sàng nhận bản sao lưu (chưa phát hành, bị khóa hoặc chưa ghi đủ dữ liệu).", -1);
            default -> null;
        };
    }

    /**
     * 6985 khi đọc dữ liệu / ký giao dịch: nếu nguyên nhân là cư dân chưa đổi PIN mặc định thì ánh xạ PIN_CHANGE_REQUIRED
     * (đọc: thẻ INITIALIZED/ACTIVE; ký: thẻ ACTIVE). null nếu nguyên nhân khác.
     */
    private AppException pinChangeRequired(int sw, int ins) {
        int[] sf = peekStateFlags();
        if (sf == null) {
            return null;
        }
        boolean stateOk = ins == Apdu.INS_SIGN_TRANSACTION
                ? sf[0] == Apdu.STATE_ACTIVE
                : sf[0] == Apdu.STATE_INITIALIZED || sf[0] == Apdu.STATE_ACTIVE;
        if (stateOk && (sf[1] & Apdu.FLAG_PIN_MUST_CHANGE) != 0) {
            return new CardApduException(sw, ErrorCode.PIN_CHANGE_REQUIRED, ErrorCode.PIN_CHANGE_REQUIRED.defaultMessage(), -1);
        }
        return null;
    }

    private AppException conditionsNotSatisfied(int sw, int ins) {
        switch (ins) {
            case Apdu.INS_VERIFY_PIN, Apdu.INS_CHANGE_PIN, Apdu.INS_UNBLOCK_PIN,
                 Apdu.INS_SIGN_CHALLENGE, Apdu.INS_SIGN_TRANSACTION -> {
                int st = peekState();
                if (st == Apdu.STATE_BLOCKED) {
                    return new CardApduException(sw, ErrorCode.CARD_BLOCKED, ErrorCode.CARD_BLOCKED.defaultMessage(), -1);
                }
                if (ins == Apdu.INS_SIGN_CHALLENGE || ins == Apdu.INS_SIGN_TRANSACTION) {
                    return new CardApduException(sw, ErrorCode.INVALID_STATE,
                            "Thẻ chưa ở trạng thái ACTIVE nên không thể ký. Hãy kích hoạt thẻ trước.", -1);
                }
                return new CardApduException(sw, ErrorCode.INVALID_STATE,
                        "Thẻ chưa được phát hành (chưa cá thể hóa) nên chưa có PIN.", -1);
            }
            case Apdu.INS_PERSONALIZE, Apdu.INS_RESTORE_BEGIN -> {
                return new CardApduException(sw, ErrorCode.INVALID_STATE,
                        "Thẻ đã được cá thể hóa trước đó, không thể cá thể hóa lại.", -1);
            }
            case Apdu.INS_PERSONALIZE_RESTORE, Apdu.INS_GET_TRANSPORT_KEY -> {
                return new CardApduException(sw, ErrorCode.INVALID_STATE,
                        "Thẻ phải ở trạng thái BLANK và đã bắt đầu khôi phục (RESTORE_BEGIN) để nhận khóa.", -1);
            }
            case Apdu.INS_EXPORT_ESCROW -> {
                return new CardApduException(sw, ErrorCode.INVALID_STATE, "Thẻ chưa được cá thể hóa nên chưa có bản mã khóa.", -1);
            }
            case Apdu.INS_SET_CARD_STATE -> {
                return new CardApduException(sw, ErrorCode.INVALID_STATE,
                        "Không thể chuyển trạng thái thẻ theo yêu cầu từ trạng thái hiện tại.", -1);
            }
            default -> {
                return new CardApduException(sw, ErrorCode.INVALID_STATE, ErrorCode.INVALID_STATE.defaultMessage(), -1);
            }
        }
    }

    /** {state, flags} từ GET_CARD_INFO để làm rõ thông báo lỗi; null nếu không đọc được. Không ném. */
    private int[] peekStateFlags() {
        try {
            byte[] r = transmit(Apdu.command(Apdu.INS_GET_CARD_INFO, 0, 0, null, true), "GET_CARD_INFO", false);
            if (Apdu.sw(r) == Apdu.SW_OK && r.length == Apdu.CARD_INFO_LEN + 2) {
                return new int[] {r[18] & 0xFF, r[19] & 0xFF};
            }
        } catch (AppException ignored) {
            // chỉ để làm giàu thông báo
        }
        return null;
    }

    /** Đọc trạng thái thẻ để làm rõ thông báo lỗi; -1 nếu không đọc được. Không ném. */
    private int peekState() {
        try {
            byte[] r = transmit(Apdu.command(Apdu.INS_GET_CARD_STATE, 0, 0, null, true), "GET_CARD_STATE", false);
            if (Apdu.sw(r) == Apdu.SW_OK && r.length == 3) {
                return r[0] & 0xFF;
            }
        } catch (AppException ignored) {
            // chỉ để làm giàu thông báo; lỗi transport đã được báo cho observer
        }
        return -1;
    }
}
