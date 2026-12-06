package com.smartresident.facility.model;

import java.time.LocalTime;

/** Tạo/sửa khung giờ. dayOfWeek null = mọi ngày; capacity null = theo sức chứa tiện ích. */
public record SlotInput(Integer dayOfWeek, LocalTime startTime, LocalTime endTime, Integer capacity) {}
