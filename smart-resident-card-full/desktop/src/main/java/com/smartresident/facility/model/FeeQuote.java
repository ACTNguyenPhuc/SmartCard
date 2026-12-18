package com.smartresident.facility.model;

import com.smartresident.wallet.model.Money;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Báo giá phí check-in (hiện cho người dùng TRƯỚC khi nhập PIN). {@code total} = phí sẽ trừ ví: PER_USE = fee một lần;
 * PER_HOUR = fee x {@code hours} (giờ đặt trước, làm tròn lên; không có booking = 1 giờ). {@code total} = 0: miễn phí.
 *
 * <p>Số dư ví chỉ biết khi xác định được cư dân (theo booking hoặc tham số): {@code balanceKnown}. Khi chưa biết cư dân,
 * {@code sufficient} = true (chưa chặn được; service sẽ chặn sau khi đọc thẻ, trước khi hỏi chữ ký).
 */
public record FeeQuote(UUID facilityId, String facilityCode, String facilityName, BigDecimal unitFee, String feeUnit, int hours,
                       BigDecimal total, String currency, UUID bookingId, String bookingCode, UUID residentId,
                       UUID walletId, String walletCode, BigDecimal balance, boolean balanceKnown, boolean sufficient,
                       String blockReason) {

    /** Miễn phí: check-in giữ nguyên hành vi cũ (không đụng ví). */
    public boolean free() { return total == null || total.signum() == 0; }

    /** Số tiền còn thiếu (0 nếu đủ hoặc chưa biết số dư). */
    public BigDecimal shortfall() {
        if (free() || !balanceKnown || balance == null) return BigDecimal.ZERO;
        return total.subtract(balance).max(BigDecimal.ZERO);
    }

    /** "Phí: 160,000 ₫ (2 giờ x 80,000 ₫)" | "Phí: 150,000 ₫ (mỗi lượt)" | "Miễn phí". */
    public String feeText() {
        if (free()) return "Miễn phí";
        String t = Money.format(total, currency);
        return "PER_HOUR".equals(feeUnit)
                ? "Phí: " + t + " (" + hours + " giờ x " + Money.format(unitFee, currency) + ")"
                : "Phí: " + t + " (mỗi lượt)";
    }

    /** "Phí: ... • Số dư ví: ..." (hoặc ghi chú khi chưa biết cư dân / không có ví). */
    public String summary() {
        if (free()) return "Miễn phí";
        String bal;
        if (balanceKnown) bal = "Số dư ví: " + Money.format(balance, currency);
        else if (blockReason != null) bal = blockReason;
        else bal = "Số dư ví: kiểm tra sau khi đọc thẻ";
        return feeText() + " • " + bal;
    }

    /** Thông báo chặn (tiếng Việt) khi không đủ tiền / không có ví; null nếu được phép. */
    public String blockMessage() {
        if (sufficient) return null;
        if (blockReason != null) return blockReason;
        return com.smartresident.wallet.service.WalletCharge.shortfallMessage(total, balance, currency);
    }
}
