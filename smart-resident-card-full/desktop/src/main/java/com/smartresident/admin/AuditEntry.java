package com.smartresident.admin;

import java.time.LocalDateTime;
import java.util.UUID;

/** Một dòng audit_log để hiển thị. {@code detailsJson} là JSON (đã được lọc khóa nhạy cảm lúc ghi) hoặc null. */
public record AuditEntry(long auditId, LocalDateTime eventTime, UUID actorId, String actorUsername, String action,
                         String entityType, String entityId, String outcome, String correlationId,
                         String workstation, String detailsJson) {}
