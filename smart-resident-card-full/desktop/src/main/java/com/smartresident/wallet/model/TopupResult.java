package com.smartresident.wallet.model;

import java.math.BigDecimal;

/** Kết quả nạp tiền. duplicate=true: idempotencyKey đã dùng, đây là kết quả của lần xử lý trước (không ghi lại). */
public record TopupResult(TransactionRow transaction, BigDecimal balanceAfter, boolean duplicate, Receipt receipt) {}
