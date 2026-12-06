package com.smartresident.servicereq.model;

import java.util.EnumSet;
import java.util.Set;

/**
 * Máy trạng thái yêu cầu dịch vụ (FR-23): NEW -> ASSIGNED -> IN_PROGRESS -> RESOLVED -> CLOSED,
 * cho phép mở lại RESOLVED -> IN_PROGRESS. CLOSED là trạng thái cuối. Mã hiển thị nguyên văn.
 */
public enum RequestStatus {
    NEW("Mới"), ASSIGNED("Đã phân công"), IN_PROGRESS("Đang xử lý"), RESOLVED("Đã xử lý"), CLOSED("Đã đóng");

    private final String label;
    RequestStatus(String label) { this.label = label; }
    public String label() { return label; }

    /** Các trạng thái được phép chuyển tới từ trạng thái này. */
    public Set<RequestStatus> next() {
        return switch (this) {
            case NEW -> EnumSet.of(ASSIGNED);
            case ASSIGNED -> EnumSet.of(IN_PROGRESS);
            case IN_PROGRESS -> EnumSet.of(RESOLVED);
            case RESOLVED -> EnumSet.of(CLOSED, IN_PROGRESS);
            case CLOSED -> EnumSet.noneOf(RequestStatus.class);
        };
    }

    public boolean canMoveTo(RequestStatus to) { return to != null && next().contains(to); }

    public static RequestStatus parse(String s) {
        if (s == null) throw new IllegalArgumentException("status null");
        return valueOf(s.trim().toUpperCase());
    }
}
