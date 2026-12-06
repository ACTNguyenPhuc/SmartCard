package com.smartresident.parcel.model;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Ủy quyền nhận bưu phẩm. {@code parcelId} null = ủy quyền chung cho mọi bưu phẩm của chủ.
 * {@code effectiveStatus}: ACTIVE (còn hiệu lực ngay lúc truy vấn) / EXPIRED (quá hạn) / REVOKED.
 */
public record ParcelAuthorization(UUID authorizationId, UUID residentId, String residentName,
                                  UUID authorizedResidentId, String authorizedName, String authorizedPhone,
                                  UUID parcelId, String parcelCode, LocalDateTime validFrom, LocalDateTime validTo,
                                  String effectiveStatus, String note) {}
