package com.smartresident.parcel.model;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Dữ liệu tiếp nhận bưu phẩm (FR-21). {@code residentId} null = chưa xác định được cư dân -> trạng thái NEEDS_REVIEW.
 * {@code recipientName}: tên in trên bưu phẩm (bỏ trống thì lấy tên cư dân). {@code receivedAt} null = bây giờ.
 * KHÔNG có trường thẻ/PIN: dữ liệu thẻ không bao giờ được lưu vào bưu phẩm.
 */
public record ParcelInput(String trackingCode, String courier, UUID residentId, UUID apartmentId,
                          String recipientName, LocalDateTime receivedAt, String note) {}
