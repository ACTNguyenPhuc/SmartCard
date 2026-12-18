package com.smartresident.error;

/**
 * Mã lỗi nghiệp vụ (đặc tả mục 11) + một số mã bổ sung. Thông báo mặc định là tiếng Việt, không chứa SQL/stack/bí mật (NFR-13).
 */
public enum ErrorCode {
    // --- Mục 11 ---
    DB_CONNECTION_ERROR("Không kết nối được cơ sở dữ liệu. Vui lòng kiểm tra cấu hình và thử lại."),
    READER_NOT_FOUND("Không tìm thấy đầu đọc thẻ. Hãy kiểm tra kết nối/driver và dò lại."),
    CARD_NOT_PRESENT("Chưa có thẻ trong đầu đọc. Vui lòng đặt thẻ vào đầu đọc."),
    APPLET_NOT_SUPPORTED("Thẻ không tương thích (không tìm thấy applet). Kiểm tra applet/phiên bản."),
    PIN_INVALID("PIN không đúng."),
    PIN_BLOCKED("PIN đã bị khóa. Cần quy trình mở khóa có thẩm quyền hoặc thay thẻ."),
    PIN_CHANGE_REQUIRED("Thẻ đang dùng PIN mặc định. Cư dân phải đổi PIN trước khi đọc dữ liệu hoặc ký giao dịch."),
    CARD_BLOCKED("Thẻ đang bị khóa. Không thể thực hiện nghiệp vụ."),
    CARD_REVOKED("Thẻ đã bị thu hồi. Mọi nghiệp vụ bị từ chối."),
    SIGNATURE_INVALID("Chữ ký số không hợp lệ."),
    CHALLENGE_EXPIRED("Challenge đã hết hạn. Hãy bắt đầu lại."),
    REPLAY_DETECTED("Phát hiện dùng lại challenge/chữ ký cũ. Yêu cầu bị từ chối."),
    INSUFFICIENT_BALANCE("Số dư ví không đủ."),
    DUPLICATE_REQUEST("Yêu cầu trùng lặp; trả về kết quả của lần xử lý trước."),
    TRANSACTION_FAILED("Giao dịch thất bại và đã được hoàn tác. Dữ liệu không bị thay đổi."),

    // --- Bổ sung ---
    AUTH_REQUIRED("Bạn chưa đăng nhập."),
    AUTH_FAILED("Tên đăng nhập hoặc mật khẩu không đúng."),
    ACCOUNT_LOCKED("Tài khoản đã bị khóa. Liên hệ quản trị viên."),
    ACCOUNT_DISABLED("Tài khoản đã bị vô hiệu hóa."),
    PERMISSION_DENIED("Bạn không có quyền thực hiện thao tác này."),
    VALIDATION_ERROR("Dữ liệu không hợp lệ."),
    NOT_FOUND("Không tìm thấy dữ liệu."),
    CONFLICT("Dữ liệu bị trùng hoặc xung đột với bản ghi hiện có."),
    INVALID_STATE("Trạng thái hiện tại không cho phép thao tác này."),
    CARD_ERROR("Lỗi giao tiếp với thẻ."),
    CARD_MISMATCH("Thẻ trong đầu đọc không khớp với dữ liệu hệ thống."),
    PASSWORD_CHANGE_REQUIRED("Bạn đang dùng mật khẩu tạm. Hãy đổi mật khẩu trước khi tiếp tục."),
    SEPARATION_OF_DUTIES("Vi phạm nguyên tắc phân tách trách nhiệm: người phê duyệt phải khác người yêu cầu."),
    RECOVERY_EXPIRED("Yêu cầu khôi phục đã hết hạn."),
    RECOVERY_KEYSTORE_ERROR("Không mở được kho khóa Recovery. Kiểm tra đường dẫn, mật khẩu và khóa tương ứng."),
    INTERNAL_ERROR("Đã xảy ra lỗi hệ thống. Vui lòng thử lại hoặc liên hệ quản trị (kèm mã tham chiếu).");

    private final String defaultMessage;
    ErrorCode(String m) { this.defaultMessage = m; }
    public String defaultMessage() { return defaultMessage; }
}
