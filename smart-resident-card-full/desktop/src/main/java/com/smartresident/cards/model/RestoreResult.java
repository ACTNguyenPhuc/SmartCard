package com.smartresident.cards.model;

import java.util.List;
import java.util.UUID;

/**
 * Kết quả khôi phục thẻ mất sang thẻ mới. {@code secrets} = PIN mặc định + PUK MỚI (UI hiển thị một lần rồi {@link #wipe()}).
 * {@code warnings}: cảnh báo không làm hỏng việc khôi phục (vd thẻ cũ không có ảnh để chép sang).
 */
public record RestoreResult(UUID newCardId, String cardNumber, InitialSecrets secrets, List<String> warnings) {

    public RestoreResult {
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }

    public RestoreResult(UUID newCardId, String cardNumber, InitialSecrets secrets) {
        this(newCardId, cardNumber, secrets, List.of());
    }

    public void wipe() { if (secrets != null) secrets.wipe(); }

    @Override
    public String toString() { return "RestoreResult[card=" + cardNumber + "]"; }
}
