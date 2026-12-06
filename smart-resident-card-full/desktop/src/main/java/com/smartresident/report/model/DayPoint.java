package com.smartresident.report.model;

import java.time.LocalDate;

/** Một điểm theo ngày của biểu đồ Dashboard: {@code a}/{@code b} là hai chuỗi giá trị (vd thu/chi, hoặc chỉ a = số lượng). */
public record DayPoint(LocalDate day, double a, double b) {}
