package com.smartresident.facility.model;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/** Dòng danh sách UI-08: mã, cư dân, tiện ích, ngày, giờ "09:00–10:00", số người (SL), trạng thái. */
public record BookingRow(UUID bookingId, String code, UUID residentId, String residentCode, String residentName,
                         UUID facilityId, String facilityCode, String facilityName, LocalDateTime start,
                         LocalDateTime end, int peopleCount, String status, boolean checkedIn) {

    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");

    public LocalDate date() { return start.toLocalDate(); }

    /** "09:00–10:00" */
    public String timeRange() {
        boolean toMidnight = end.toLocalDate().isAfter(start.toLocalDate()) && end.toLocalTime().equals(java.time.LocalTime.MIDNIGHT);
        return HM.format(start) + "–" + (toMidnight ? "24:00" : HM.format(end));
    }
}
