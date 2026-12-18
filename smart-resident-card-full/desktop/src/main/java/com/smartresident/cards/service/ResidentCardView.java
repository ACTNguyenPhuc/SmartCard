package com.smartresident.cards.service;

import com.smartresident.card.CardInfo;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Thẻ của cư dân đang đăng nhập (tab "Xác thực thẻ"). Phần DB luôn có; phần chip ({@code chip}) chỉ có khi thẻ đang nằm trong đầu đọc
 * LÀ thẻ của cư dân này ({@code chipMatches}). {@code pinChangeRequired} = DB chưa ghi nhận đổi PIN mặc định HOẶC chip còn cờ PIN_MUST_CHANGE.
 *
 * @param chip         thông tin chip trực tiếp (state, số lần thử PIN/PUK, kdfIter, cờ pinMustChange) khi chip của chính cư dân này nằm trong đầu đọc, ngược lại null
 * @param chipPresent  có thẻ nào đó nằm trong đầu đọc (kể cả thẻ của người khác)
 * @param chipMessage  thông báo tiếng Việt về tình trạng chip (không có thẻ, thẻ của người khác, lỗi đọc...); null nếu chip khớp
 */
public record ResidentCardView(UUID cardId, String cardNumber, String status, LocalDateTime issuedAt, LocalDateTime activatedAt,
                               LocalDateTime pinChangedAt, UUID keyId, String keyLabel, String keyAlgorithm,
                               String keyFingerprint, String keyStatus, String residentCode, String residentName,
                               boolean chipPresent, boolean chipMatches, CardInfo chip, boolean pinChangeRequired,
                               String chipMessage) {

    /** Thẻ còn dùng được (ACTIVE). */
    public boolean usable() { return "ACTIVE".equals(status); }
}
