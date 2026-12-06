package com.smartresident.parcel.model;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Tạo ủy quyền nhận bưu phẩm. Cần {@code residentId} (người ủy quyền) hoặc {@code parcelId} (lấy chủ bưu phẩm);
 * người được ủy quyền: {@code delegateResidentId} (cư dân, nhận được bằng thẻ) hoặc {@code delegateName} (người ngoài,
 * chỉ để ghi nhận — chưa thể bàn giao bằng thẻ). {@code validUntil} bắt buộc, phải ở tương lai.
 */
public record AuthorizationInput(UUID residentId, UUID parcelId, UUID delegateResidentId, String delegateName,
                                 String delegatePhone, String delegateIdNumber, LocalDateTime validUntil, String note) {}
