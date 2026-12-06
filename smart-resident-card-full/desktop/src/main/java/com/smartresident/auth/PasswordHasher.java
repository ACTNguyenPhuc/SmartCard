package com.smartresident.auth;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import org.mindrot.jbcrypt.BCrypt;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Băm mật khẩu bằng bcrypt (jBCrypt). Không bao giờ log mật khẩu. */
public final class PasswordHasher {
    private PasswordHasher() {}

    /** Cost 10 (khớp seed); trong khoảng chấp nhận 10–12. */
    public static final int COST = 10;
    public static final int MIN_LENGTH = 8;
    /** bcrypt chỉ dùng 72 byte đầu: từ chối dài hơn để tránh bị cắt âm thầm. */
    public static final int MAX_BYTES = 72;

    private static final String DUMMY_HASH = BCrypt.hashpw("dummy-password-for-timing", BCrypt.gensalt(COST));

    /** Ném VALIDATION_ERROR nếu mật khẩu không đạt chính sách (tối thiểu 8 ký tự, không chỉ toàn khoảng trắng). */
    public static void checkPolicy(char[] password) {
        if (password == null || password.length < MIN_LENGTH) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Mật khẩu phải có tối thiểu " + MIN_LENGTH + " ký tự.");
        }
        boolean allBlank = true;
        for (char ch : password) if (!Character.isWhitespace(ch)) { allBlank = false; break; }
        if (allBlank) throw new AppException(ErrorCode.VALIDATION_ERROR, "Mật khẩu không được chỉ gồm khoảng trắng.");
        if (new String(password).getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Mật khẩu quá dài (tối đa " + MAX_BYTES + " byte).");
        }
    }

    public static boolean meetsPolicy(char[] password) {
        try { checkPolicy(password); return true; } catch (AppException e) { return false; }
    }

    /** Băm mật khẩu (đã kiểm chính sách). Không xóa mảng đầu vào: người gọi tự {@link Arrays#fill}. */
    public static String hash(char[] password) {
        checkPolicy(password);
        return BCrypt.hashpw(new String(password), BCrypt.gensalt(COST));
    }

    /** So khớp mật khẩu với hash bcrypt; hash sai định dạng -> false. Chấp nhận tiền tố $2b$/$2y$. */
    public static boolean verify(char[] password, String hash) {
        if (password == null || hash == null || hash.length() < 4) return false;
        String h = hash;
        if (h.startsWith("$2b$") || h.startsWith("$2y$")) h = "$2a$" + h.substring(4);
        try {
            return BCrypt.checkpw(new String(password), h);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** Tốn thời gian tương đương một lần verify (dùng khi user không tồn tại để tránh timing). Luôn trả false. */
    public static boolean dummyVerify(char[] password) {
        try { BCrypt.checkpw(password == null ? "" : new String(password), DUMMY_HASH); } catch (RuntimeException ignored) { /* nothing */ }
        return false;
    }
}
