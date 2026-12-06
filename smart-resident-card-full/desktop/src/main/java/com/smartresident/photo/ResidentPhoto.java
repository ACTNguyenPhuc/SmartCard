package com.smartresident.photo;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Ảnh chân dung của một cư dân (bảng resident_photo). {@code fullData} = ảnh đầy đủ; {@code cardData} = bản 64×64 xám JPEG
 * ghi lên thẻ. {@code syncedCardId} != null nghĩa là bản {@code cardData} hiện tại đã được ghi lên thẻ đó.
 * Chỉ {@code ResidentPhotoService#get} trả dữ liệu ảnh; {@link #meta()} dùng khi chỉ cần thông tin.
 */
public record ResidentPhoto(UUID residentId, byte[] fullData, String mimeType, int width, int height, int byteSize,
                            String sha256, byte[] cardData, String cardSha256, UUID syncedCardId,
                            LocalDateTime syncedAt, LocalDateTime updatedAt) {

    public boolean syncedToCard() { return syncedCardId != null; }

    /** Bản không kèm byte ảnh. */
    public Meta meta() {
        return new Meta(residentId, mimeType, width, height, byteSize, cardData == null ? 0 : cardData.length,
                cardSha256, syncedCardId, syncedAt, updatedAt);
    }

    /** Thông tin ảnh (không có dữ liệu ảnh). */
    public record Meta(UUID residentId, String mimeType, int width, int height, int byteSize, int cardBytes,
                       String cardSha256, UUID syncedCardId, LocalDateTime syncedAt, LocalDateTime updatedAt) {
        public boolean syncedToCard() { return syncedCardId != null; }
    }
}
