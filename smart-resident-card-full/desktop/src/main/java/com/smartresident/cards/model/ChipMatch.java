package com.smartresident.cards.model;

import com.smartresident.card.CardInfo;

import java.util.List;

/**
 * Kết quả đối chiếu chip–DB (FR-07). MATCH: card_id, key_id và fingerprint trên chip khớp hồ sơ; MISMATCH: có sai khác
 * ({@link #details()} liệt kê) => thao tác nhạy cảm phải bị chặn; NOT_READ: không đọc được chip (không có reader/thẻ...),
 * vẫn xem được dữ liệu DB. {@code chipInfo} null khi NOT_READ.
 */
public record ChipMatch(Status status, String message, List<String> details, CardInfo chipInfo) {

    public enum Status { MATCH, MISMATCH, NOT_READ }

    public ChipMatch {
        details = details == null ? List.of() : List.copyOf(details);
    }

    public boolean blocksSensitiveOperations() { return status == Status.MISMATCH; }

    /** Nhãn cho panel: "Khớp" / "Không khớp" / "Chưa đọc chip". */
    public String label() {
        return switch (status) { case MATCH -> "Khớp"; case MISMATCH -> "Không khớp"; case NOT_READ -> "Chưa đọc chip"; };
    }
}
