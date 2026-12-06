package com.smartresident.facility.model;

import com.smartresident.wallet.model.Money;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/** Tiện ích đầy đủ (panel "Xem"/form "Sửa"). status: ACTIVE | INACTIVE | MAINTENANCE; feeUnit: PER_USE | PER_HOUR. */
public record Facility(UUID facilityId, String code, String name, String type, String location, int capacity,
                       LocalTime openTime, LocalTime closeTime, BigDecimal fee, String feeUnit, boolean allowWalkIn,
                       String description, String status, LocalDateTime createdAt, LocalDateTime updatedAt) {

    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");

    /** "06:00–22:00" */
    public String hours() { return DayTime.fmt(openTime) + "–" + DayTime.fmt(closeTime); }

    /** Mở cửa cả ngày (00:00–24:00). */
    public boolean open24h() { return LocalTime.MIDNIGHT.equals(openTime) && DayTime.isEnd(closeTime); }

    /** "Miễn phí" | "80,000 ₫/h" | "150,000 ₫" */
    public String feeText() { return feeText(fee, feeUnit); }

    public static String feeText(BigDecimal fee, String feeUnit) {
        if (fee == null || fee.signum() == 0) return "Miễn phí";
        return Money.format(fee) + ("PER_HOUR".equals(feeUnit) ? "/h" : "");
    }

    public boolean active() { return "ACTIVE".equals(status); }
}
