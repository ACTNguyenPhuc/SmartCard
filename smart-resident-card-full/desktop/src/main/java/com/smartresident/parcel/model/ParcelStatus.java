package com.smartresident.parcel.model;

import java.util.List;

/** Trạng thái bưu phẩm (parcel.status) và kết quả bàn giao (parcel_handover.result). Mã hiển thị nguyên văn. */
public final class ParcelStatus {
    private ParcelStatus() {}

    public static final String RECEIVED = "RECEIVED";
    public static final String DELIVERED = "DELIVERED";
    public static final String NEEDS_REVIEW = "NEEDS_REVIEW";
    public static final String RETURNED = "RETURNED";

    public static final List<String> ALL = List.of(RECEIVED, DELIVERED, NEEDS_REVIEW, RETURNED);

    /** Kết quả một lần bàn giao (parcel_handover.result). */
    public static final String HANDOVER_SUCCESS = "SUCCESS";
    public static final String HANDOVER_REJECTED = "REJECTED";
    public static final String HANDOVER_UNDONE = "UNDONE";
}
