package com.smartresident.card;

import java.util.Arrays;

/**
 * Bản sao bản mã nguyên văn của một đối tượng dữ liệu trên thẻ (OBJ_RAW_READ): {@code type} 1 = thông tin cư dân, 2 = ảnh;
 * {@code len} = độ dài bản rõ; {@code tag8} = 8 byte đầu SHA-256 của bản rõ (thông tin cư dân luôn 00×8; dùng trong AAD);
 * {@code raw} = vùng lưu {@code prefix[8] ‖ (ct_i ‖ tag_i)*} dài {@link Apdu#objectStorageSize(int)}.
 * Chỉ giải mã được bằng DEK nên backend lưu được mà không đọc được nội dung.
 */
public record ObjectBackup(int type, int len, byte[] tag8, byte[] raw) {

    public ObjectBackup {
        if ((type != Apdu.OBJ_INFO && type != Apdu.OBJ_PHOTO) || len < 1 || tag8 == null || tag8.length != Apdu.PHOTO_TAG_LEN
                || raw == null || raw.length != Apdu.objectStorageSize(len)) {
            throw new IllegalArgumentException("ObjectBackup không hợp lệ (type/len/tag8/raw không khớp).");
        }
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof ObjectBackup b && type == b.type && len == b.len && Arrays.equals(tag8, b.tag8) && Arrays.equals(raw, b.raw);
    }

    @Override
    public int hashCode() { return 31 * (31 * type + len) + Arrays.hashCode(raw); }

    @Override
    public String toString() { return "ObjectBackup[type=" + type + ", len=" + len + ", raw=" + raw.length + "B]"; }
}
