package com.smartresident.facility.model;

import java.time.LocalDate;
import java.util.UUID;

/** Bộ lọc nhật ký sử dụng. from/to theo ngày check-in (to bao gồm). openOnly: chỉ lượt đang mở. overrideOnly: chỉ lượt override. */
public record UsageFilter(UUID facilityId, UUID residentId, LocalDate from, LocalDate to, boolean openOnly,
                          boolean overrideOnly) {

    public static UsageFilter none() { return new UsageFilter(null, null, null, null, false, false); }

    public static UsageFilter openNow(UUID facilityId) { return new UsageFilter(facilityId, null, null, null, true, false); }
}
