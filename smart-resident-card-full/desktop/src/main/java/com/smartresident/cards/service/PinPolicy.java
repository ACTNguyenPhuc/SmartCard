package com.smartresident.cards.service;

import com.smartresident.admin.ConfigService;
import com.smartresident.card.Apdu;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;

import java.security.SecureRandom;
import java.util.Arrays;

/**
 * Chính sách PIN/PUK (đặc tả 6.5, docs/KEY_MANAGEMENT.md §3).
 * <ul>
 *   <li>PIN do cư dân CHỌN: 6–8 chữ số, không phải dãy lặp (111111) hoặc liên tiếp tăng/giảm (123456, 654321), và không được trùng
 *       PIN mặc định ({@link #validateNewPin}).</li>
 *   <li>PIN MẶC ĐỊNH (cấp cùng thẻ): hằng số công khai cấu hình ở {@code card.default_pin} (mặc định "123456"), được MIỄN quy tắc
 *       dãy dễ đoán vì không phải PIN do người dùng chọn; thẻ chặn đọc dữ liệu/ký giao dịch cho tới khi cư dân đổi PIN.</li>
 *   <li>PUK: 8–16 chữ số (cấu hình {@code card.puk_min_len}/{@code card.puk_max_len}, bị chặn trong khoảng applet cho phép);
 *       PUK do hệ thống sinh dài {@link #ISSUE_PUK_LEN} chữ số.</li>
 * </ul>
 */
public final class PinPolicy {
    private PinPolicy() {}

    public static final int MIN = 6;
    public static final int MAX = 8;

    /** Độ dài PUK hệ thống sinh khi cấp thẻ (SecureRandom). */
    public static final int ISSUE_PUK_LEN = 12;
    public static final int PUK_MIN = Apdu.PUK_MIN_LEN;
    public static final int PUK_MAX = Apdu.PUK_MAX_LEN;

    /** Giá trị dùng khi app_setting {@code card.default_pin} thiếu hoặc sai định dạng. */
    public static final String DEFAULT_PIN_FALLBACK = "123456";

    private static final SecureRandom RNG = new SecureRandom();

    // ------------------------------------------------------------------ PIN mặc định

    /** PIN mặc định hiện hành (bản sao mới mỗi lần gọi; người gọi tự xóa). Đọc {@code card.default_pin}, thiếu/sai -> "123456". */
    public static char[] defaultPin() {
        String v = null;
        try {
            v = new ConfigService().getString("card.default_pin", DEFAULT_PIN_FALLBACK);
        } catch (AppException ignored) {
            // chưa có DB: dùng giá trị mặc định cố định
        }
        if (v == null || !v.trim().matches("[0-9]{6,8}")) v = DEFAULT_PIN_FALLBACK;
        return v.trim().toCharArray();
    }

    /** {@code pin} có đúng PIN mặc định không (so sánh thời gian không đổi; không xóa {@code pin}). */
    public static boolean isDefaultPin(char[] pin) {
        if (pin == null) return false;
        char[] d = defaultPin();
        try {
            if (d.length != pin.length) return false;
            int diff = 0;
            for (int i = 0; i < d.length; i++) diff |= d[i] ^ pin[i];
            return diff == 0;
        } finally {
            Arrays.fill(d, '\0');
        }
    }

    // ------------------------------------------------------------------ PIN do người dùng chọn

    /** @throws AppException VALIDATION_ERROR nếu vi phạm (message không chứa PIN). Không kiểm tra PIN mặc định: dùng {@link #validateNewPin}. */
    public static void validate(char[] pin) {
        if (pin == null || pin.length < MIN || pin.length > MAX) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "PIN phải gồm 6–8 chữ số.");
        }
        for (char ch : pin) {
            if (ch < '0' || ch > '9') throw new AppException(ErrorCode.VALIDATION_ERROR, "PIN chỉ được gồm chữ số.");
        }
        if (weak(pin)) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "PIN quá dễ đoán: không dùng dãy số lặp hoặc liên tiếp.");
        }
    }

    /** PIN MỚI do cư dân/nhân viên chọn: {@link #validate} và KHÔNG được trùng PIN mặc định. */
    public static void validateNewPin(char[] pin) {
        validate(pin);
        if (isDefaultPin(pin)) {
            throw new AppException(ErrorCode.VALIDATION_ERROR,
                    "PIN mới không được trùng PIN mặc định của thẻ. Hãy chọn một PIN khác.");
        }
    }

    // ------------------------------------------------------------------ PUK

    /** Độ dài PUK tối thiểu theo cấu hình, giới hạn trong khoảng applet cho phép (8–16). */
    public static int pukMinLen() { return clampedPuk("card.puk_min_len", PUK_MIN); }

    /** Độ dài PUK tối đa theo cấu hình, giới hạn trong khoảng applet cho phép (8–16). */
    public static int pukMaxLen() { return Math.max(pukMinLen(), clampedPuk("card.puk_max_len", PUK_MAX)); }

    private static int clampedPuk(String key, int def) {
        int v = def;
        try {
            v = new ConfigService().getInt(key, def);
        } catch (AppException ignored) {
            // chưa có DB: dùng mặc định
        }
        return Math.max(PUK_MIN, Math.min(PUK_MAX, v));
    }

    /** PUK: 8–16 chữ số (theo cấu hình), không phải dãy lặp hoặc liên tiếp (cùng quy tắc "dễ đoán" như PIN). */
    public static void validatePuk(char[] puk) {
        int lo = pukMinLen(), hi = pukMaxLen();
        if (puk == null || puk.length < lo || puk.length > hi) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "PUK phải gồm " + lo + "–" + hi + " chữ số.");
        }
        for (char ch : puk) {
            if (ch < '0' || ch > '9') throw new AppException(ErrorCode.VALIDATION_ERROR, "PUK chỉ được gồm chữ số.");
        }
        if (weak(puk)) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "PUK quá dễ đoán: không dùng dãy số lặp hoặc liên tiếp.");
        }
    }

    /** Sinh PUK ngẫu nhiên {@link #ISSUE_PUK_LEN} chữ số (SecureRandom), loại các dãy dễ đoán. Người gọi tự xóa mảng. */
    public static char[] randomPuk() {
        int len = Math.max(pukMinLen(), Math.min(pukMaxLen(), ISSUE_PUK_LEN));
        while (true) {
            char[] p = new char[len];
            for (int i = 0; i < len; i++) p[i] = (char) ('0' + RNG.nextInt(10));
            if (!weak(p)) return p;
            Arrays.fill(p, '\0');
        }
    }

    /** Chuyển PUK chữ số sang byte ASCII cho APDU (không xóa {@code puk}). */
    public static byte[] pukBytes(char[] puk) {
        byte[] b = new byte[puk.length];
        for (int i = 0; i < puk.length; i++) b[i] = (byte) puk[i];
        return b;
    }

    private static boolean weak(char[] s) {
        boolean same = true, asc = true, desc = true;
        for (int i = 1; i < s.length; i++) {
            if (s[i] != s[0]) same = false;
            if (s[i] != s[i - 1] + 1) asc = false;
            if (s[i] != s[i - 1] - 1) desc = false;
        }
        return same || asc || desc;
    }
}
