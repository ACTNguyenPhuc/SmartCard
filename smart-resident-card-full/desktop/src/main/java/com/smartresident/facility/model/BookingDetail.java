package com.smartresident.facility.model;

import java.time.LocalDateTime;

/** Chi tiết booking cho panel bên phải: dòng booking + thẻ của cư dân + lượt sử dụng (nếu đã check-in). */
public record BookingDetail(BookingRow row, String note, String cancelReason, LocalDateTime cancelledAt,
                            String cancelledBy, String createdBy, LocalDateTime createdAt, String cardNumber,
                            String cardStatus, UsageRow usage) {}
