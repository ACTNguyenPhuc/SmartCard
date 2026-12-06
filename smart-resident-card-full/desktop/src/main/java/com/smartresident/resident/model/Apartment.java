package com.smartresident.resident.model;

import java.math.BigDecimal;
import java.util.UUID;

/** Căn hộ (bảng apartment). code vd "A-1205"; status: ACTIVE | INACTIVE. */
public record Apartment(UUID id, UUID buildingId, String buildingCode, String buildingName, String code,
                        int floor, BigDecimal areaM2, String status) {}
