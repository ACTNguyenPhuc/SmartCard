package com.smartresident.wallet.model;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** Kết quả đối soát (v_wallet_reconciliation): các ví có diff khác 0 + tổng toàn hệ thống. ok = không có ví lệch. */
public record Reconciliation(int walletCount, List<Row> mismatches, BigDecimal totalBalance, BigDecimal totalLedger,
                             BigDecimal totalDiff) {

    public Reconciliation {
        mismatches = mismatches == null ? List.of() : List.copyOf(mismatches);
    }

    public boolean ok() { return mismatches.isEmpty(); }

    public record Row(UUID walletId, String walletCode, UUID residentId, String residentName, String currency,
                      String status, BigDecimal balance, BigDecimal ledgerSum, BigDecimal diff) {}
}
