package com.smartresident.parcel.model;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Một lần bàn giao (hoặc lần thử bị từ chối) của bưu phẩm. {@code result}: SUCCESS / REJECTED / UNDONE.
 * REJECTED: {@code rejectReason} nêu lý do (lưu attempt). UNDONE: có undoneAt/undoneByName/undoReason.
 */
public record HandoverRecord(UUID handoverId, String result, UUID receiverResidentId, String receiverName,
                             UUID authorizationId, UUID cardId, String cardNumber, UUID signatureId,
                             LocalDateTime handedAt, String handedByName, String rejectReason,
                             LocalDateTime undoneAt, String undoneByName, String undoReason, String note) {

    public boolean viaAuthorization() { return authorizationId != null; }
}
