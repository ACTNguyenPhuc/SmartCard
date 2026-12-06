package com.smartresident.resident.model;

import java.util.UUID;

/**
 * Dòng danh sách cư dân (UI-03): Mã | Họ tên | Điện thoại | Email | Căn hộ | Thẻ | Trạng thái.
 * {@code apartmentCode} vd "A-1205" (null nếu chưa gán). {@code cardStatus}: trạng thái thẻ hiện tại
 * (ưu tiên thẻ "sống" PREPARING/PENDING/ACTIVE/BLOCKED, nếu không thì thẻ mới nhất), null nếu chưa có thẻ (UI hiển thị "—").
 */
public record ResidentRow(UUID id, String code, String fullName, String phone, String email, UUID apartmentId,
                          String apartmentCode, String buildingCode, String relation, String cardStatus, String status) {}
