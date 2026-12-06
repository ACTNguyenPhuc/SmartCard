package com.smartresident.cards.model;

/** 10 bước wizard cấp phát thẻ (FR-06, Figma). {@link #DONE} là trạng thái sau bước 10. */
public enum IssueStep {
    SELECT_RESIDENT(1, "Chọn cư dân"),
    CONNECT_CARD(2, "Kết nối thẻ trống"),
    CONFIRM_APPLET(3, "Xác nhận applet/AID"),
    CREATE_RECORD(4, "Khởi tạo card_id / card_number"),
    INITIAL_PIN(5, "PIN ban đầu"),
    GENERATE_KEY(6, "Sinh cặp khóa trên thẻ"),
    REGISTER_KEY(7, "Đăng ký public key"),
    CHANGE_PIN(8, "Đổi PIN lần đầu"),
    CHALLENGE(9, "Challenge xác minh"),
    ACTIVATE(10, "Kích hoạt thẻ"),
    DONE(11, "Hoàn tất");

    private final int number;
    private final String label;
    IssueStep(int number, String label) { this.number = number; this.label = label; }

    public int number() { return number; }
    public String label() { return label; }
}
