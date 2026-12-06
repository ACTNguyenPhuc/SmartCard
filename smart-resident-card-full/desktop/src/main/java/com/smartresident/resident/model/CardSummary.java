package com.smartresident.resident.model;

import java.time.LocalDateTime;
import java.util.UUID;

/** Tóm tắt một thẻ của cư dân (trong ResidentDetail). keyLabel vd "K-03" (null nếu chưa có khóa). */
public record CardSummary(UUID cardId, String cardNumber, String status, String keyLabel, String appletVersion,
                          LocalDateTime issuedAt) {

    /** Thẻ còn "sống": PREPARING/PENDING/ACTIVE/BLOCKED. */
    public boolean live() {
        return switch (status) { case "PREPARING", "PENDING", "ACTIVE", "BLOCKED" -> true; default -> false; };
    }
}
