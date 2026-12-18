package com.smartresident.facility.model;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/** Một lượt sử dụng tiện ích (tab "Nhật ký sử dụng"). checkOut == null: đang sử dụng. bookingId/bookingCode null: walk-in. */
public record UsageRow(UUID usageId, UUID bookingId, String bookingCode, UUID residentId, String residentCode,
                       String residentName, UUID facilityId, String facilityCode, String facilityName,
                       String cardNumber, LocalDateTime checkIn, LocalDateTime checkOut, boolean override,
                       String overrideReason, String checkedBy, String checkedOutBy, BigDecimal feeCharged,
                       String walletTxCode) {

    public boolean open() { return checkOut == null; }

    /** Đã thu phí (trừ ví) khi check-in. */
    public boolean charged() { return feeCharged != null && feeCharged.signum() > 0; }

    /** Số phút sử dụng (đến hiện tại nếu chưa check-out). */
    public long minutes() {
        LocalDateTime end = checkOut != null ? checkOut : LocalDateTime.now();
        return Math.max(0, java.time.Duration.between(checkIn, end).toMinutes());
    }
}
