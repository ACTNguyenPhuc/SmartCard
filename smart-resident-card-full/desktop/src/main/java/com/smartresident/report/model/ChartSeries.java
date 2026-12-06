package com.smartresident.report.model;

import java.math.BigDecimal;
import java.util.List;

/** Một chuỗi dữ liệu cho biểu đồ cột/đường: nhãn trục X + giá trị (cùng độ dài). {@code type}: "BAR" hoặc "LINE". */
public record ChartSeries(String name, String type, List<String> labels, List<BigDecimal> values) {
    public ChartSeries {
        labels = labels == null ? List.of() : List.copyOf(labels);
        values = values == null ? List.of() : List.copyOf(values);
        if (labels.size() != values.size()) throw new IllegalArgumentException("labels/values khác độ dài");
    }
}
