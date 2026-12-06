package com.smartresident.servicereq.model;

import java.util.UUID;

/**
 * Tạo yêu cầu dịch vụ. {@code residentId}, {@code category} (vd REPAIR/CLEANING/SUPPORT/SECURITY/OTHER), {@code title} bắt buộc;
 * {@code apartmentId} null = lấy căn hộ của cư dân; {@code priority} null = NORMAL (LOW/NORMAL/HIGH/URGENT).
 */
public record RequestInput(UUID residentId, UUID apartmentId, String category, String title, String description, String priority) {}
