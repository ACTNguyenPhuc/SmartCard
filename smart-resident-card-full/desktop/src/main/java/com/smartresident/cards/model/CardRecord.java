package com.smartresident.cards.model;

import java.time.LocalDateTime;
import java.util.UUID;

/** Bản ghi resident_card (dùng nội bộ giữa repo và service). */
public record CardRecord(UUID cardId, String cardNumber, UUID residentId, String status, String blockReason,
                         String appletVersion, LocalDateTime issuedAt, LocalDateTime activatedAt,
                         LocalDateTime blockedAt, LocalDateTime revokedAt) {

    /** Thẻ còn sống: PREPARING/PENDING/ACTIVE/BLOCKED. */
    public boolean live() {
        return switch (status) { case "PREPARING", "PENDING", "ACTIVE", "BLOCKED" -> true; default -> false; };
    }
}
