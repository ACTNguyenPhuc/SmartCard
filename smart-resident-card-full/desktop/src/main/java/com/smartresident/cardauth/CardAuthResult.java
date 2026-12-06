package com.smartresident.cardauth;

import com.smartresident.crypto.Operation;

import java.time.Instant;
import java.util.UUID;

/**
 * Kết quả xác thực thẻ có thời hạn ngắn. Với {@link Operation#CARD_PRESENCE} đây KHÔNG phải xác thực chủ thẻ:
 * {@link #resultName()} = "CARD_PRESENCE_CHECK"; các operation khác = "CARD_AUTHENTICATED" (PIN + chữ ký số hợp lệ).
 */
public record CardAuthResult(UUID cardId, UUID residentId, String cardNumber, UUID keyId, Instant authenticatedAt,
                             Instant validUntil, Operation operation) {

    public static final String CARD_AUTHENTICATED = "CARD_AUTHENTICATED";
    public static final String CARD_PRESENCE_CHECK = "CARD_PRESENCE_CHECK";

    public String resultName() { return operation == Operation.CARD_PRESENCE ? CARD_PRESENCE_CHECK : CARD_AUTHENTICATED; }

    /** true nếu là xác thực chủ thẻ đầy đủ (PIN + chữ ký), không phải chỉ kiểm tra hiện diện. */
    public boolean holderAuthenticated() { return operation != Operation.CARD_PRESENCE; }

    public boolean isValidNow() { return Instant.now().isBefore(validUntil); }
}
