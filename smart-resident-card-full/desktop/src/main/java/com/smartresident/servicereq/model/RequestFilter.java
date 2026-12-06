package com.smartresident.servicereq.model;

import java.util.UUID;

/**
 * Bộ lọc tìm yêu cầu. Trường null/rỗng = không lọc. {@code keyword}: mã yêu cầu, tiêu đề, mã căn hộ, tên/mã cư dân.
 * {@code assigneeId}: người phụ trách (assigned_to).
 */
public record RequestFilter(String status, String priority, String category, UUID assigneeId, String keyword) {
    public static RequestFilter none() { return new RequestFilter(null, null, null, null, null); }
    public RequestFilter withStatus(String v) { return new RequestFilter(v, priority, category, assigneeId, keyword); }
    public RequestFilter withPriority(String v) { return new RequestFilter(status, v, category, assigneeId, keyword); }
    public RequestFilter withCategory(String v) { return new RequestFilter(status, priority, v, assigneeId, keyword); }
    public RequestFilter withAssignee(UUID v) { return new RequestFilter(status, priority, category, v, keyword); }
    public RequestFilter withKeyword(String v) { return new RequestFilter(status, priority, category, assigneeId, v); }
}
