package com.smartresident.recovery;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Yêu cầu khôi phục thẻ (bảng recovery_request + tên hiển thị). {@code expired} = yêu cầu còn mở
 * (REQUESTED/APPROVED) nhưng đã quá {@code expiresAt} (tính theo đồng hồ DB) - không duyệt/thực hiện được nữa.
 */
public record RecoveryRequest(UUID id, String code, UUID cardId, String cardNumber, UUID residentId, String residentCode,
                              String residentName, String reason, String status, boolean identityVerified,
                              String identityNote, UUID requestedBy, String requestedByName, LocalDateTime requestedAt,
                              LocalDateTime expiresAt, UUID approvedBy, String approvedByName, LocalDateTime approvedAt,
                              String approveNote, String rejectReason, String cancelReason, UUID executedBy,
                              LocalDateTime executedAt, UUID newCardId, boolean expired) {

    public boolean isOpen() { return "REQUESTED".equals(status) || "APPROVED".equals(status); }
}
