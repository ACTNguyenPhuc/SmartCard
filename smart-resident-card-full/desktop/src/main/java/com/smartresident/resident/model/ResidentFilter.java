package com.smartresident.resident.model;

import java.util.UUID;

/**
 * Bộ lọc danh sách cư dân. keyword khớp mã cư dân / họ tên / điện thoại / mã căn hộ (không phân biệt hoa thường);
 * status: ACTIVE|INACTIVE|SUSPENDED; buildingId/apartmentId lọc theo căn hộ. null/rỗng = không lọc.
 */
public record ResidentFilter(String keyword, String status, UUID buildingId, UUID apartmentId) {
    public static ResidentFilter none() { return new ResidentFilter(null, null, null, null); }
    public static ResidentFilter keyword(String k) { return new ResidentFilter(k, null, null, null); }
}
