package com.smartresident.cards.model;

import java.util.UUID;

/**
 * Kết quả verify PIN đúng: số lượt thử còn lại trên chip (thường = 3, không giảm khi đúng).
 * {@code pinChangeRequired}: thẻ vẫn dùng PIN mặc định (cờ PIN_MUST_CHANGE) - chip sẽ chặn đọc dữ liệu/ký giao dịch cho tới khi cư dân đổi PIN.
 */
public record PinVerifyResult(UUID cardId, String cardNumber, int retriesLeft, boolean pinChangeRequired) {

    public PinVerifyResult(UUID cardId, String cardNumber, int retriesLeft) {
        this(cardId, cardNumber, retriesLeft, false);
    }
}
