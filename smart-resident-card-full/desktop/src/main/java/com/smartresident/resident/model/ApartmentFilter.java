package com.smartresident.resident.model;

import java.util.UUID;

/** Bộ lọc căn hộ; mọi trường null/rỗng = không lọc. keyword khớp mã căn (không phân biệt hoa thường). */
public record ApartmentFilter(String keyword, UUID buildingId, Integer floor, String status) {
    public static ApartmentFilter none() { return new ApartmentFilter(null, null, null, null); }
}
