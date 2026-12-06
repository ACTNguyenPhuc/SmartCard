package com.smartresident.facility.model;

import java.math.BigDecimal;
import java.util.UUID;

/** Dòng danh sách UI-07: mã, tên, loại, vị trí, sức chứa, khung giờ "06:00–22:00", phí, trạng thái. */
public record FacilityRow(UUID facilityId, String code, String name, String type, String location, int capacity,
                          String hours, BigDecimal fee, String feeUnit, String feeText, boolean allowWalkIn,
                          String status) {}
