package com.smartresident.card;

/**
 * Thông tin ảnh/bộ nhớ trên thẻ (GET_PHOTO_INFO, 17 byte): cờ, độ dài ảnh, mã nhận dạng 8 byte (SHA-256 cắt),
 * {@code capacity} = số byte bản rõ chứa được trong vùng đang giữ (ảnh mới không lớn hơn thì không cần cấp phát thêm),
 * bộ nhớ bền còn trống (tối đa 32767 — giá trị 32767 nghĩa là "≥ 32767") và trần ảnh.
 * Ảnh lưu dạng {@code prefix[8] || (bản mã 192 B || tag 16 B)*}, xem {@link Apdu#objectStorageSize(int)}.
 */
public record PhotoCardInfo(boolean hasPhoto, boolean incomplete, int length, byte[] tag, int capacity, int freeMemory, int maxPhoto) {

    /**
     * Ghi được ảnh {@code len} byte không? Vừa trong vùng đã cấp phát thì không tốn thêm; ngược lại cần cấp mới
     * {@link Apdu#objectStorageSize(int)} byte + {@link Apdu#PHOTO_RESERVE} dự phòng cho các thao tác khác của applet.
     */
    public boolean canStore(int len) {
        if (len < 1 || len > maxPhoto) return false;
        return len <= capacity || freeMemory >= Apdu.objectStorageSize(len) + Apdu.PHOTO_RESERVE;
    }

    /** Số byte còn thiếu để ghi ảnh {@code len} byte (0 nếu đủ). */
    public int shortfall(int len) {
        if (len <= capacity) return 0;
        return Math.max(0, Apdu.objectStorageSize(len) + Apdu.PHOTO_RESERVE - freeMemory);
    }
}
