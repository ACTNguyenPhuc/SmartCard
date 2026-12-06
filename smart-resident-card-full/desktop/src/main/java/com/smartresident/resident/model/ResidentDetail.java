package com.smartresident.resident.model;

import java.util.List;

/**
 * Chi tiết cư dân: hồ sơ + căn hộ + thẻ hiện tại (null nếu không có thẻ sống) + toàn bộ thẻ (mới nhất trước, gồm cả thẻ đã thu hồi).
 */
public record ResidentDetail(Resident resident, Apartment apartment, CardSummary currentCard, List<CardSummary> cards) {
    public ResidentDetail {
        cards = cards == null ? List.of() : List.copyOf(cards);
    }
}
