package com.smartresident.wallet.model;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Một dòng sổ giao dịch. {@code amount} luôn dương; {@code signedAmount} mang dấu theo direction (CREDIT +, DEBIT -),
 * kể cả giao dịch DECLINED/REJECTED (hiển thị như Figma, nhưng không làm đổi số dư — xem {@link #affectsBalance()}).
 */
public record TransactionRow(UUID transactionId, String txCode, LocalDateTime time, UUID walletId, String walletCode,
                             UUID residentId, String residentName, String type, String direction, BigDecimal amount,
                             String currency, String status, BigDecimal balanceAfter, String method, String merchantRef,
                             String referenceId, String note, UUID signatureId, UUID cardId, String cardNumber,
                             UUID reversesTransactionId, String reversesTxCode, boolean reversed, String createdBy) {

    public BigDecimal signedAmount() { return Money.signedValue(amount, direction); }

    /** "+500,000 ₫" / "-120,000 ₫" */
    public String amountText() { return Money.signed(amount, direction, currency); }

    public String balanceAfterText() { return Money.format(balanceAfter, currency); }

    /** Chỉ APPROVED/REVERSED làm đổi số dư (khớp cột sinh ledger_delta). */
    public boolean affectsBalance() { return "APPROVED".equals(status) || "REVERSED".equals(status); }

    /** Có thể đảo: PAYMENT/TOPUP APPROVED chưa bị đảo. */
    public boolean reversible() { return "APPROVED".equals(status) && !"REVERSAL".equals(type) && !reversed; }
}
