package com.smartresident.cards.model;

import java.time.LocalDateTime;

/** Một dòng lịch sử vòng đời thẻ (card_status_history). fromStatus null = tạo mới. */
public record LifecycleEvent(LocalDateTime time, String fromStatus, String toStatus, String reason, String actorName) {

    /** Mô tả ngắn cho panel: "PREPARING → ACTIVE" hoặc lý do nếu trạng thái không đổi ("Đổi PIN lần đầu"). */
    public String describe() {
        String change = fromStatus == null ? "→ " + toStatus
                : fromStatus.equals(toStatus) ? null : fromStatus + " → " + toStatus;
        if (change == null) return reason == null ? toStatus : reason;
        return reason == null || reason.isBlank() ? change : change + " (" + reason + ")";
    }
}
