package com.smartresident.facility.model;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;

import java.util.List;

/**
 * Check-in bị từ chối. {@link #overridable()} = true nghĩa là chỉ vi phạm quy tắc lịch (ngoài giờ / không có booking / ngoài
 * khung giờ booking / sát sức chứa): người có FACILITY_OVERRIDE có thể check-in lại kèm lý do. UI dùng cờ này để hiện
 * nút "Override (cần quyền)".
 */
public class CheckInDeniedException extends AppException {
    private final List<String> violations;
    private final boolean overridable;

    public CheckInDeniedException(String message, List<String> violations, boolean overridable) {
        super(ErrorCode.INVALID_STATE, message);
        this.violations = List.copyOf(violations);
        this.overridable = overridable;
    }

    public List<String> violations() { return violations; }
    public boolean overridable() { return overridable; }
}
