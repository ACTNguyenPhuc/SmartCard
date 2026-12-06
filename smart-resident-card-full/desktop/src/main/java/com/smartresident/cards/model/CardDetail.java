package com.smartresident.cards.model;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Chi tiết thẻ cho panel UI-05. {@code publicKeyHex} dạng kỹ thuật "04 A3 9F …" (65 byte, cách nhau bằng dấu cách);
 * {@code publicKeyShort} chỉ vài byte đầu + "…" (hiển thị gọn); {@code fingerprint} hex hoa cách nhau bằng dấu cách.
 * Các trường khóa là null nếu thẻ chưa đăng ký khóa. {@code history} mới nhất trước.
 */
public record CardDetail(UUID cardId, String cardNumber, String status, UUID residentId, String residentCode,
                         String residentName, String apartmentCode, UUID keyId, String keyLabel, String keyStatus,
                         String algorithm, Integer keySizeBits, String appletVersion, LocalDateTime issuedAt,
                         LocalDateTime activatedAt, LocalDateTime blockedAt, LocalDateTime revokedAt,
                         String blockReason, String blockNote, String failureReason,
                         String publicKeyHex, String publicKeyShort, String fingerprint, List<LifecycleEvent> history) {
    public CardDetail {
        history = history == null ? List.of() : List.copyOf(history);
    }
}
