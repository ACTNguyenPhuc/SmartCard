package com.smartresident.report.model;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/** Dòng "Booking sắp tới" trên dashboard. */
public record UpcomingBooking(String bookingCode, String residentName, String facilityName,
                              LocalDateTime startAt, LocalDateTime endAt, String status) {
    /** "09:00–10:00" (thêm ngày dd/MM nếu không phải hôm nay). */
    public String timeLabel() {
        DateTimeFormatter t = DateTimeFormatter.ofPattern("HH:mm");
        String s = startAt.format(t) + "–" + endAt.format(t);
        return startAt.toLocalDate().equals(java.time.LocalDate.now()) ? s : startAt.format(DateTimeFormatter.ofPattern("dd/MM")) + " " + s;
    }
}
