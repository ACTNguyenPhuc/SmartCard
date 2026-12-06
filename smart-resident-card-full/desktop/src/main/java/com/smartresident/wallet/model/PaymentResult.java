package com.smartresident.wallet.model;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Kết quả thanh toán. status: APPROVED | DECLINED (không đủ số dư / ví không hoạt động) | REJECTED (chữ ký/thẻ/khóa không hợp lệ).
 * duplicate=true: idempotencyKey đã xử lý trước đó, đây là kết quả gốc (không trừ tiền lần hai).
 * balanceAfter: số dư sau giao dịch (DECLINED/REJECTED: số dư hiện tại, không đổi).
 */
public record PaymentResult(String status, UUID transactionId, String transactionCode, BigDecimal amount, String currency,
                            BigDecimal balanceAfter, String message, boolean duplicate, UUID signatureId) {

    public static final String APPROVED = "APPROVED";
    public static final String DECLINED = "DECLINED";
    public static final String REJECTED = "REJECTED";

    public boolean approved() { return APPROVED.equals(status); }
}
