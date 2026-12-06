package com.smartresident.card;

/** Trạng thái giao diện khi làm việc với thẻ (đặc tả 8.3). */
public enum CardState {
    NO_READER("Không tìm thấy đầu đọc"),
    NO_CARD("Chưa có thẻ"),
    CARD_DETECTED("Phát hiện thẻ"),
    APPLET_SELECTED("Applet sẵn sàng"),
    PIN_VERIFIED("PIN đã xác thực"),
    CARD_BLOCKED("Thẻ/PIN bị khóa"),
    CARD_REVOKED("Thẻ bị thu hồi"),
    ERROR("Lỗi reader/APDU");

    private final String label;
    CardState(String label) { this.label = label; }
    public String label() { return label; }
}
