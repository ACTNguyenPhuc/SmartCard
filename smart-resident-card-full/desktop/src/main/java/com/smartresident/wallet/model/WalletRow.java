package com.smartresident.wallet.model;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/** Một ví (danh sách và panel chi tiết UI-09). walletCode dạng W-000101. */
public record WalletRow(UUID walletId, String walletCode, UUID residentId, String residentCode, String residentName,
                        String apartmentCode, BigDecimal balance, String currency, String status,
                        LocalDateTime createdAt, LocalDateTime updatedAt) {

    /** "2,350,000 ₫" */
    public String balanceText() { return Money.format(balance, currency); }

    public boolean active() { return "ACTIVE".equals(status); }
}
