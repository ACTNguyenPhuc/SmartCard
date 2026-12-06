package com.smartresident.resident.model;

import java.util.UUID;

/**
 * Bộ lọc danh sách cư dân. keyword khớp mã cư dân / họ tên / điện thoại / mã căn hộ (không phân biệt hoa thường);
 * status: ACTIVE|INACTIVE|SUSPENDED; buildingId/apartmentId lọc theo căn hộ.
 * cardStatus: trạng thái thẻ hiện tại của cư dân (thẻ sống ưu tiên, như cột "Thẻ" trong danh sách) — một trong
 * PREPARING|PENDING|ACTIVE|BLOCKED|REVOKED|PERSONALIZATION_FAILED, hoặc {@link #NO_CARD} = chưa từng có thẻ.
 * null/rỗng = không lọc.
 */
public record ResidentFilter(String keyword, String status, UUID buildingId, UUID apartmentId, String cardStatus) {
    /** Giá trị cardStatus: cư dân chưa có thẻ nào. */
    public static final String NO_CARD = "NONE";

    public ResidentFilter(String keyword, String status, UUID buildingId, UUID apartmentId) {
        this(keyword, status, buildingId, apartmentId, null);
    }
    public static ResidentFilter none() { return new ResidentFilter(null, null, null, null, null); }
    public static ResidentFilter keyword(String k) { return new ResidentFilter(k, null, null, null, null); }
}
