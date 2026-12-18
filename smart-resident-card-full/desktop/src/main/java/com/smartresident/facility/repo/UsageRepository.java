package com.smartresident.facility.repo;

import com.smartresident.db.Page;
import com.smartresident.facility.model.UsageFilter;
import com.smartresident.facility.model.UsageRow;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Truy cập facility_usage. Người gọi quản lý transaction. */
public final class UsageRepository {
    private UsageRepository() {}

    private static final String SELECT =
            "SELECT u.usage_id, u.booking_id, b.booking_code, u.resident_id, r.resident_code, r.full_name, u.facility_id, "
                    + "f.facility_code, f.name, rc.card_number, u.check_in_at, u.check_out_at, u.is_override, u.override_reason, "
                    + "cu.full_name, ou.full_name, u.fee_charged, wt.tx_code "
                    + "FROM facility_usage u JOIN resident r ON r.resident_id = u.resident_id "
                    + "JOIN facility f ON f.facility_id = u.facility_id "
                    + "LEFT JOIN facility_booking b ON b.booking_id = u.booking_id "
                    + "LEFT JOIN resident_card rc ON rc.card_id = u.card_id "
                    + "LEFT JOIN app_user cu ON cu.user_id = u.checked_by "
                    + "LEFT JOIN app_user ou ON ou.user_id = u.checked_out_by "
                    + "LEFT JOIN wallet_transaction wt ON wt.transaction_id = u.wallet_transaction_id";

    private static UsageRow map(ResultSet rs) throws SQLException {
        return new UsageRow(Sql.uuid(rs, 1), Sql.uuid(rs, 2), rs.getString(3), Sql.uuid(rs, 4), rs.getString(5), rs.getString(6),
                Sql.uuid(rs, 7), rs.getString(8), rs.getString(9), rs.getString(10), Sql.ts(rs, 11), Sql.ts(rs, 12),
                rs.getBoolean(13), rs.getString(14), rs.getString(15), rs.getString(16), rs.getBigDecimal(17), rs.getString(18));
    }

