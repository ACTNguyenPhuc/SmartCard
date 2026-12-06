package com.smartresident.report.model;

import java.util.List;

/** Một mục trong danh mục báo cáo người dùng được phép xem. */
public record ReportInfo(ReportType type, String title, String description, boolean rangeBased, List<String> groupByOptions) {
    public static ReportInfo of(ReportType t) { return new ReportInfo(t, t.title(), t.description(), t.rangeBased(), t.groupByOptions()); }
}
