package com.smartresident.cards.model;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Dòng danh sách thẻ (UI-05): Số thẻ | Cư dân | key_id | Applet | Phát hành | Trạng thái.
 * {@code keyLabel} là nhãn "K-03" (khóa ACTIVE, nếu không thì khóa mới nhất; null nếu chưa có khóa);
 * {@code appletVersion} vd "v1.2"; {@code issuedAt} null nếu chưa phát hành.
 */
public record CardRow(UUID cardId, String cardNumber, UUID residentId, String residentCode, String residentName,
                      UUID keyId, String keyLabel, String appletVersion, LocalDateTime issuedAt, String status) {}
