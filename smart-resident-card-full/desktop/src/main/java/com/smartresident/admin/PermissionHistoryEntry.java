package com.smartresident.admin;

import java.time.LocalDateTime;

/** Một dòng lịch sử chỉnh sửa phân quyền. {@code action}: GRANTED, REVOKED (sửa tay) hoặc RESET_GRANTED, RESET_REVOKED (khôi phục mặc định). */
public record PermissionHistoryEntry(long historyId, LocalDateTime eventTime, String actorUsername, String roleCode,
                                     String permissionCode, String action, String reason) {
    public boolean isReset() { return action != null && action.startsWith("RESET"); }
    public boolean isGrant() { return action != null && action.endsWith("GRANTED"); }
}
