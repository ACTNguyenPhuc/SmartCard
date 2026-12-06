package com.smartresident.report.model;

import java.time.LocalDateTime;

/**
 * KPI dashboard. Trường null = người dùng không đủ quyền xem khối đó (UI nên ẩn thẻ KPI).
 * <ul>
 *   <li>residentsActive: cư dân status ACTIVE (RESIDENT_LOOKUP)</li>
 *   <li>cardsActive/cardsBlocked: thẻ ACTIVE / BLOCKED (CARD_VIEW)</li>
 *   <li>bookingsToday: booking có start_at trong ngày hiện tại, trừ CANCELLED (FACILITY_VIEW)</li>
 *   <li>transactionsToday: số giao dịch ví tạo trong ngày hiện tại, mọi trạng thái (WALLET_VIEW)</li>
 *   <li>parcelsPending: bưu phẩm RECEIVED đang chờ cư dân nhận (PARCEL_VIEW)</li>
 * </ul>
 * "Ngày hiện tại" theo múi giờ của phiên DB (CURRENT_DATE). {@code queriedAt}: thời điểm truy vấn.
 */
public record DashboardKpis(Long residentsActive, Long cardsActive, Long cardsBlocked, Long bookingsToday,
                            Long transactionsToday, Long parcelsPending, LocalDateTime queriedAt) {

    /** "1,196 / 12" (thẻ hoạt động / bị khóa) hoặc null nếu không có quyền. */
    public String cardsText() {
        if (cardsActive == null || cardsBlocked == null) return null;
        return String.format(java.util.Locale.US, "%,d / %,d", cardsActive, cardsBlocked);
    }
}
