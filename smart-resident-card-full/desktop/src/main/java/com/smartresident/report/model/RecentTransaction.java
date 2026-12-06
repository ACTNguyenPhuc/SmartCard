package com.smartresident.report.model;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** Dòng "Giao dịch gần đây". {@code signedAmount}: dương = ghi có (CREDIT), âm = ghi nợ (DEBIT), kể cả giao dịch bị từ chối. */
public record RecentTransaction(String txCode, String type, BigDecimal signedAmount, LocalDateTime createdAt, String status) {}
