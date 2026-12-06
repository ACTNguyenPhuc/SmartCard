package com.smartresident.admin;

import java.time.LocalDateTime;

/**
 * Bộ lọc tra cứu audit (UI-14). Trường null/rỗng = không lọc. from tính bao gồm, to tính LOẠI TRỪ.
 * {@code actor} khớp một phần username; {@code action}/{@code entityType}/{@code outcome} khớp chính xác (không phân biệt hoa thường);
 * {@code entityId} khớp một phần.
 */
public record AuditFilter(String actor, String action, String entityType, String entityId, String outcome,
                          LocalDateTime from, LocalDateTime to) {

    public static AuditFilter none() { return new AuditFilter(null, null, null, null, null, null, null); }

    public AuditFilter withActor(String v) { return new AuditFilter(v, action, entityType, entityId, outcome, from, to); }
    public AuditFilter withAction(String v) { return new AuditFilter(actor, v, entityType, entityId, outcome, from, to); }
    public AuditFilter withEntityType(String v) { return new AuditFilter(actor, action, v, entityId, outcome, from, to); }
    public AuditFilter withEntityId(String v) { return new AuditFilter(actor, action, entityType, v, outcome, from, to); }
    public AuditFilter withOutcome(String v) { return new AuditFilter(actor, action, entityType, entityId, v, from, to); }
    public AuditFilter withRange(LocalDateTime f, LocalDateTime t) { return new AuditFilter(actor, action, entityType, entityId, outcome, f, t); }
}
