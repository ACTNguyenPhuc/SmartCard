package com.smartresident.facility.model;

import java.time.LocalDate;
import java.util.UUID;

/** Bộ lọc booking (mọi trường null = không lọc). date lọc theo ngày bắt đầu; keyword khớp mã booking/tên/mã cư dân. */
public record BookingFilter(LocalDate date, UUID facilityId, String status, UUID residentId, String keyword) {

    public static BookingFilter none() { return new BookingFilter(null, null, null, null, null); }

    public static BookingFilter onDate(LocalDate d) { return new BookingFilter(d, null, null, null, null); }
}
