package com.smartresident.parcel.model;

import java.time.LocalDate;

/**
 * Bộ lọc tìm bưu phẩm. Trường null/rỗng = không lọc. {@code status}: RECEIVED/DELIVERED/NEEDS_REVIEW/RETURNED.
 * {@code keyword}: khớp một phần mã BP, mã vận đơn, tên/mã cư dân, tên người nhận, mã căn hộ.
 * {@code from}/{@code to}: khoảng ngày nhận, cả hai đầu tính bao gồm.
 */
public record ParcelFilter(String status, String keyword, LocalDate from, LocalDate to) {
    public static ParcelFilter none() { return new ParcelFilter(null, null, null, null); }
    public ParcelFilter withStatus(String v) { return new ParcelFilter(v, keyword, from, to); }
    public ParcelFilter withKeyword(String v) { return new ParcelFilter(status, v, from, to); }
    public ParcelFilter withRange(LocalDate f, LocalDate t) { return new ParcelFilter(status, keyword, f, t); }
}
