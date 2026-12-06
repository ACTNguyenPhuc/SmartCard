package com.smartresident.cards.model;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;

/** Lý do khóa/thu hồi thẻ (resident_card.block_reason). */
public enum BlockReason {
    LOST("Mất thẻ"),
    STOLEN("Bị đánh cắp"),
    DAMAGED("Thẻ hỏng"),
    EXPIRED("Hết hạn"),
    OTHER("Lý do khác");

    private final String label;
    BlockReason(String label) { this.label = label; }
    public String label() { return label; }

    public static BlockReason parse(String s) {
        try {
            return valueOf(s == null ? "" : s.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Lý do không hợp lệ (LOST/STOLEN/DAMAGED/EXPIRED/OTHER).");
        }
    }
}
