package com.smartresident.card;

import java.util.UUID;

/**
 * Kết quả GET_CARD_INFO (24 byte). state: 0 BLANK, 1 INITIALIZED, 2 ACTIVE, 3 BLOCKED;
 * flags bit0 = PIN_MUST_CHANGE, bit1 = ESCROW_PRESENT (đã có W_recovery); kdfIter = số vòng PBKDF2 của KEK_PIN/KEK_PUK (0 khi BLANK).
 */
public record CardInfo(UUID cardId, int verMajor, int verMinor, int state, int flags, int pinTriesLeft, int pukTriesLeft,
                       int kdfIter) {

    /** Tương thích mã cũ (không có kdfIter). */
    public CardInfo(UUID cardId, int verMajor, int verMinor, int state, int flags, int pinTriesLeft, int pukTriesLeft) {
        this(cardId, verMajor, verMinor, state, flags, pinTriesLeft, pukTriesLeft, 0);
    }

    public boolean isBlank() { return state == Apdu.STATE_BLANK; }

    /** PIN mặc định (công khai) chưa được đổi: thẻ chặn đọc dữ liệu và ký giao dịch. */
    public boolean pinMustChange() { return (flags & Apdu.FLAG_PIN_MUST_CHANGE) != 0; }

    /** Thẻ đã có W_recovery (bản mã MK cho khóa Recovery của tổ chức). */
    public boolean escrowPresent() { return (flags & Apdu.FLAG_ESCROW_PRESENT) != 0; }

    /** Tên trạng thái: BLANK / INITIALIZED / ACTIVE / BLOCKED. */
    public String stateName() { return Apdu.stateName(state); }

    public String appletVersion() { return verMajor + "." + verMinor; }
}
