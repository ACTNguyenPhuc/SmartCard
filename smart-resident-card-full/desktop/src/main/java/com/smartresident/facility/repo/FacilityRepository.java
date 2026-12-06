package com.smartresident.facility.repo;

import com.smartresident.db.Page;
import com.smartresident.facility.model.DayTime;
import com.smartresident.facility.model.Facility;
import com.smartresident.facility.model.FacilityInput;
import com.smartresident.facility.model.FacilityRow;
import com.smartresident.facility.model.FacilitySlot;
import com.smartresident.facility.model.SlotInput;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Truy cập facility + facility_slot (JDBC thuần). Người gọi quản lý transaction. */
public final class FacilityRepository {
    private FacilityRepository() {}

    private static final String COLS = "facility_id, facility_code, name, type, location, capacity, open_time, close_time, "
            + "fee, fee_unit, allow_walk_in, description, status, created_at, updated_at";

    static Facility map(ResultSet rs) throws SQLException {
        return new Facility(Sql.uuid(rs, 1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getInt(6), Sql.time(rs, 7), Sql.time(rs, 8), rs.getBigDecimal(9), rs.getString(10), rs.getBoolean(11),
                rs.getString(12), rs.getString(13), Sql.ts(rs, 14), Sql.ts(rs, 15));
    }

    public static FacilityRow toRow(Facility f) {
        return new FacilityRow(f.facilityId(), f.code(), f.name(), f.type(), f.location(), f.capacity(), f.hours(),
                f.fee(), f.feeUnit(), f.feeText(), f.allowWalkIn(), f.status());
    }

    /** Đọc tiện ích; lock=true khóa hàng (SELECT ... FOR UPDATE) — dùng khi đặt lịch. */
    public static Facility find(Connection c, UUID id, boolean lock) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + COLS + " FROM facility WHERE facility_id = ?" + (lock ? " FOR UPDATE" : ""))) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? map(rs) : null; }
        }
    }

    public static boolean codeExists(Connection c, String code, UUID exceptId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM facility WHERE upper(facility_code) = upper(?) AND (?::uuid IS NULL OR facility_id <> ?::uuid)")) {
            ps.setString(1, code);
            Sql.setUuid(ps, 2, exceptId);
            Sql.setUuid(ps, 3, exceptId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }

    public static Facility insert(Connection c, FacilityInput in, String status) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO facility(facility_code, name, type, location, capacity, open_time, close_time, fee, fee_unit, "
                        + "allow_walk_in, description, status) VALUES (?,?,?,?,?,?,?,?,?,?,?,?) RETURNING " + COLS)) {
            int i = 1;
            ps.setString(i++, in.code());
            ps.setString(i++, in.name());
            ps.setString(i++, in.type());
            ps.setString(i++, in.location());
            ps.setInt(i++, in.capacity());
            DayTime.bind(ps, i++, in.openTime());
            DayTime.bind(ps, i++, in.closeTime());
            ps.setBigDecimal(i++, in.fee());
            ps.setString(i++, in.feeUnit());
            ps.setBoolean(i++, in.allowWalkIn());
            ps.setString(i++, in.description());
            ps.setString(i, status);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return map(rs); }
        }
    }

    public static Facility update(Connection c, UUID id, FacilityInput in) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE facility SET facility_code=?, name=?, type=?, location=?, capacity=?, open_time=?, close_time=?, fee=?, "
                        + "fee_unit=?, allow_walk_in=?, description=? WHERE facility_id=? RETURNING " + COLS)) {
            int i = 1;
            ps.setString(i++, in.code());
            ps.setString(i++, in.name());
            ps.setString(i++, in.type());
            ps.setString(i++, in.location());
            ps.setInt(i++, in.capacity());
            DayTime.bind(ps, i++, in.openTime());
            DayTime.bind(ps, i++, in.closeTime());
            ps.setBigDecimal(i++, in.fee());
            ps.setString(i++, in.feeUnit());
            ps.setBoolean(i++, in.allowWalkIn());
            ps.setString(i++, in.description());
            ps.setObject(i, id);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return map(rs); }
        }
    }

    public static Facility setStatus(Connection c, UUID id, String status) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE facility SET status=? WHERE facility_id=? RETURNING " + COLS)) {
            ps.setString(1, status);
            ps.setObject(2, id);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return map(rs); }
        }
    }

    public static Page<FacilityRow> search(Connection c, String keyword, String type, String status, int page, int size)
            throws SQLException {
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (!Sql.blank(keyword)) {
            where.append(" AND (facility_code ILIKE ? ESCAPE '\\' OR name ILIKE ? ESCAPE '\\')");
            String k = Sql.like(keyword);
            args.add(k);
            args.add(k);
        }
        if (!Sql.blank(type)) { where.append(" AND type = ?"); args.add(type.trim()); }
        if (!Sql.blank(status)) { where.append(" AND status = ?"); args.add(status.trim().toUpperCase()); }
        int total;
        try (PreparedStatement ps = c.prepareStatement("SELECT count(*) FROM facility" + where)) {
            Sql.bind(ps, args, 1);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); total = rs.getInt(1); }
        }
        List<FacilityRow> items = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + COLS + " FROM facility" + where + " ORDER BY facility_code LIMIT ? OFFSET ?")) {
            int i = Sql.bind(ps, args, 1);
            ps.setInt(i++, size);
            ps.setInt(i, Page.offset(page, size));
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) items.add(toRow(map(rs))); }
        }
        return new Page<>(items, total, page, size);
    }

    public static List<String> types(Connection c) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT DISTINCT type FROM facility ORDER BY type");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) out.add(rs.getString(1));
        }
        return out;
    }

    /** Số booking PENDING/CONFIRMED trong tương lai (để cảnh báo khi đổi trạng thái tiện ích). */
    public static int futureActiveBookings(Connection c, UUID facilityId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT count(*) FROM facility_booking WHERE facility_id=? AND status IN ('PENDING','CONFIRMED') AND end_at > now()")) {
            ps.setObject(1, facilityId);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return rs.getInt(1); }
        }
    }

    // ---- khung giờ ------------------------------------------------------------------------------

    private static final String SLOT_COLS = "slot_id, facility_id, day_of_week, start_time, end_time, capacity, status";

    private static FacilitySlot mapSlot(ResultSet rs) throws SQLException {
        return new FacilitySlot(Sql.uuid(rs, 1), Sql.uuid(rs, 2), Sql.intOrNull(rs, 3), Sql.time(rs, 4), Sql.time(rs, 5),
                Sql.intOrNull(rs, 6), rs.getString(7));
    }

    public static List<FacilitySlot> slots(Connection c, UUID facilityId) throws SQLException {
        List<FacilitySlot> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT " + SLOT_COLS + " FROM facility_slot WHERE facility_id=? "
                + "ORDER BY COALESCE(day_of_week,0), start_time")) {
            ps.setObject(1, facilityId);
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) out.add(mapSlot(rs)); }
        }
        return out;
    }

    public static FacilitySlot findSlot(Connection c, UUID slotId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT " + SLOT_COLS + " FROM facility_slot WHERE slot_id=?")) {
            ps.setObject(1, slotId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? mapSlot(rs) : null; }
        }
    }

    public static FacilitySlot insertSlot(Connection c, UUID facilityId, SlotInput in) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO facility_slot(facility_id, day_of_week, start_time, end_time, capacity) "
                + "VALUES (?,?,?,?,?) RETURNING " + SLOT_COLS)) {
            ps.setObject(1, facilityId);
            if (in.dayOfWeek() == null) ps.setNull(2, java.sql.Types.SMALLINT); else ps.setInt(2, in.dayOfWeek());
            DayTime.bind(ps, 3, in.startTime());
            DayTime.bind(ps, 4, in.endTime());
            if (in.capacity() == null) ps.setNull(5, java.sql.Types.INTEGER); else ps.setInt(5, in.capacity());
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return mapSlot(rs); }
        }
    }

    public static FacilitySlot updateSlot(Connection c, UUID slotId, SlotInput in) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE facility_slot SET day_of_week=?, start_time=?, end_time=?, capacity=? "
                + "WHERE slot_id=? RETURNING " + SLOT_COLS)) {
            if (in.dayOfWeek() == null) ps.setNull(1, java.sql.Types.SMALLINT); else ps.setInt(1, in.dayOfWeek());
            DayTime.bind(ps, 2, in.startTime());
            DayTime.bind(ps, 3, in.endTime());
            if (in.capacity() == null) ps.setNull(4, java.sql.Types.INTEGER); else ps.setInt(4, in.capacity());
            ps.setObject(5, slotId);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return mapSlot(rs); }
        }
    }

    public static FacilitySlot setSlotStatus(Connection c, UUID slotId, String status) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE facility_slot SET status=? WHERE slot_id=? RETURNING " + SLOT_COLS)) {
            ps.setString(1, status);
            ps.setObject(2, slotId);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return mapSlot(rs); }
        }
    }
}
