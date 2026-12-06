package com.smartresident.servicereq.model;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Một dòng danh sách yêu cầu dịch vụ (UI-11). {@code assignedToName} (nhân viên) và/hoặc {@code assignedDept} (bộ phận)
 * có thể null. Mã hiển thị SR-xxxx (Figma ghi YC-xxxx).
 */
public record RequestRow(UUID requestId, String requestCode, UUID residentId, String residentCode, String residentName,
                         UUID apartmentId, String apartmentCode, String category, String title, String priority,
                         String status, UUID assignedToId, String assignedToName, String assignedDept,
                         LocalDateTime createdAt, LocalDateTime updatedAt, LocalDateTime resolvedAt, LocalDateTime closedAt) {

    /** Chuỗi "người phụ trách" để hiển thị: "Bộ phận (Tên)" / Tên / Bộ phận / "—". */
    public String assigneeLabel() {
        boolean n = assignedToName != null && !assignedToName.isBlank();
        boolean d = assignedDept != null && !assignedDept.isBlank();
        if (n && d) return assignedDept + " (" + assignedToName + ")";
        if (n) return assignedToName;
        if (d) return assignedDept;
        return "—";
    }
}
