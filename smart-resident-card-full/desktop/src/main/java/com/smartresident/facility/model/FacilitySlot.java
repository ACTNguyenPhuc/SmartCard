package com.smartresident.facility.model;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/** Khung giờ của tiện ích. dayOfWeek: 1=Thứ hai .. 7=Chủ nhật, null = mọi ngày. capacity null = dùng sức chứa của tiện ích. */
public record FacilitySlot(UUID slotId, UUID facilityId, Integer dayOfWeek, LocalTime startTime, LocalTime endTime,
                           Integer capacity, String status) {

    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");

    public String label() { return DayTime.fmt(startTime) + "–" + DayTime.fmt(endTime); }

    public String dayLabel() {
        if (dayOfWeek == null) return "Mọi ngày";
        return dayOfWeek == 7 ? "Chủ nhật" : "Thứ " + (dayOfWeek + 1);
    }
}
