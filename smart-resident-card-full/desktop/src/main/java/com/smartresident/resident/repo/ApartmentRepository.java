package com.smartresident.resident.repo;

import com.smartresident.resident.model.Apartment;
import com.smartresident.resident.model.ApartmentFilter;
import com.smartresident.resident.model.ApartmentRow;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** JDBC cho bảng apartment (không có xóa vật lý). */
public class ApartmentRepository {

    private static final String APT_COLS =
            "a.apartment_id, a.building_id, b.building_code, b.name, a.apartment_code, a.floor_no, a.area_m2, a.status";
    private static final String APT_FROM = " FROM apartment a JOIN building b ON b.building_id = a.building_id";

    private static final String ROW_SELECT = "SELECT " + APT_COLS + ", "
            + "(SELECT count(*) FROM resident r WHERE r.apartment_id = a.apartment_id AND r.status <> 'INACTIVE'), "
            + "(SELECT r.full_name FROM resident r WHERE r.apartment_id = a.apartment_id AND r.status <> 'INACTIVE' "
            + " ORDER BY (r.relation = 'CHU_HO') DESC NULLS LAST, r.resident_code LIMIT 1)" + APT_FROM;

    public Apartment find(Connection c, UUID id, boolean forUpdate) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT " + APT_COLS + APT_FROM + " WHERE a.apartment_id = ?"
                + (forUpdate ? " FOR UPDATE OF a" : ""))) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? map(rs) : null; }
        }
    }

    public int count(Connection c, ApartmentFilter f) throws SQLException {
        List<Object> args = new ArrayList<>();
        String where = where(f, args);
        try (PreparedStatement ps = c.prepareStatement("SELECT count(*)" + APT_FROM + where)) {
            SqlUtil.bind(ps, args, 1);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return rs.getInt(1); }
        }
    }

    public List<ApartmentRow> search(Connection c, ApartmentFilter f, int limit, int offset) throws SQLException {
        List<Object> args = new ArrayList<>();
        String where = where(f, args);
        List<ApartmentRow> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(ROW_SELECT + where
                + " ORDER BY b.building_code, a.floor_no, a.apartment_code LIMIT ? OFFSET ?")) {
            int i = SqlUtil.bind(ps, args, 1);
            ps.setInt(i++, limit);
            ps.setInt(i, offset);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    int n = rs.getInt(9);
                    String first = rs.getString(10);
                    String summary = n == 0 || first == null ? "" : (n > 1 ? first + " (+" + (n - 1) + ")" : first);
                    out.add(new ApartmentRow(SqlUtil.uuid(rs, 1), SqlUtil.uuid(rs, 2), rs.getString(3), rs.getString(4),
                            rs.getInt(6), rs.getString(5), rs.getBigDecimal(7), rs.getString(8), n, summary));
                }
            }
        }
        return out;
    }

    public ApartmentRow rowOf(Connection c, UUID id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(ROW_SELECT + " WHERE a.apartment_id = ?")) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                int n = rs.getInt(9);
                String first = rs.getString(10);
                String summary = n == 0 || first == null ? "" : (n > 1 ? first + " (+" + (n - 1) + ")" : first);
                return new ApartmentRow(SqlUtil.uuid(rs, 1), SqlUtil.uuid(rs, 2), rs.getString(3), rs.getString(4),
                        rs.getInt(6), rs.getString(5), rs.getBigDecimal(7), rs.getString(8), n, summary);
            }
        }
    }

    public UUID insert(Connection c, UUID buildingId, String code, int floor, BigDecimal area, String status) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO apartment(building_id, apartment_code, floor_no, area_m2, status) VALUES (?,?,?,?,?) RETURNING apartment_id")) {
            ps.setObject(1, buildingId);
            ps.setString(2, code);
            ps.setInt(3, floor);
            if (area == null) ps.setNull(4, java.sql.Types.NUMERIC); else ps.setBigDecimal(4, area);
            ps.setString(5, status);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return SqlUtil.uuid(rs, 1); }
        }
    }

    public void update(Connection c, UUID id, UUID buildingId, String code, int floor, BigDecimal area) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE apartment SET building_id = ?, apartment_code = ?, floor_no = ?, area_m2 = ? WHERE apartment_id = ?")) {
            ps.setObject(1, buildingId);
            ps.setString(2, code);
            ps.setInt(3, floor);
            if (area == null) ps.setNull(4, java.sql.Types.NUMERIC); else ps.setBigDecimal(4, area);
            ps.setObject(5, id);
            ps.executeUpdate();
        }
    }

    public void setStatus(Connection c, UUID id, String status) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE apartment SET status = ? WHERE apartment_id = ?")) {
            ps.setString(1, status);
            ps.setObject(2, id);
            ps.executeUpdate();
        }
    }

    public boolean codeTaken(Connection c, UUID buildingId, String code, UUID exceptId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM apartment WHERE building_id = ? AND upper(apartment_code) = upper(?) "
                        + "AND (?::uuid IS NULL OR apartment_id <> ?::uuid)")) {
            ps.setObject(1, buildingId);
            ps.setString(2, code);
            SqlUtil.setUuid(ps, 3, exceptId);
            SqlUtil.setUuid(ps, 4, exceptId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }

    private static String where(ApartmentFilter f, List<Object> args) {
        StringBuilder w = new StringBuilder(" WHERE 1=1");
        if (f != null) {
            if (SqlUtil.notBlank(f.keyword())) {
                w.append(" AND a.apartment_code ILIKE ? ESCAPE '\\'");
                args.add(SqlUtil.like(f.keyword()));
            }
            if (f.buildingId() != null) { w.append(" AND a.building_id = ?"); args.add(f.buildingId()); }
            if (f.floor() != null) { w.append(" AND a.floor_no = ?"); args.add(f.floor()); }
            if (SqlUtil.notBlank(f.status())) { w.append(" AND a.status = ?"); args.add(f.status().trim().toUpperCase()); }
        }
        return w.toString();
    }

    private static Apartment map(ResultSet rs) throws SQLException {
        return new Apartment(SqlUtil.uuid(rs, 1), SqlUtil.uuid(rs, 2), rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getInt(6), rs.getBigDecimal(7), rs.getString(8));
    }
}
