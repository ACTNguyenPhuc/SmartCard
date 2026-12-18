package com.smartresident.card;

import java.util.Arrays;

/**
 * Bản mã khóa do thẻ xuất (EXPORT_ESCROW, không cần PIN) để backend lưu phục vụ khôi phục khi mất thẻ:
 * {@code wRecovery} = RSA-OAEP-SHA256(RecoveryPub, MK) (256 B); {@code wDek} = AES-GCM(MK, DEK) = iv[12]‖ct[32]‖tag[16] (60 B).
 * Cả hai chỉ là bản mã; MK/DEK không bao giờ rời thẻ ở dạng rõ.
 */
public record Escrow(byte[] wRecovery, byte[] wDek) {

    @Override
    public boolean equals(Object o) {
        return o instanceof Escrow e && Arrays.equals(wRecovery, e.wRecovery) && Arrays.equals(wDek, e.wDek);
    }

    @Override
    public int hashCode() { return 31 * Arrays.hashCode(wRecovery) + Arrays.hashCode(wDek); }

    @Override
    public String toString() { return "Escrow[wRecovery=" + wRecovery.length + "B, wDek=" + wDek.length + "B]"; }
}
