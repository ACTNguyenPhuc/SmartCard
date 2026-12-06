package com.smartresident.servicereq.model;

import java.util.List;

/** Chi tiết yêu cầu: dòng chính, mô tả (nội dung nhạy cảm), người tạo và lịch sử xử lý theo thời gian tăng dần. */
public record RequestDetail(RequestRow request, String description, String createdByName, List<RequestHistoryEntry> history) {
    public RequestDetail { history = history == null ? List.of() : List.copyOf(history); }
}
