package com.smartresident.card;

import com.smartresident.error.AppException;

/**
 * Kênh APDU tới một thẻ (thật qua PC/SC hoặc thẻ ảo). Cài đặt phải thread-safe ở mức từng lệnh.
 * Không bao giờ được gọi từ EDT (có thể chặn I/O).
 */
public interface CardTransport extends AutoCloseable {

    /**
     * Gửi một command APDU, trả về response (data + SW1 SW2).
     * @throws AppException CARD_NOT_PRESENT (thẻ bị rút), READER_NOT_FOUND (mất đầu đọc), CARD_ERROR (lỗi/timeout khác)
     */
    byte[] transmit(byte[] apdu) throws AppException;

    /** Đầu đọc đang có thẻ? @throws AppException READER_NOT_FOUND nếu đầu đọc không còn/không truy cập được. */
    boolean isCardPresent() throws AppException;

    /**
     * Số phiên: thay đổi mỗi khi phiên với thẻ có thể đã mất (rút/cắm thẻ, reset, lỗi kênh) —
     * khi đó applet phải được SELECT lại và PIN session coi như đã hủy.
     */
    default long sessionEpoch() { return 0; }

    /** Tên đầu đọc. */
    String readerName();

    @Override
    void close();
}
