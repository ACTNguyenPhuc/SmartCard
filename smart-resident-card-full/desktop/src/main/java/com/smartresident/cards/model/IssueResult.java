package com.smartresident.cards.model;

import java.time.LocalDateTime;
import java.util.UUID;

/** Kết quả cấp phát thành công (sau bước 10). */
public record IssueResult(UUID cardId, String cardNumber, UUID keyId, String keyLabel, String fingerprint,
                          String residentCode, String residentName, LocalDateTime activatedAt) {}
