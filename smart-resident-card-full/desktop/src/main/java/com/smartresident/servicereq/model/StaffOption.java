package com.smartresident.servicereq.model;

import java.util.UUID;

/** Nhân viên có thể được phân công xử lý yêu cầu (user ACTIVE có quyền SERVICE_REQUEST_UPDATE). */
public record StaffOption(UUID userId, String username, String fullName, String roleCodes) {
    @Override public String toString() { return fullName + " (" + roleCodes + ")"; }
}
