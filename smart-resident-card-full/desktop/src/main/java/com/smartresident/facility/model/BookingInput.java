package com.smartresident.facility.model;

import java.time.LocalDateTime;
import java.util.UUID;

/** Dữ liệu tạo booking. start/end là giờ địa phương trong cùng một ngày. */
public record BookingInput(UUID residentId, UUID facilityId, LocalDateTime start, LocalDateTime end, int peopleCount,
                           String note) {

    public BookingInput(UUID residentId, UUID facilityId, LocalDateTime start, LocalDateTime end, int peopleCount) {
        this(residentId, facilityId, start, end, peopleCount, null);
    }
}
