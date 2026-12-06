package com.smartresident.facility.model;

import java.time.LocalTime;
import java.util.UUID;

/**
 * Chỗ trống của một khung giờ trong một ngày. slotId null khi tiện ích chưa cấu hình khung giờ (hệ thống sinh khung 1 giờ
 * theo giờ mở cửa). bookable=false (kèm note) khi tiện ích không ACTIVE hoặc khung giờ đã qua.
 */
public record SlotAvailability(UUID slotId, LocalTime start, LocalTime end, String label, int capacity, int booked,
                               int remaining, boolean bookable, String note) {}
