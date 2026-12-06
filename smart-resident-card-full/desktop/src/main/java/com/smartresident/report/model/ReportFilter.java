package com.smartresident.report.model;

import java.time.LocalDate;

/**
 * Tham số báo cáo. {@code from}/{@code to}: khoảng ngày, cả hai đầu bao gồm; null = 30 ngày gần nhất tính đến hôm nay
 * (chỉ áp dụng cho báo cáo theo khoảng ngày). {@code groupBy}: null = mặc định của loại báo cáo ({@link ReportType#groupByOptions()}).
 * {@code status}: lọc theo trạng thái (tùy báo cáo; null = tất cả; WALLET_RECONCILIATION: "MISMATCH" chỉ lấy ví lệch).
 */
public record ReportFilter(LocalDate from, LocalDate to, String groupBy, String status) {
    public static ReportFilter none() { return new ReportFilter(null, null, null, null); }
    public static ReportFilter range(LocalDate from, LocalDate to) { return new ReportFilter(from, to, null, null); }
    public ReportFilter withGroupBy(String g) { return new ReportFilter(from, to, g, status); }
    public ReportFilter withStatus(String s) { return new ReportFilter(from, to, groupBy, s); }
}
