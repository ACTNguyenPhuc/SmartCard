package com.smartresident.wallet.service;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.wallet.model.Money;
import com.smartresident.wallet.model.TransactionRow;
import com.smartresident.wallet.model.WalletRow;
import com.smartresident.wallet.repo.TransactionRepository;
import com.smartresident.wallet.repo.WalletRepository;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;

/**
 * Nguyên tử trừ tiền ví dùng cho nghiệp vụ khác (vd phí tiện ích khi check-in) TRONG transaction của người gọi.
 * Không mở transaction, không kiểm quyền (người gọi đã {@code Guard}); dùng đúng các primitive sổ cái của ví:
 * khóa hàng ví (FOR UPDATE) -> kiểm số dư -> INSERT wallet_transaction (PAYMENT/DEBIT/APPROVED, bất biến) -> UPDATE balance.
 * Không đủ số dư: ném {@link ErrorCode#INSUFFICIENT_BALANCE} (người gọi rollback), KHÔNG ghi dòng DECLINED, không cho nợ.
 */
public final class WalletCharge {
    private WalletCharge() {}

    /** Tiền tệ mặc định của hệ thống (app_setting wallet.currency, mặc định VND). */
    public static String currency(Connection c) throws SQLException { return WalletService.defaultCurrency(c); }

    /** Ví ACTIVE của cư dân theo tiền tệ mặc định (wallet.currency), không khóa; null nếu chưa có. */
    public static WalletRow findActive(Connection c, UUID residentId) throws SQLException {
        return WalletRepository.findActive(c, residentId, WalletService.defaultCurrency(c));
    }

    /** Như {@link #findActive} nhưng khóa hàng ví (SELECT ... FOR UPDATE). */
    public static WalletRow lockActive(Connection c, UUID residentId) throws SQLException {
        WalletRow w = findActive(c, residentId);
        return w == null ? null : WalletService.require(c, w.walletId(), true);
    }

    /**
     * Trừ {@code amount} khỏi ví đã KHÓA {@code locked}. {@code hook} (tùy chọn, chỉ test) được gọi tại các giai đoạn
     * AFTER_LEDGER_INSERT / AFTER_BALANCE_UPDATE giống {@link PaymentService.FaultHook}.
     *
     * @return bút toán sổ cái đã ghi (status APPROVED, balanceAfter đã trừ)
     */
    public static TransactionRow debit(Connection c, WalletRow locked, BigDecimal amount, String idempotencyKey, String referenceId,
                                       UUID signatureId, UUID cardId, String merchantRef, String note, UUID createdBy,
                                       PaymentService.FaultHook hook) throws SQLException {
        BigDecimal amt = Money.normalize(amount, locked.currency());
        if (!locked.active()) {
            throw new AppException(ErrorCode.INVALID_STATE, "Ví " + locked.walletCode() + " không ở trạng thái ACTIVE (" + locked.status() + ").");
        }
        if (locked.balance().compareTo(amt) < 0) {
            throw new AppException(ErrorCode.INSUFFICIENT_BALANCE, shortfallMessage(amt, locked.balance(), locked.currency()));
        }
        BigDecimal after = locked.balance().subtract(amt);
        TransactionRow t = TransactionRepository.insert(c, null, null, locked.walletId(), "PAYMENT", "DEBIT", "APPROVED", amt, after,
                idempotencyKey, referenceId, signatureId, cardId, merchantRef, null, note, null, createdBy);
        if (hook != null) hook.at("AFTER_LEDGER_INSERT");
        WalletRepository.setBalance(c, locked.walletId(), after);
        if (hook != null) hook.at("AFTER_BALANCE_UPDATE");
        return t;
    }

    /** "Số dư ví không đủ: cần 160,000 ₫, hiện có 100,000 ₫, thiếu 60,000 ₫." */
    public static String shortfallMessage(BigDecimal needed, BigDecimal balance, String currency) {
        return "Số dư ví không đủ: cần " + Money.format(needed, currency) + ", hiện có " + Money.format(balance, currency)
                + ", thiếu " + Money.format(needed.subtract(balance), currency) + ".";
    }
}
