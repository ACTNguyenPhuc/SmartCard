package com.smartresident.wallet.repo;

import com.smartresident.db.Page;
import com.smartresident.wallet.model.WalletRow;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Truy cập wallet_account. Người gọi quản lý transaction. */
public final class WalletRepository {
    private WalletRepository() {}

    private static final String SELECT =
            "SELECT w.wallet_id, w.wallet_code, w.resident_id, r.resident_code, r.full_name, a.apartment_code, w.balance, "
                    + "w.currency, w.status, w.created_at, w.updated_at FROM wallet_account w "
                    + "JOIN resident r ON r.resident_id = w.resident_id LEFT JOIN apartment a ON a.apartment_id = r.apartment_id";

    private static WalletRow map(ResultSet rs) throws SQLException {
        return new WalletRow(Sql.uuid(rs, 1), rs.getString(2), Sql.uuid(rs, 3), rs.getString(4), rs.getString(5), rs.getString(6),
                rs.getBigDecimal(7), rs.getString(8).trim(), rs.getString(9), Sql.ts(rs, 10), Sql.ts(rs, 11));
    }

    /** Đọc ví; lock=true: SELECT ... FOR UPDATE (khóa hàng ví). */
    public static WalletRow find(Connection c, UUID walletId, boolean lock) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(SELECT + " WHERE w.wallet_id = ?" + (lock ? " FOR UPDATE OF w" : ""))) {
            ps.setObject(1, walletId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? map(rs) : null; }
        }
    }

    public static List<WalletRow> byResident(Connection c, UUID residentId) throws SQLException {
        List<WalletRow> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(SELECT + " WHERE w.resident_id = ? ORDER BY w.status, w.created_at")) {
            ps.setObject(1, residentId);
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) out.add(map(rs)); }
        }
        return out;
    }

    public static WalletRow findActive(Connection c, UUID residentId, String currency) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(SELECT + " WHERE w.resident_id = ? AND w.currency = ? AND w.status = 'ACTIVE'")) {
            ps.setObject(1, residentId);
            ps.setString(2, currency);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? map(rs) : null; }
        }
    }

    public static UUID insert(Connection c, UUID residentId, String currency) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO wallet_account(resident_id, currency, balance, status) VALUES (?,?,0,'ACTIVE') RETURNING wallet_id")) {
            ps.setObject(1, residentId);
            ps.setString(2, currency);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return Sql.uuid(rs, 1); }
        }
    }

    public static void setStatus(Connection c, UUID walletId, String status) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE wallet_account SET status = ? WHERE wallet_id = ?")) {
            ps.setString(1, status);
            ps.setObject(2, walletId);
            ps.executeUpdate();
        }
    }

    public static void setBalance(Connection c, UUID walletId, BigDecimal balance) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE wallet_account SET balance = ? WHERE wallet_id = ?")) {
            ps.setBigDecimal(1, balance);
            ps.setObject(2, walletId);
            ps.executeUpdate();
        }
    }

    public static Page<WalletRow> search(Connection c, String keyword, String status, int page, int size) throws SQLException {
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (!Sql.blank(keyword)) {
            where.append(" AND (w.wallet_code ILIKE ? ESCAPE '\\' OR r.full_name ILIKE ? ESCAPE '\\' OR r.resident_code ILIKE ? ESCAPE '\\')");
            String k = Sql.like(keyword);
            args.add(k); args.add(k); args.add(k);
        }
        if (!Sql.blank(status)) { where.append(" AND w.status = ?"); args.add(status.trim().toUpperCase()); }
        int total;
        try (PreparedStatement ps = c.prepareStatement("SELECT count(*) FROM wallet_account w JOIN resident r ON r.resident_id = w.resident_id" + where)) {
            Sql.bind(ps, args, 1);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); total = rs.getInt(1); }
        }
        List<WalletRow> items = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(SELECT + where + " ORDER BY w.wallet_code LIMIT ? OFFSET ?")) {
            int i = Sql.bind(ps, args, 1);
            ps.setInt(i++, size);
            ps.setInt(i, Page.offset(page, size));
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) items.add(map(rs)); }
        }
        return new Page<>(items, total, page, size);
    }
}
