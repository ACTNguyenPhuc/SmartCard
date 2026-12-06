package com.smartresident.parcel.model;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Một dòng danh sách bưu phẩm (UI-10). {@code recipientName} = tên hiển thị cột "Người nhận"
 * (tên cư dân nếu đã xác định, ngược lại tên in trên bưu phẩm). {@code residentId}/{@code apartmentId} có thể null (NEEDS_REVIEW).
 */
public record ParcelRow(UUID parcelId, String parcelCode, String trackingCode, String courier,
                        UUID residentId, String residentCode, String residentName, String recipientName,
                        UUID apartmentId, String apartmentCode, String buildingCode,
                        String status, LocalDateTime receivedAt, String receivedByName,
                        LocalDateTime deliveredAt, String note) {}
