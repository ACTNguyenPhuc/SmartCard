package com.smartresident.resident.model;

import java.math.BigDecimal;
import java.util.UUID;

/** Dữ liệu tạo/sửa căn hộ. status null = ACTIVE khi tạo / giữ nguyên khi sửa (đổi trạng thái dùng setStatus). */
public record ApartmentInput(UUID buildingId, String code, int floor, BigDecimal areaM2, String status) {}
