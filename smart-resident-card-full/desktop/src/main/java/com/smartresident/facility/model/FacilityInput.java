package com.smartresident.facility.model;

import java.math.BigDecimal;
import java.time.LocalTime;

/** Dữ liệu tạo/sửa tiện ích. status null = ACTIVE (khi tạo) / giữ nguyên (khi sửa). feeUnit null = PER_USE. */
public record FacilityInput(String code, String name, String type, String location, int capacity, LocalTime openTime,
                            LocalTime closeTime, BigDecimal fee, String feeUnit, boolean allowWalkIn,
                            String description, String status) {}
