package com.smartresident.wallet.service;

import com.smartresident.admin.ConfigService;
import com.smartresident.audit.Audit;
import com.smartresident.db.Db;
import com.smartresident.db.Page;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.security.Session;
import com.smartresident.wallet.model.Receipt;
import com.smartresident.wallet.model.Reconciliation;
import com.smartresident.wallet.model.TransactionFilter;
import com.smartresident.wallet.model.TransactionRow;
import com.smartresident.wallet.model.WalletRow;
import com.smartresident.wallet.repo.Sql;
import com.smartresident.wallet.repo.TransactionRepository;
import com.smartresident.wallet.repo.WalletRepository;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/**
 * Tra cứu sổ giao dịch, đảo giao dịch và đối soát (FR-20). Xem/đối soát/xuất: WALLET_VIEW hoặc FINANCE_REPORT;
 * đảo: WALLET_REVERSE. Sổ bất biến: không UPDATE/DELETE; sai sót xử lý bằng giao dịch REVERSAL đối ứng.
 */
public class LedgerService {

    private static final int EXPORT_LIMIT = 100_000;
    private static final DateTimeFormatter CSV_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    public Page<TransactionRow> searchTransactions(TransactionFilter filter, int page, int pageSize) {
        Guard.requireAny(Permission.WALLET_VIEW, Permission.FINANCE_REPORT);
        TransactionFilter f = filter == null ? new TransactionFilter(null, null, null, null, null, null, null) : filter;
        int size = Page.clampSize(pageSize);
        int pg = Math.max(1, page);
        return Db.tx(c -> {
            checkBreadth(c, f);
            return TransactionRepository.search(c, f, pg, size);
        });
    }

    public TransactionRow get(UUID transactionId) {
        Guard.requireAny(Permission.WALLET_VIEW, Permission.FINANCE_REPORT);
        return Db.tx(c -> require(c, transactionId));
    }

    /** Biên nhận in được của một giao dịch. */
    public Receipt receipt(UUID transactionId) {
        Guard.requireAny(Permission.WALLET_VIEW, Permission.FINANCE_REPORT);
        return Db.tx(c -> {
            TransactionRow t = require(c, transactionId);
            return TopupService.receipt(t, null);
        });
    }

    /**
     * Đảo một giao dịch APPROVED bằng giao dịch REVERSAL đối ứng (PAYMENT -> cộng lại; TOPUP -> trừ đi, số dư không được âm).
     * Không UPDATE giao dịch gốc; mỗi giao dịch chỉ đảo một lần; không đảo giao dịch đảo.
     */
    public TransactionRow reverse(UUID transactionId, String reason) {
        Guard.require(Permission.WALLET_REVERSE);
        if (transactionId == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Thiếu mã giao dịch cần đảo.");
        if (Sql.blank(reason) || reason.trim().length() < 3) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng nhập lý do đảo giao dịch.");
        }
        String why = reason.trim();
        return Db.tx(c -> {
            TransactionRow first = require(c, transactionId);
            WalletRow w = WalletService.require(c, first.walletId(), true);        // khóa ví trước
            TransactionRow orig = require(c, transactionId);                       // đọc lại sau khi khóa
            if ("REVERSAL".equals(orig.type())) {
                throw new AppException(ErrorCode.INVALID_STATE, "Không thể đảo một giao dịch đảo (" + orig.txCode() + ").");
            }
            if (!"APPROVED".equals(orig.status())) {
                throw new AppException(ErrorCode.INVALID_STATE, "Chỉ đảo được giao dịch APPROVED (" + orig.txCode() + " đang " + orig.status() + ").");
            }
            TransactionRow prior = TransactionRepository.findReversalOf(c, transactionId);
            if (prior != null) {
                throw new AppException(ErrorCode.CONFLICT, "Giao dịch " + orig.txCode() + " đã được đảo (" + prior.txCode() + ").");
            }
            if ("CLOSED".equals(w.status())) {
                throw new AppException(ErrorCode.INVALID_STATE, "Ví " + w.walletCode() + " đã đóng, không thể đảo giao dịch.");
            }
            boolean credit = "DEBIT".equals(orig.direction());   // đảo khoản trừ -> cộng lại
            BigDecimal after = credit ? w.balance().add(orig.amount()) : w.balance().subtract(orig.amount());
            if (after.signum() < 0) {
                throw new AppException(ErrorCode.INSUFFICIENT_BALANCE,
                        "Không thể đảo " + orig.txCode() + ": số dư ví sẽ âm (số dư hiện tại " + w.balanceText() + ").");
            }
            Session s = Session.current();
            TransactionRow rev = TransactionRepository.insert(c, null, null, w.walletId(), "REVERSAL", credit ? "CREDIT" : "DEBIT",
                    "REVERSED", orig.amount(), after, "REV-" + orig.transactionId(), orig.txCode(), null, orig.cardId(),
                    orig.merchantRef(), null, why, orig.transactionId(), s == null ? null : s.userId());
            WalletRepository.setBalance(c, w.walletId(), after);
            Audit.logCritical(c, "WALLET_REVERSAL", "WALLET", w.walletCode(), Audit.SUCCESS,
                    Sql.details("txCode", rev.txCode(), "reverses", orig.txCode(), "amount", orig.amount(), "reason", why,
                            "balanceAfter", after));
            return rev;
        });
    }

