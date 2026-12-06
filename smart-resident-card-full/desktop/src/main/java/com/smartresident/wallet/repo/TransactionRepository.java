package com.smartresident.wallet.repo;

import com.smartresident.db.Page;
import com.smartresident.wallet.model.Reconciliation;
import com.smartresident.wallet.model.TransactionFilter;
import com.smartresident.wallet.model.TransactionRow;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/** Truy cập wallet_transaction (sổ bất biến: chỉ INSERT và SELECT) và v_wallet_reconciliation. */
public final class TransactionRepository {
    private TransactionRepository() {}

    private static final String SELECT =
            "SELECT t.transaction_id, t.tx_code, t.created_at, t.wallet_id, w.wallet_code, w.resident_id, r.full_name, t.type, "
                    + "t.direction, t.amount, w.currency, t.status, t.balance_after, t.method, t.merchant_ref, t.reference_id, t.note, "
                    + "t.signature_id, t.card_id, rc.card_number, t.reverses_transaction_id, o.tx_code, "
                    + "EXISTS (SELECT 1 FROM wallet_transaction x WHERE x.reverses_transaction_id = t.transaction_id "
                    + "AND x.status IN ('PENDING','APPROVED','REVERSED')), u.full_name "
                    + "FROM wallet_transaction t JOIN wallet_account w ON w.wallet_id = t.wallet_id "
                    + "JOIN resident r ON r.resident_id = w.resident_id "
                    + "LEFT JOIN resident_card rc ON rc.card_id = t.card_id "
                    + "LEFT JOIN wallet_transaction o ON o.transaction_id = t.reverses_transaction_id "
                    + "LEFT JOIN app_user u ON u.user_id = t.created_by";

    private static TransactionRow map(ResultSet rs) throws SQLException {
        return new TransactionRow(Sql.uuid(rs, 1), rs.getString(2), Sql.ts(rs, 3), Sql.uuid(rs, 4), rs.getString(5), Sql.uuid(rs, 6),
                rs.getString(7), rs.getString(8), rs.getString(9), rs.getBigDecimal(10), rs.getString(11).trim(), rs.getString(12),
                rs.getBigDecimal(13), rs.getString(14), rs.getString(15), rs.getString(16), rs.getString(17), Sql.uuid(rs, 18),
                Sql.uuid(rs, 19), rs.getString(20), Sql.uuid(rs, 21), rs.getString(22), rs.getBoolean(23), rs.getString(24));
    }

