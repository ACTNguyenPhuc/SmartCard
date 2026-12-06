package com.smartresident.wallet.service;

import com.smartresident.admin.ConfigService;
import com.smartresident.audit.Audit;
import com.smartresident.db.Db;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.security.Session;
import com.smartresident.wallet.model.Money;
import com.smartresident.wallet.model.Receipt;
import com.smartresident.wallet.model.TopupResult;
import com.smartresident.wallet.model.TransactionRow;
import com.smartresident.wallet.model.WalletRow;
import com.smartresident.wallet.repo.Sql;
import com.smartresident.wallet.repo.TransactionRepository;
import com.smartresident.wallet.repo.WalletRepository;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.UUID;

/** Nạp tiền ví (FR-18). WALLET_TOPUP. Một DB transaction: khóa ví -> ghi TOPUP -> cập nhật số dư -> audit. */
public class TopupService {

    public static final String DEFAULT_METHOD = "Tiền mặt tại quầy";
    private static final long DEFAULT_MAX = 50_000_000L;

    /** Khóa idempotency mới cho một lần mở hộp thoại nạp tiền. */
    public static String newIdempotencyKey() { return "TOPUP-" + UUID.randomUUID(); }

    /**
     * @param idempotencyKey bắt buộc; trùng khóa (cùng ví, cùng số tiền) -> trả kết quả cũ với duplicate=true, không ghi lần hai.
     */
    public TopupResult topup(UUID walletId, BigDecimal amount, String method, String idempotencyKey) {
        Guard.require(Permission.WALLET_TOPUP);
        if (Sql.blank(idempotencyKey) || idempotencyKey.length() > 100) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Thiếu khóa chống trùng (idempotencyKey, tối đa 100 ký tự).");
        }
        String m = Sql.blank(method) ? DEFAULT_METHOD : method.trim();
        if (m.length() > 30) throw new AppException(ErrorCode.VALIDATION_ERROR, "Phương thức nạp tối đa 30 ký tự.");
        String key = idempotencyKey.trim();
        return Db.tx(c -> {
            WalletRow w = WalletService.require(c, walletId, true);   // khóa ví trước: tuần tự hóa và chặn double-click
            TransactionRow old = TransactionRepository.findByKey(c, key);
            if (old != null) {
                if (!old.walletId().equals(walletId) || !"TOPUP".equals(old.type())
                        || old.amount().compareTo(amount == null ? BigDecimal.ZERO : amount) != 0) {
                    throw new AppException(ErrorCode.CONFLICT, "Khóa chống trùng này đã được dùng cho một giao dịch khác.");
                }
                return new TopupResult(old, old.balanceAfter(), true, receipt(old, null));
            }
            BigDecimal amt = Money.normalize(amount, w.currency());
            long max = DEFAULT_MAX;
            String maxRaw = ConfigService.read(c, "wallet.max_topup_amount");
            try { if (maxRaw != null) max = Long.parseLong(maxRaw.trim()); } catch (NumberFormatException ignored) { /* mặc định */ }
            if (max > 0 && amt.compareTo(BigDecimal.valueOf(max)) > 0) {
                throw new AppException(ErrorCode.VALIDATION_ERROR, "Số tiền nạp vượt hạn mức " + Money.format(BigDecimal.valueOf(max), w.currency()) + " mỗi giao dịch.");
            }
            if (!w.active()) {
                throw new AppException(ErrorCode.INVALID_STATE, "Ví " + w.walletCode() + " không ở trạng thái ACTIVE (" + w.status() + ").");
            }
            BigDecimal after = w.balance().add(amt);
            Session s = Session.current();
            TransactionRow tx = TransactionRepository.insert(c, null, null, walletId, "TOPUP", "CREDIT", "APPROVED", amt, after, key,
                    null, null, null, null, m, null, null, s == null ? null : s.userId());
            WalletRepository.setBalance(c, walletId, after);
            Audit.logCritical(c, "WALLET_TOPUP", "WALLET", w.walletCode(), Audit.SUCCESS,
                    Sql.details("txCode", tx.txCode(), "amount", amt, "currency", w.currency(), "method", m, "balanceAfter", after));
            return new TopupResult(tx, after, false, receipt(tx, s == null ? null : s.fullName()));
        });
    }

    static Receipt receipt(TransactionRow t, String operator) {
        return new Receipt(t.txCode(), t.time(), t.type(), t.status(), t.walletCode(), t.residentName(), t.amount(), t.direction(),
                t.balanceAfter(), t.currency(), t.method(), t.note(), operator != null ? operator : t.createdBy());
    }
}
