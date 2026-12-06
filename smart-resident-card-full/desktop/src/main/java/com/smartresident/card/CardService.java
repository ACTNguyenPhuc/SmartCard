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
 * PIN/PUK không bao giờ xuất hiện trong thông báo lỗi hay log; APDU trace (tùy chọn) che dữ liệu lệnh 20/21/22/40/41/60/61.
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
            if (d.length != 22) {
                throw badResponse("GET_CARD_INFO");
            }
            ByteBuffer b = ByteBuffer.wrap(d);
            long msb = b.getLong();
            long lsb = b.getLong();
            CardInfo info = new CardInfo(new UUID(msb, lsb), d[16] & 0xFF, d[17] & 0xFF, d[18] & 0xFF,
                    d[19] & 0xFF, d[20] & 0xFF, d[21] & 0xFF);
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

    /** CHANGE_PIN (cần đã verify PIN). Thành công: xóa cờ PIN_MUST_CHANGE trên thẻ. */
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

    /** UNBLOCK_PIN bằng PUK (8 chữ số ASCII). PUK sai: PIN_INVALID (thông báo "PUK ...") kèm retriesLeft. */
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

    /** GET_PUBLIC_KEY: điểm không nén 65 byte {@code 04||X||Y}. */
    public byte[] getPublicKey() {
        lock.lock();
        try {
            byte[] d = exec(Apdu.INS_GET_PUBLIC_KEY, 0, null, true);
            if (d.length != Apdu.PUBLIC_KEY_LEN || d[0] != 0x04) {
                throw badResponse("GET_PUBLIC_KEY");
            }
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

    /** SIGN_CHALLENGE (cần thẻ ACTIVE + PIN đã verify). Trả chữ ký DER. */
    public byte[] signChallenge(byte[] payload) { return sign(Apdu.INS_SIGN_CHALLENGE, payload); }

    /** SIGN_TRANSACTION (như SIGN_CHALLENGE). Trả chữ ký DER. */
    public byte[] signTransaction(byte[] payload) { return sign(Apdu.INS_SIGN_TRANSACTION, payload); }

    private byte[] sign(int ins, byte[] payload) {
        if (payload == null || payload.length < 1 || payload.length > Apdu.MAX_PAYLOAD) {
            throw new AppException(ErrorCode.VALIDATION_ERROR,
                    "Dữ liệu cần ký phải dài 1–" + Apdu.MAX_PAYLOAD + " byte.");
        }
        lock.lock();
        try {
            byte[] sig = exec(ins, 0, payload, true);
            if (sig.length < 8 || sig.length > 72 || sig[0] != 0x30) {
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

    /** PERSONALIZE thẻ BLANK: ghi card_id/key_id, PIN+PUK, thẻ tự sinh cặp khóa. Chỉ một lần. */
    public void personalize(UUID cardId, UUID keyId, char[] initialPin, byte[] puk) {
        if (cardId == null || keyId == null) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Thiếu card_id hoặc key_id.");
        }
        checkPuk(puk);
        byte[] pinField = pinField(initialPin);
        byte[] data = new byte[32 + pinField.length + puk.length];
        ByteBuffer b = ByteBuffer.wrap(data);
        b.putLong(cardId.getMostSignificantBits()).putLong(cardId.getLeastSignificantBits());
        b.putLong(keyId.getMostSignificantBits()).putLong(keyId.getLeastSignificantBits());
        b.put(pinField).put(puk);
        Arrays.fill(pinField, (byte) 0);
        lock.lock();
        try {
            exec(Apdu.INS_PERSONALIZE, 0, data, false);
        } finally {
            Arrays.fill(data, (byte) 0);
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
     * WRITE × n (mỗi lệnh ≤ {@value Apdu#PHOTO_CHUNK} byte, theo offset tuần tự), COMMIT (thẻ tự băm SHA-256 và so với mã nhận dạng).
     * Cần PIN đã xác thực. Kiểm tra bộ nhớ trống TRƯỚC khi ghi (lỗi rõ ràng, không đụng tới ảnh cũ trên thẻ).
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

    /** PHOTO_READ nhiều lần: đọc toàn bộ ảnh trên thẻ (không cần PIN). NOT_FOUND nếu thẻ chưa có ảnh. */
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
        if (puk == null || puk.length != Apdu.PUK_LEN || !Apdu.isDigits(puk, 0, puk.length)) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "PUK phải gồm đúng 8 chữ số.");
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
                 Apdu.INS_PHOTO_WRITE, Apdu.INS_PHOTO_READ -> true;   // ảnh: dữ liệu cá nhân + làm gọn trace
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
            default -> String.format("INS_%02X", ins);
        };
    }

    private static AppException badResponse(String cmd) {
        return new AppException(ErrorCode.CARD_ERROR, "Thẻ trả về dữ liệu không đúng định dạng cho lệnh " + cmd + ".");
    }

    /** Ánh xạ SW lỗi -> AppException (mục 7.4). */
    private AppException mapError(int sw, int ins) {
        if (ins >= Apdu.INS_GET_PHOTO_INFO && ins <= Apdu.INS_PHOTO_DELETE) {
            AppException pe = mapPhotoError(sw, ins);
            if (pe != null) {
                return pe;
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
                    "Dữ liệu gửi tới thẻ không hợp lệ (kiểm tra định dạng PIN/PUK).", -1);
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
            case Apdu.INS_PERSONALIZE -> {
                return new CardApduException(sw, ErrorCode.INVALID_STATE,
                        "Thẻ đã được cá thể hóa trước đó, không thể cá thể hóa lại.", -1);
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