    public static TransactionRow find(Connection c, UUID id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(SELECT + " WHERE t.transaction_id = ?")) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? map(rs) : null; }
        }
    }

    public static TransactionRow findByKey(Connection c, String idempotencyKey) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(SELECT + " WHERE t.idempotency_key = ?")) {
            ps.setString(1, idempotencyKey);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? map(rs) : null; }
        }
    }

    /** Giao dịch đảo (chưa bị từ chối) của một giao dịch, hoặc null. */
    public static TransactionRow findReversalOf(Connection c, UUID originalId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(SELECT + " WHERE t.reverses_transaction_id = ? AND t.status IN ('PENDING','APPROVED','REVERSED')")) {
            ps.setObject(1, originalId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? map(rs) : null; }
        }
    }

    /** Cấp trước mã GD (TX-xxxxx) để hiện ở hộp thoại xác nhận. */
    public static String nextTxCode(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT next_tx_code()"); ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getString(1);
        }
    }

    /** INSERT một giao dịch ở TRẠNG THÁI CUỐI (sổ bất biến). txId/txCode null = để DB sinh. */
    public static TransactionRow insert(Connection c, UUID txId, String txCode, UUID walletId, String type, String direction,
                                        String status, BigDecimal amount, BigDecimal balanceAfter, String idempotencyKey,
                                        String referenceId, UUID signatureId, UUID cardId, String merchantRef, String method,
                                        String note, UUID reversesId, UUID createdBy) throws SQLException {
        UUID id;
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO wallet_transaction(transaction_id, tx_code, wallet_id, type, direction, status, amount, balance_after, "
                        + "idempotency_key, reference_id, signature_id, card_id, merchant_ref, method, note, reverses_transaction_id, created_by) "
                        + "VALUES (COALESCE(?, gen_random_uuid()), COALESCE(?, next_tx_code()), ?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) RETURNING transaction_id")) {
            int i = 1;
            Sql.setUuid(ps, i++, txId);
            ps.setString(i++, txCode);
            ps.setObject(i++, walletId);
            ps.setString(i++, type);
            ps.setString(i++, direction);
            ps.setString(i++, status);
            ps.setBigDecimal(i++, amount);
            ps.setBigDecimal(i++, balanceAfter);
            ps.setString(i++, idempotencyKey);
            ps.setString(i++, referenceId);
            Sql.setUuid(ps, i++, signatureId);
            Sql.setUuid(ps, i++, cardId);
            ps.setString(i++, merchantRef);
            ps.setString(i++, method);
            ps.setString(i++, note);
            Sql.setUuid(ps, i++, reversesId);
            Sql.setUuid(ps, i, createdBy);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); id = Sql.uuid(rs, 1); }
        }
        return find(c, id);
    }

    /** WHERE + tham số cho bộ lọc. */
    private static String where(TransactionFilter f, List<Object> args) {
        StringBuilder w = new StringBuilder(" WHERE 1=1");
        if (f.walletId() != null) { w.append(" AND t.wallet_id = ?"); args.add(f.walletId()); }
        if (f.residentId() != null) { w.append(" AND w.resident_id = ?"); args.add(f.residentId()); }
        if (!Sql.blank(f.type())) { w.append(" AND t.type = ?"); args.add(f.type().trim().toUpperCase()); }
        if (!Sql.blank(f.status())) { w.append(" AND t.status = ?"); args.add(f.status().trim().toUpperCase()); }
        if (f.from() != null) { w.append(" AND t.created_at >= ?"); args.add(f.from().atStartOfDay()); }
        if (f.to() != null) { w.append(" AND t.created_at < ?"); args.add(f.to().plusDays(1).atStartOfDay()); }
        if (!Sql.blank(f.keyword())) {
            w.append(" AND (t.tx_code ILIKE ? ESCAPE '\\' OR w.wallet_code ILIKE ? ESCAPE '\\' OR r.full_name ILIKE ? ESCAPE '\\' OR r.resident_code ILIKE ? ESCAPE '\\')");
            String k = Sql.like(f.keyword());
            args.add(k); args.add(k); args.add(k); args.add(k);
        }
        return w.toString();
    }

    public static Page<TransactionRow> search(Connection c, TransactionFilter f, int page, int size) throws SQLException {
        List<Object> args = new ArrayList<>();
        String where = where(f, args);
        int total;
        try (PreparedStatement ps = c.prepareStatement("SELECT count(*) FROM wallet_transaction t JOIN wallet_account w ON w.wallet_id = t.wallet_id "
                + "JOIN resident r ON r.resident_id = w.resident_id" + where)) {
            Sql.bind(ps, args, 1);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); total = rs.getInt(1); }
        }
        List<TransactionRow> items = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(SELECT + where + " ORDER BY t.created_at DESC, t.tx_code DESC LIMIT ? OFFSET ?")) {
            int i = Sql.bind(ps, args, 1);
            ps.setInt(i++, size);
            ps.setInt(i, Page.offset(page, size));
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) items.add(map(rs)); }
        }
        return new Page<>(items, total, page, size);
    }

    /** Duyệt toàn bộ kết quả lọc (xuất CSV), tối đa limit dòng. */
    public static int scan(Connection c, TransactionFilter f, int limit, Consumer<TransactionRow> sink) throws SQLException {
        List<Object> args = new ArrayList<>();
        String where = where(f, args);
        int n = 0;
        try (PreparedStatement ps = c.prepareStatement(SELECT + where + " ORDER BY t.created_at DESC, t.tx_code DESC LIMIT ?")) {
            int i = Sql.bind(ps, args, 1);
            ps.setInt(i, limit);
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) { sink.accept(map(rs)); n++; } }
        }
        return n;
    }

    public static Reconciliation reconciliation(Connection c) throws SQLException {
        List<Reconciliation.Row> bad = new ArrayList<>();
        int count;
        BigDecimal bal, led, diff;
        try (PreparedStatement ps = c.prepareStatement("SELECT count(*), COALESCE(sum(balance),0), COALESCE(sum(ledger_sum),0), COALESCE(sum(diff),0) "
                + "FROM v_wallet_reconciliation"); ResultSet rs = ps.executeQuery()) {
            rs.next();
            count = rs.getInt(1); bal = rs.getBigDecimal(2); led = rs.getBigDecimal(3); diff = rs.getBigDecimal(4);
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT v.wallet_id, v.wallet_code, v.resident_id, r.full_name, v.currency, v.status, v.balance, v.ledger_sum, v.diff "
                        + "FROM v_wallet_reconciliation v JOIN resident r ON r.resident_id = v.resident_id WHERE v.diff <> 0 ORDER BY v.wallet_code");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                bad.add(new Reconciliation.Row(Sql.uuid(rs, 1), rs.getString(2), Sql.uuid(rs, 3), rs.getString(4), rs.getString(5).trim(),
                        rs.getString(6), rs.getBigDecimal(7), rs.getBigDecimal(8), rs.getBigDecimal(9)));
            }
        }
        return new Reconciliation(count, bad, bal, led, diff);
    }
}
