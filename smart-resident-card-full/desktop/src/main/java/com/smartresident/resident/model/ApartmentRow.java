package com.smartresident.resident.model;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Một dòng danh sách căn hộ (UI-04): Tòa | Tầng | Mã căn | Diện tích | Trạng thái | Cư dân liên quan.
 * {@code residentSummary} dạng "Trần Minh Anh (+2)" hoặc "" nếu chưa có cư dân (UI hiển thị "—").
 * {@code residentCount} = số cư dân đang liên kết (trạng thái khác INACTIVE).
 */
public record ApartmentRow(UUID id, UUID buildingId, String buildingCode, String buildingName, int floor, String code,
                           BigDecimal areaM2, String status, int residentCount, String residentSummary) {}
