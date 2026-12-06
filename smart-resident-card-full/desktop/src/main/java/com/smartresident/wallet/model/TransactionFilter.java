package com.smartresident.wallet.model;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Bộ lọc tra cứu giao dịch (FR-20). from/to tính theo ngày (to bao gồm cả ngày đó). Mọi trường null = không lọc.
 * keyword khớp mã GD / mã ví / tên hoặc mã cư dân.
 */
public record TransactionFilter(UUID walletId, UUID residentId, String keyword, String type, String status,
                                LocalDate from, LocalDate to) {

    public static TransactionFilter ofWallet(UUID walletId) { return new TransactionFilter(walletId, null, null, null, null, null, null); }

    public static TransactionFilter between(LocalDate from, LocalDate to) { return new TransactionFilter(null, null, null, null, null, from, to); }

    public TransactionFilter withWallet(UUID w) { return new TransactionFilter(w, residentId, keyword, type, status, from, to); }
}
