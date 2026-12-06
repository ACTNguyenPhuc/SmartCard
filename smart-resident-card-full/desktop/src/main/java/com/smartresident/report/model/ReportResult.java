package com.smartresident.report.model;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * Kết quả báo cáo. {@code rows}: mỗi phần tử là một dòng ứng với {@code columns} (kiểu String/Long/BigDecimal/LocalDateTime/null).
 * {@code summary}: các chỉ số tổng hợp (khóa tiếng Anh ổn định, giá trị Long/BigDecimal/String/Boolean) theo thứ tự chèn.
 * {@code chart}: có thể null. {@code generatedAt}: thời điểm truy vấn. {@code scopeNote}: ghi chú phạm vi/ nguồn dữ liệu để in.
 * {@code filter}: tham số THỰC TẾ đã áp dụng (from/to/groupBy đã điền mặc định).
 */
public record ReportResult(ReportType type, String title, List<String> columns, List<Object[]> rows,
                           Map<String, Object> summary, ChartSeries chart, LocalDateTime generatedAt,
                           String scopeNote, ReportFilter filter) {
    public ReportResult {
        columns = columns == null ? List.of() : List.copyOf(columns);
        rows = rows == null ? List.of() : List.copyOf(rows);
        summary = summary == null ? Map.of() : java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(summary));
    }
}
