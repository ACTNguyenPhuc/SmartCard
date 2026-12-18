package com.smartresident.cards.model;

/**
 * 10 bước wizard cấp phát thẻ v2 (FR-06, Figma). {@link #DONE} là trạng thái sau bước 10.
 * Thứ tự cố định: PIN ban đầu là PIN MẶC ĐỊNH công khai (không sinh ngẫu nhiên, nhân viên không chọn) nên không còn các bước
 * "chọn PIN tùy chỉnh" và "đổi PIN lúc cấp" - cư dân đổi PIN ở lần đăng nhập đầu (tab Xác thực thẻ).
 */
public enum IssueStep {
    SELECT_RESIDENT(1, "Chọn cư dân"),
    CONNECT_CARD(2, "Kết nối thẻ trống"),
    CONFIRM_APPLET(3, "Xác nhận applet/AID, thẻ BLANK"),
    CREATE_RECORD(4, "Khởi tạo card_id / card_number"),
    PREPARE_SECRETS(5, "Chuẩn bị PIN mặc định và PUK"),
    GENERATE_KEY(6, "Sinh khóa trên thẻ + nạp khóa Recovery"),
    REGISTER_KEY(7, "Đăng ký public key và ký quỹ khóa"),
    VERIFY_KEY(8, "Xác minh sở hữu khóa (challenge RSA-PSS)"),
    WRITE_DATA(9, "Ghi thông tin, ảnh và sao lưu bản mã"),
    ACTIVATE(10, "Kích hoạt thẻ và tài khoản cư dân"),
    DONE(11, "Hoàn tất");

    private final int number;
    private final String label;
    IssueStep(int number, String label) { this.number = number; this.label = label; }

    public int number() { return number; }
    public String label() { return label; }
}