    public static UsageRow find(Connection c, UUID usageId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(SELECT + " WHERE u.usage_id = ?")) {
            ps.setObject(1, usageId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? map(rs) : null; }
        }
    }

    /** Lượt đã ghi nhận bằng đúng bằng chứng chữ ký này (idempotency khi gửi lại), hoặc null. */
    public static UsageRow findBySignature(Connection c, UUID signatureId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(SELECT + " WHERE u.signature_id = ?")) {
            ps.setObject(1, signatureId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? map(rs) : null; }
        }
    }

    public static UsageRow findByBooking(Connection c, UUID bookingId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(SELECT + " WHERE u.booking_id = ?")) {
            ps.setObject(1, bookingId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? map(rs) : null; }
        }
    }

    public static Page<UsageRow> search(Connection c, UsageFilter f, int page, int size) throws SQLException {
        UsageFilter flt = f == null ? UsageFilter.none() : f;
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (flt.facilityId() != null) { where.append(" AND u.facility_id = ?"); args.add(flt.facilityId()); }
        if (flt.residentId() != null) { where.append(" AND u.resident_id = ?"); args.add(flt.residentId()); }
        if (flt.from() != null) { where.append(" AND u.check_in_at >= ?"); args.add(flt.from().atStartOfDay()); }
        if (flt.to() != null) { where.append(" AND u.check_in_at < ?"); args.add(flt.to().plusDays(1).atStartOfDay()); }
        if (flt.openOnly()) where.append(" AND u.check_out_at IS NULL");
        if (flt.overrideOnly()) where.append(" AND u.is_override");
        int total;
        try (PreparedStatement ps = c.prepareStatement("SELECT count(*) FROM facility_usage u" + where)) {
            Sql.bind(ps, args, 1);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); total = rs.getInt(1); }
        }
        List<UsageRow> items = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(SELECT + where + " ORDER BY u.check_in_at DESC LIMIT ? OFFSET ?")) {
            int i = Sql.bind(ps, args, 1);
            ps.setInt(i++, size);
            ps.setInt(i, Page.offset(page, size));
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) items.add(map(rs)); }
        }
        return new Page<>(items, total, page, size);
    }

    /** Số lượt đang mở của tiện ích. */
    public static int openCount(Connection c, UUID facilityId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT count(*) FROM facility_usage WHERE facility_id=? AND check_out_at IS NULL")) {
            ps.setObject(1, facilityId);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return rs.getInt(1); }
        }
    }

    public static boolean hasOpen(Connection c, UUID residentId, UUID facilityId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM facility_usage WHERE resident_id=? AND facility_id=? AND check_out_at IS NULL")) {
            ps.setObject(1, residentId);
            ps.setObject(2, facilityId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }

    public static UUID insert(Connection c, UUID bookingId, UUID residentId, UUID facilityId, UUID cardId, UUID signatureId,
                              boolean override, String overrideReason, UUID checkedBy) throws SQLException {
        return insert(c, null, bookingId, residentId, facilityId, cardId, signatureId, override, overrideReason, checkedBy,
                BigDecimal.ZERO, null);
    }

    /** usageId null = DB sinh; có phí: usageId = transaction_id đã ký, feeCharged/walletTxId = bút toán ví. */
    public static UUID insert(Connection c, UUID usageId, UUID bookingId, UUID residentId, UUID facilityId, UUID cardId,
                              UUID signatureId, boolean override, String overrideReason, UUID checkedBy, BigDecimal feeCharged,
                              UUID walletTxId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO facility_usage(usage_id, booking_id, resident_id, facility_id, card_id, signature_id, is_override, "
                        + "override_reason, checked_by, fee_charged, wallet_transaction_id) "
                        + "VALUES (COALESCE(?, gen_random_uuid()),?,?,?,?,?,?,?,?,?,?) RETURNING usage_id")) {
            Sql.setUuid(ps, 1, usageId);
            Sql.setUuid(ps, 2, bookingId);
            ps.setObject(3, residentId);
            ps.setObject(4, facilityId);
            Sql.setUuid(ps, 5, cardId);
            Sql.setUuid(ps, 6, signatureId);
            ps.setBoolean(7, override);
            ps.setString(8, overrideReason);
            Sql.setUuid(ps, 9, checkedBy);
            ps.setBigDecimal(10, feeCharged == null ? BigDecimal.ZERO : feeCharged);
            Sql.setUuid(ps, 11, walletTxId);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return Sql.uuid(rs, 1); }
        }
    }

    /** Khóa hàng lượt sử dụng; trả về {booking_id, check_out_at != null}. */
    public record Lock(UUID bookingId, boolean closed) {}

    public static Lock lock(Connection c, UUID usageId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT booking_id, check_out_at FROM facility_usage WHERE usage_id=? FOR UPDATE")) {
            ps.setObject(1, usageId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new Lock(Sql.uuid(rs, 1), rs.getTimestamp(2) != null) : null;
            }
        }
    }

    public static void checkOut(Connection c, UUID usageId, UUID by) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE facility_usage SET check_out_at = greatest(now(), check_in_at), checked_out_by = ? WHERE usage_id = ?")) {
            Sql.setUuid(ps, 1, by);
            ps.setObject(2, usageId);
            ps.executeUpdate();
        }
    }

    /**
     * Bằng chứng xác thực chưa dùng: signature_record VERIFIED mới nhất của thẻ cho thao tác FACILITY_CHECKIN mà chưa gắn
     * vào lượt sử dụng nào (một xác thực chỉ dùng cho một check-in). Giới hạn 10 phút gần nhất.
     */
    public static UUID unusedCheckInSignature(Connection c, UUID cardId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT s.signature_id FROM signature_record s WHERE s.card_id = ? AND s.operation = 'FACILITY_CHECKIN' "
                        + "AND s.verify_status = 'VERIFIED' AND s.created_at > now() - interval '10 minutes' "
                        + "AND NOT EXISTS (SELECT 1 FROM facility_usage u WHERE u.signature_id = s.signature_id) "
                        + "ORDER BY s.created_at DESC LIMIT 1")) {
            ps.setObject(1, cardId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? Sql.uuid(rs, 1) : null; }
        }
    }
}
