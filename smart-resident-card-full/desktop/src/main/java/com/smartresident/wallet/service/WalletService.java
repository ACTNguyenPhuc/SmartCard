package com.smartresident.wallet.service;

import com.smartresident.admin.ConfigService;
import com.smartresident.audit.Audit;
import com.smartresident.db.Db;
import com.smartresident.db.Page;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.wallet.model.WalletRow;
import com.smartresident.wallet.repo.Sql;
import com.smartresident.wallet.repo.WalletRepository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Ví cư dân (FR-17). Xem: WALLET_VIEW; tạo/đổi trạng thái: WALLET_MANAGE. Số dư luôn bắt đầu 0; DB là nguồn số dư. */
public class WalletService {

    private static final Set<String> STATUSES = Set.of("ACTIVE", "SUSPENDED", "CLOSED");

    /** Tạo ví ACTIVE số dư 0. currency null = app_setting wallet.currency (mặc định VND). Đã có ví ACTIVE cùng tiền tệ -> CONFLICT. */
    public WalletRow createWallet(UUID residentId, String currency) {
        Guard.require(Permission.WALLET_MANAGE);
        if (residentId == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng chọn cư dân.");
        return Db.tx(c -> {
            String cur = currency == null || currency.isBlank() ? defaultCurrency(c) : currency.trim().toUpperCase();
            if (!cur.matches("[A-Z]{3}")) throw new AppException(ErrorCode.VALIDATION_ERROR, "Mã tiền tệ phải gồm 3 chữ cái (vd VND).");
            String status = null, name = null;
            try (PreparedStatement ps = c.prepareStatement("SELECT status, full_name FROM resident WHERE resident_id = ? FOR SHARE")) {
                ps.setObject(1, residentId);
                try (ResultSet rs = ps.executeQuery()) { if (rs.next()) { status = rs.getString(1); name = rs.getString(2); } }
            }
            if (status == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy cư dân.");
            if (!"ACTIVE".equals(status)) {
                throw new AppException(ErrorCode.INVALID_STATE, "Cư dân " + name + " không ở trạng thái ACTIVE (" + status + "), không thể tạo ví.");
            }
            WalletRow existing = WalletRepository.findActive(c, residentId, cur);
            if (existing != null) {
                throw new AppException(ErrorCode.CONFLICT, "Cư dân " + name + " đã có ví " + cur + " đang hoạt động (" + existing.walletCode() + ").");
            }
            UUID id;
            try {
                id = WalletRepository.insert(c, residentId, cur);
            } catch (SQLException e) {
                if ("23505".equals(e.getSQLState())) {
                    throw new AppException(ErrorCode.CONFLICT, "Cư dân " + name + " đã có ví " + cur + " đang hoạt động.", e);
                }
                throw e;
            }
            WalletRow w = WalletRepository.find(c, id, false);
            Audit.logCritical(c, "WALLET_CREATED", "WALLET", w.walletCode(), Audit.SUCCESS,
                    Sql.details("resident", w.residentCode(), "currency", cur));
            return w;
        });
    }

    public Page<WalletRow> search(String keyword, String status, int page, int pageSize) {
        Guard.require(Permission.WALLET_VIEW);
        int size = Page.clampSize(pageSize);
        int pg = Math.max(1, page);
        return Db.tx(c -> WalletRepository.search(c, keyword, status, pg, size));
    }

    public WalletRow get(UUID walletId) {
        Guard.require(Permission.WALLET_VIEW);
        return Db.tx(c -> require(c, walletId, false));
    }

    /** Ví của một cư dân (mọi trạng thái; ACTIVE trước). */
    public List<WalletRow> byResident(UUID residentId) {
        Guard.require(Permission.WALLET_VIEW);
        return Db.tx(c -> WalletRepository.byResident(c, residentId));
    }

    /** ACTIVE | SUSPENDED | CLOSED. CLOSED chỉ khi số dư 0 và không mở lại được. */
    public WalletRow setStatus(UUID walletId, String status) {
        Guard.require(Permission.WALLET_MANAGE);
        String st = status == null ? "" : status.trim().toUpperCase();
        if (!STATUSES.contains(st)) throw new AppException(ErrorCode.VALIDATION_ERROR, "Trạng thái ví phải là ACTIVE, SUSPENDED hoặc CLOSED.");
        return Db.tx(c -> {
            WalletRow w = require(c, walletId, true);
            if (w.status().equals(st)) return w;
            if ("CLOSED".equals(w.status())) throw new AppException(ErrorCode.INVALID_STATE, "Ví " + w.walletCode() + " đã đóng, không thể mở lại.");
            if ("CLOSED".equals(st) && w.balance().signum() != 0) {
                throw new AppException(ErrorCode.INVALID_STATE, "Ví " + w.walletCode() + " còn số dư " + w.balanceText() + ", không thể đóng.");
            }
            if ("ACTIVE".equals(st) && WalletRepository.findActive(c, w.residentId(), w.currency()) != null) {
                throw new AppException(ErrorCode.CONFLICT, "Cư dân đã có ví " + w.currency() + " ACTIVE khác.");
            }
            WalletRepository.setStatus(c, walletId, st);
            Audit.logCritical(c, "WALLET_STATUS_CHANGED", "WALLET", w.walletCode(), Audit.SUCCESS,
                    Sql.details("from", w.status(), "to", st));
            return WalletRepository.find(c, walletId, false);
        });
    }

    // ---- nội bộ ---------------------------------------------------------------------------------

    static WalletRow require(Connection c, UUID walletId, boolean lock) throws SQLException {
        if (walletId == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Thiếu mã ví.");
        WalletRow w = WalletRepository.find(c, walletId, lock);
        if (w == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy ví.");
        return w;
    }

    static String defaultCurrency(Connection c) throws SQLException {
        String v = ConfigService.read(c, "wallet.currency");
        return v == null || !v.trim().matches("[A-Za-z]{3}") ? "VND" : v.trim().toUpperCase();
    }
}
