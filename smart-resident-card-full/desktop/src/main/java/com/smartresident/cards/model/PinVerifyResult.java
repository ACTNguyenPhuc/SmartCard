package com.smartresident.cards.model;

import java.util.UUID;

/** Kết quả verify PIN đúng: số lượt thử còn lại trên chip (thường = 3, không giảm khi đúng). */
public record PinVerifyResult(UUID cardId, String cardNumber, int retriesLeft) {}
