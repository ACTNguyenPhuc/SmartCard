package com.smartresident.facility.repo;

import com.smartresident.db.Page;
import com.smartresident.facility.model.BookingDetail;
import com.smartresident.facility.model.BookingFilter;
import com.smartresident.facility.model.BookingRow;
import com.smartresident.facility.model.UsageRow;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Truy cập facility_booking. Người gọi quản lý transaction. */
public final class BookingRepository {
    private BookingRepository() {}

    /** Hàng booking thô (để kiểm tra nghiệp vụ trong transaction). */
    public record Raw(UUID bookingId, String code, UUID residentId, UUID facilityId, UUID slotId, LocalDateTime start,
                      LocalDateTime end, int peopleCount, String status) {}

    private static final String ROW_SELECT =
            "SELECT b.booking_id, b.booking_code, b.resident_id, r.resident_code, r.full_name, b.facility_id, f.facility_code, "
                    + "f.name, b.start_at, b.end_at, b.people_count, b.status, "
                    + "EXISTS (SELECT 1 FROM facility_usage u WHERE u.booking_id = b.booking_id) "
                    + "FROM facility_booking b JOIN resident r ON r.resident_id = b.resident_id "
                    + "JOIN facility f ON f.facility_id = b.facility_id";

    static BookingRow mapRow(ResultSet rs) throws SQLException {
        return new BookingRow(Sql.uuid(rs, 1), rs.getString(2), Sql.uuid(rs, 3), rs.getString(4), rs.getString(5),
                Sql.uuid(rs, 6), rs.getString(7), rs.getString(8), Sql.ts(rs, 9), Sql.ts(rs, 10), rs.getInt(11),
                rs.getString(12), rs.getBoolean(13));
    }

