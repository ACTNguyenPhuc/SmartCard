package com.smartresident.servicereq.model;

import java.time.LocalDateTime;
import java.util.UUID;

/** Một dòng lịch sử xử lý (bất biến). {@code fromStatus} null ở dòng tạo; from == to khi chỉ đổi người phụ trách. */
public record RequestHistoryEntry(long historyId, String fromStatus, String toStatus, String note,
                                  UUID changedBy, String changedByName, LocalDateTime changedAt) {}
