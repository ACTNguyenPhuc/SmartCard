package com.smartresident.cards.model;

import com.smartresident.card.CardResidentData;

import java.util.Arrays;

/**
 * Dữ liệu cư dân đọc (giải mã) từ thẻ của chính họ: {@code data} = thông tin cư dân; {@code photoJpeg} = ảnh JPEG 64x64 xám
 * (null nếu thẻ chưa có ảnh hoặc không đọc được ảnh). Chỉ có sau khi cư dân đổi PIN mặc định.
 */
public record ResidentCardInfo(CardResidentData data, byte[] photoJpeg) {

    public boolean hasPhoto() { return photoJpeg != null && photoJpeg.length > 0; }

    @Override
    public boolean equals(Object o) {
        return o instanceof ResidentCardInfo r && java.util.Objects.equals(data, r.data) && Arrays.equals(photoJpeg, r.photoJpeg);
    }

    @Override
    public int hashCode() { return 31 * java.util.Objects.hashCode(data) + Arrays.hashCode(photoJpeg); }
}