    /** Đối soát toàn hệ thống: ví lệch (diff != 0) + tổng. Ghi audit khi phát hiện lệch. */
    public Reconciliation reconciliation() {
        Guard.requireAny(Permission.FINANCE_REPORT, Permission.WALLET_VIEW);
        Reconciliation r = Db.tx(TransactionRepository::reconciliation);
        if (!r.ok()) {
            Audit.log("WALLET_RECONCILIATION_MISMATCH", "WALLET", null, Audit.FAILURE,
                    Sql.details("mismatchedWallets", r.mismatches().size(), "totalDiff", r.totalDiff()));
        }
        return r;
    }

    /** Xuất CSV (UTF-8, có BOM nếu ghi ra file) theo bộ lọc; trả về số dòng. Cùng quy tắc "lọc quá rộng" như tra cứu. */
    public int exportCsv(TransactionFilter filter, Writer out) {
        Guard.requireAny(Permission.FINANCE_REPORT, Permission.WALLET_VIEW);
        TransactionFilter f = filter == null ? new TransactionFilter(null, null, null, null, null, null, null) : filter;
        int n = Db.tx(c -> {
            checkBreadth(c, f);
            try {
                out.write("Mã GD,Thời gian,Mã ví,Cư dân,Loại,Số tiền,Tiền tệ,Số dư sau,Trạng thái,Phương thức,Merchant,Nội dung\r\n");
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return TransactionRepository.scan(c, f, EXPORT_LIMIT, t -> {
                try {
                    out.write(String.join(",", cell(t.txCode()), cell(CSV_TIME.format(t.time())), cell(t.walletCode()),
                            cell(t.residentName()), cell(t.type()), t.signedAmount().toPlainString(), cell(t.currency()),
                            t.balanceAfter().toPlainString(), cell(t.status()), cell(t.method()), cell(t.merchantRef()),
                            cell(t.note())) + "\r\n");
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        });
        try {
            out.flush();
        } catch (IOException e) {
            throw new AppException(ErrorCode.INTERNAL_ERROR, "Không ghi được tệp xuất.", e);
        }
        Audit.log("WALLET_EXPORT", "WALLET", null, Audit.SUCCESS, Sql.details("rows", n));
        return n;
    }

    public int exportCsv(TransactionFilter filter, Path file) {
        try (Writer w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            w.write('﻿');
            return exportCsv(filter, w);
        } catch (IOException e) {
            throw new AppException(ErrorCode.INTERNAL_ERROR, "Không ghi được tệp xuất CSV.", e);
        } catch (UncheckedIOException e) {
            throw new AppException(ErrorCode.INTERNAL_ERROR, "Không ghi được tệp xuất CSV.", e);
        }
    }

    // ---- nội bộ ---------------------------------------------------------------------------------

    private static TransactionRow require(Connection c, UUID id) throws SQLException {
        if (id == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Thiếu mã giao dịch.");
        TransactionRow t = TransactionRepository.find(c, id);
        if (t == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy giao dịch.");
        return t;
    }

    /** Lọc quá rộng: không có điều kiện thu hẹp nào và khoảng ngày thiếu/vượt report.max_range_days -> VALIDATION_ERROR. */
    private static void checkBreadth(Connection c, TransactionFilter f) throws SQLException {
        boolean narrow = f.walletId() != null || f.residentId() != null || !Sql.blank(f.type()) || !Sql.blank(f.status())
                || !Sql.blank(f.keyword());
        if (narrow) return;
        int max = ConfigService.readInt(c, "report.max_range_days", 366);
        if (f.from() == null || f.to() == null || ChronoUnit.DAYS.between(f.from(), f.to()) + 1 > max) {
            throw new AppException(ErrorCode.VALIDATION_ERROR,
                    "Bộ lọc quá rộng: vui lòng chọn ví/cư dân/loại/trạng thái hoặc khoảng thời gian tối đa " + max + " ngày (yêu cầu thêm điều kiện).");
        }
    }

    /** CSV an toàn: bọc nháy kép, chống công thức Excel (=,+,-,@ ở đầu chuỗi văn bản). */
    private static String cell(String s) {
        if (s == null) return "";
        String v = s;
        if (!v.isEmpty() && "=+-@\t\r".indexOf(v.charAt(0)) >= 0) v = "'" + v;
        return "\"" + v.replace("\"", "\"\"") + "\"";
    }
}
