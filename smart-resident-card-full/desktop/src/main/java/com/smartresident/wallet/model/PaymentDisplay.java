package com.smartresident.wallet.model;

import java.math.BigDecimal;

/**
 * Nội dung hộp thoại "Xác nhận giao dịch trước khi ký" (FR-13/19): đúng merchant, nội dung, số tiền sẽ nằm trong payload ký.
 * {@code payloadHashHex} = SHA-256 (hex) của payloadToSign ở thời điểm tạo yêu cầu (Figma: "Payload hash 7be1…c04a").
 */
public record PaymentDisplay(String txCode, String merchantName, String merchantRef, String description,
                             BigDecimal amount, String amountText, String currency, String cardNumber,
                             String residentName, String walletCode, BigDecimal currentBalance,
                             BigDecimal balanceIfApproved, boolean sufficientBalance, String payloadHashHex) {}
