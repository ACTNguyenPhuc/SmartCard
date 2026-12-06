package com.smartresident.error;

import java.util.UUID;

/**
 * Lỗi nghiệp vụ hiển thị được cho người dùng. KHÔNG đưa SQL, stack trace, đường dẫn hay bí mật vào message.
 * correlationId (không chứa thông tin cá nhân) để tra log; UI hiển thị kèm thông báo.
 */
public class AppException extends RuntimeException {
    private final ErrorCode code;
    private final String correlationId;
    /** Số lần thử PIN còn lại nếu ErrorCode.PIN_INVALID, ngược lại -1. */
    private final int retriesLeft;

    public AppException(ErrorCode code) { this(code, code.defaultMessage(), null, -1); }
    public AppException(ErrorCode code, String message) { this(code, message, null, -1); }
    public AppException(ErrorCode code, String message, Throwable cause) { this(code, message, cause, -1); }
    public AppException(ErrorCode code, String message, Throwable cause, int retriesLeft) {
        super(message, cause);
        this.code = code;
        this.retriesLeft = retriesLeft;
        this.correlationId = newCorrelationId();
    }

    public static AppException pinInvalid(int retriesLeft) {
        return new AppException(ErrorCode.PIN_INVALID,
                "PIN không đúng. Còn " + retriesLeft + " lần thử.", null, retriesLeft);
    }

    public static String newCorrelationId() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    public ErrorCode code() { return code; }
    public String correlationId() { return correlationId; }
    public int retriesLeft() { return retriesLeft; }

    /** Thông báo cho người dùng: message + mã tham chiếu. */
    public String userMessage() { return getMessage() + " (Mã tham chiếu: " + correlationId + ")"; }
}