    public static BookingRow findRow(Connection c, UUID id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(ROW_SELECT + " WHERE b.booking_id = ?")) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? mapRow(rs) : null; }
        }
    }

    /** Đọc thô, tùy chọn khóa hàng. */
    public static Raw findRaw(Connection c, UUID id, boolean lock) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT booking_id, booking_code, resident_id, facility_id, slot_id, start_at, end_at, people_count, status "
                        + "FROM facility_booking WHERE booking_id = ?" + (lock ? " FOR UPDATE" : ""))) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new Raw(Sql.uuid(rs, 1), rs.getString(2), Sql.uuid(rs, 3), Sql.uuid(rs, 4), Sql.uuid(rs, 5),
                        Sql.ts(rs, 6), Sql.ts(rs, 7), rs.getInt(8), rs.getString(9)) : null;
            }
        }
    }

    public static Page<BookingRow> search(Connection c, BookingFilter f, int page, int size) throws SQLException {
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        BookingFilter flt = f == null ? BookingFilter.none() : f;
        if (flt.date() != null) {
            where.append(" AND b.start_at >= ? AND b.start_at < ?");
            args.add(flt.date().atStartOfDay());
            args.add(flt.date().plusDays(1).atStartOfDay());
        }
        if (flt.facilityId() != null) { where.append(" AND b.facility_id = ?"); args.add(flt.facilityId()); }
        if (!Sql.blank(flt.status())) { where.append(" AND b.status = ?"); args.add(flt.status().trim().toUpperCase()); }
        if (flt.residentId() != null) { where.append(" AND b.resident_id = ?"); args.add(flt.residentId()); }
        if (!Sql.blank(flt.keyword())) {
            where.append(" AND (b.booking_code ILIKE ? ESCAPE '\\' OR r.full_name ILIKE ? ESCAPE '\\' OR r.resident_code ILIKE ? ESCAPE '\\')");
            String k = Sql.like(flt.keyword());
            args.add(k); args.add(k); args.add(k);
        }
        int total;
        try (PreparedStatement ps = c.prepareStatement("SELECT count(*) FROM facility_booking b JOIN resident r ON r.resident_id = b.resident_id"
                + " JOIN facility f ON f.facility_id = b.facility_id" + where)) {
            Sql.bind(ps, args, 1);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); total = rs.getInt(1); }
        }
        String order = flt.date() != null ? " ORDER BY b.start_at, b.booking_code" : " ORDER BY b.start_at DESC, b.booking_code DESC";
        List<BookingRow> items = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(ROW_SELECT + where + order + " LIMIT ? OFFSET ?")) {
            int i = Sql.bind(ps, args, 1);
            ps.setInt(i++, size);
            ps.setInt(i, Page.offset(page, size));
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) items.add(mapRow(rs)); }
        }
        return new Page<>(items, total, page, size);
    }

    /** Thêm booking; trả về id (booking_code do DB sinh). */
    public static UUID insert(Connection c, UUID residentId, UUID facilityId, UUID slotId, LocalDateTime start,
                              LocalDateTime end, int people, String status, String note, UUID createdBy) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO facility_booking(resident_id, facility_id, slot_id, start_at, end_at, people_count, status, note, created_by) "
                        + "VALUES (?,?,?,?,?,?,?,?,?) RETURNING booking_id")) {
            ps.setObject(1, residentId);
            ps.setObject(2, facilityId);
            Sql.setUuid(ps, 3, slotId);
            ps.setTimestamp(4, java.sql.Timestamp.valueOf(start));
            ps.setTimestamp(5, java.sql.Timestamp.valueOf(end));
            ps.setInt(6, people);
            ps.setString(7, status);
            ps.setString(8, note);
            Sql.setUuid(ps, 9, createdBy);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return Sql.uuid(rs, 1); }
        }
    }

    public static int bookedPeople(Connection c, UUID facilityId, LocalDateTime start, LocalDateTime end) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT facility_booked_people(?, ?, ?)")) {
            ps.setObject(1, facilityId);
            ps.setTimestamp(2, java.sql.Timestamp.valueOf(start));
            ps.setTimestamp(3, java.sql.Timestamp.valueOf(end));
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return rs.getInt(1); }
        }
    }

    /** Cư dân đã có booking PENDING/CONFIRMED trùng giờ ở tiện ích này? */
    public static boolean residentOverlap(Connection c, UUID residentId, UUID facilityId, LocalDateTime start, LocalDateTime end)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM facility_booking WHERE resident_id=? AND facility_id=? AND status IN ('PENDING','CONFIRMED') "
                        + "AND start_at < ? AND end_at > ? LIMIT 1")) {
            ps.setObject(1, residentId);
            ps.setObject(2, facilityId);
            ps.setTimestamp(3, java.sql.Timestamp.valueOf(end));
            ps.setTimestamp(4, java.sql.Timestamp.valueOf(start));
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }

    public static void confirm(Connection c, UUID id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE facility_booking SET status='CONFIRMED' WHERE booking_id=?")) {
            ps.setObject(1, id);
            ps.executeUpdate();
        }
    }

    public static void cancel(Connection c, UUID id, String reason, UUID by) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE facility_booking SET status='CANCELLED', cancel_reason=?, cancelled_at=now(), cancelled_by=? WHERE booking_id=?")) {
            ps.setString(1, reason);
            Sql.setUuid(ps, 2, by);
            ps.setObject(3, id);
            ps.executeUpdate();
        }
    }

    public static void complete(Connection c, UUID id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE facility_booking SET status='COMPLETED' WHERE booking_id=? AND status IN ('PENDING','CONFIRMED')")) {
            ps.setObject(1, id);
            ps.executeUpdate();
        }
    }

    public static BookingDetail detail(Connection c, UUID id) throws SQLException {
        BookingRow row = findRow(c, id);
        if (row == null) return null;
        String note, cancelReason, cancelledBy, createdBy;
        LocalDateTime cancelledAt, createdAt;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT b.note, b.cancel_reason, b.cancelled_at, cu.full_name, au.full_name, b.created_at "
                        + "FROM facility_booking b LEFT JOIN app_user cu ON cu.user_id = b.cancelled_by "
                        + "LEFT JOIN app_user au ON au.user_id = b.created_by WHERE b.booking_id = ?")) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                note = rs.getString(1); cancelReason = rs.getString(2); cancelledAt = Sql.ts(rs, 3);
                cancelledBy = rs.getString(4); createdBy = rs.getString(5); createdAt = Sql.ts(rs, 6);
            }
        }
        String cardNumber = null, cardStatus = null;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT card_number, status FROM resident_card WHERE resident_id = ? "
                        + "ORDER BY CASE status WHEN 'ACTIVE' THEN 0 WHEN 'BLOCKED' THEN 1 ELSE 2 END, created_at DESC LIMIT 1")) {
            ps.setObject(1, row.residentId());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) { cardNumber = rs.getString(1); cardStatus = rs.getString(2); }
            }
        }
        UsageRow usage = UsageRepository.findByBooking(c, id);
        return new BookingDetail(row, note, cancelReason, cancelledAt, cancelledBy, createdBy, createdAt, cardNumber, cardStatus, usage);
    }
}
