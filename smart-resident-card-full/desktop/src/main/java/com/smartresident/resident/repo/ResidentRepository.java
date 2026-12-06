package com.smartresident.resident.repo;

import com.smartresident.resident.model.CardSummary;
import com.smartresident.resident.model.Resident;
import com.smartresident.resident.model.ResidentFilter;
import com.smartresident.resident.model.ResidentInput;
import com.smartresident.resident.model.ResidentLookup;
import com.smartresident.resident.model.ResidentRow;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** JDBC cho bảng resident (không xóa vật lý). */
public class ResidentRepository {

    private static final String LIVE = "('PREPARING','PENDING','ACTIVE','BLOCKED')";

    private static final String RES_COLS = "r.resident_id, r.resident_code, r.full_name, r.date_of_birth, r.id_number, r.phone, "
            + "r.email, r.status, r.apartment_id, r.relation, r.created_at, r.updated_at";

    /** Thẻ hiện tại: ưu tiên thẻ sống, sau đó thẻ mới nhất. */
    private static final String CARD_STATUS_SUBQUERY =
            "(SELECT k.status FROM resident_card k WHERE k.resident_id = r.resident_id "
                    + "ORDER BY (k.status IN " + LIVE + ") DESC, k.created_at DESC LIMIT 1)";

    private static final String ROW_SELECT = "SELECT r.resident_id, r.resident_code, r.full_name, r.phone, r.email, r.apartment_id, "
            + "a.apartment_code, b.building_code, r.relation, " + CARD_STATUS_SUBQUERY + ", r.status "
            + "FROM resident r LEFT JOIN apartment a ON a.apartment_id = r.apartment_id "
            + "LEFT JOIN building b ON b.building_id = a.building_id";

    public int count(Connection c, ResidentFilter f) throws SQLException {
        List<Object> args = new ArrayList<>();
        String where = where(f, args);
        try (PreparedStatement ps = c.prepareStatement("SELECT count(*) FROM resident r LEFT JOIN apartment a ON a.apartment_id = r.apartment_id "
                + "LEFT JOIN building b ON b.building_id = a.building_id" + where)) {
            SqlUtil.bind(ps, args, 1);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return rs.getInt(1); }
        }
    }

    public List<ResidentRow> search(Connection c, ResidentFilter f, int limit, int offset) throws SQLException {
        List<Object> args = new ArrayList<>();
        String where = where(f, args);
        List<ResidentRow> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(ROW_SELECT + where + " ORDER BY r.resident_code LIMIT ? OFFSET ?")) {
            int i = SqlUtil.bind(ps, args, 1);
            ps.setInt(i++, limit);
            ps.setInt(i, offset);
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) out.add(mapRow(rs)); }
        }
        return out;
    }

    public ResidentRow rowOf(Connection c, UUID id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(ROW_SELECT + " WHERE r.resident_id = ?")) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? mapRow(rs) : null; }
        }
    }

    /** Cư dân đang liên kết với căn hộ (trạng thái khác INACTIVE), theo mã. */
    public List<ResidentRow> byApartment(Connection c, UUID apartmentId) throws SQLException {
        List<ResidentRow> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(ROW_SELECT
                + " WHERE r.apartment_id = ? AND r.status <> 'INACTIVE' ORDER BY r.resident_code")) {
            ps.setObject(1, apartmentId);
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) out.add(mapRow(rs)); }
        }
        return out;
    }

    public Resident find(Connection c, UUID id, boolean forUpdate) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT " + RES_COLS + " FROM resident r WHERE r.resident_id = ?"
                + (forUpdate ? " FOR UPDATE" : ""))) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? map(rs) : null; }
        }
    }

    public boolean codeTaken(Connection c, String code) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM resident WHERE upper(resident_code) = upper(?)")) {
            ps.setString(1, code);
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }

    /** Trả mã cư dân đang giữ giấy tờ này (cư dân khác {@code exceptId}) hoặc null. */
    public String idNumberOwner(Connection c, String idNumber, UUID exceptId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT resident_code FROM resident WHERE id_number = ? "
                + "AND (?::uuid IS NULL OR resident_id <> ?::uuid) LIMIT 1")) {
            ps.setString(1, idNumber);
            SqlUtil.setUuid(ps, 2, exceptId);
            SqlUtil.setUuid(ps, 3, exceptId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getString(1) : null; }
        }
    }

    /** INSERT; code null => DB sinh (next_resident_code()). Trả resident_id. */
    public UUID insert(Connection c, ResidentInput in, String code, String status) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO resident(resident_code, full_name, date_of_birth, id_number, phone, email, status, apartment_id, relation) "
                        + "VALUES (COALESCE(?, next_resident_code()), ?, ?, ?, ?, ?, ?, ?, ?) RETURNING resident_id")) {
            SqlUtil.setString(ps, 1, code);
            ps.setString(2, in.fullName());
            if (in.dateOfBirth() == null) ps.setNull(3, Types.DATE); else ps.setObject(3, in.dateOfBirth());
            SqlUtil.setString(ps, 4, in.idNumber());
            SqlUtil.setString(ps, 5, in.phone());
            SqlUtil.setString(ps, 6, in.email());
            ps.setString(7, status);
            SqlUtil.setUuid(ps, 8, in.apartmentId());
            SqlUtil.setString(ps, 9, in.relation());
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return SqlUtil.uuid(rs, 1); }
        }
    }

    public void update(Connection c, UUID id, ResidentInput in) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE resident SET full_name = ?, date_of_birth = ?, id_number = ?, phone = ?, email = ?, apartment_id = ?, relation = ? "
                        + "WHERE resident_id = ?")) {
            ps.setString(1, in.fullName());
            if (in.dateOfBirth() == null) ps.setNull(2, Types.DATE); else ps.setObject(2, in.dateOfBirth());
            SqlUtil.setString(ps, 3, in.idNumber());
            SqlUtil.setString(ps, 4, in.phone());
            SqlUtil.setString(ps, 5, in.email());
            SqlUtil.setUuid(ps, 6, in.apartmentId());
            SqlUtil.setString(ps, 7, in.relation());
            ps.setObject(8, id);
            ps.executeUpdate();
        }
    }

    public void setStatus(Connection c, UUID id, String status) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE resident SET status = ? WHERE resident_id = ?")) {
            ps.setString(1, status);
            ps.setObject(2, id);
            ps.executeUpdate();
        }
    }

    /** Các thẻ còn sống (PREPARING/PENDING/ACTIVE/BLOCKED) của cư dân. */
    public List<CardSummary> liveCards(Connection c, UUID residentId) throws SQLException {
        return cards(c, residentId, true);
    }

    /** Mọi thẻ của cư dân, mới nhất trước. */
    public List<CardSummary> allCards(Connection c, UUID residentId) throws SQLException {
        return cards(c, residentId, false);
    }

    private List<CardSummary> cards(Connection c, UUID residentId, boolean liveOnly) throws SQLException {
        List<CardSummary> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT k.card_id, k.card_number, k.status, "
                        + "(SELECT kk.key_label FROM card_key kk WHERE kk.card_id = k.card_id "
                        + " ORDER BY (kk.status = 'ACTIVE') DESC, kk.created_at DESC LIMIT 1), k.applet_version, k.issued_at "
                        + "FROM resident_card k WHERE k.resident_id = ?"
                        + (liveOnly ? " AND k.status IN " + LIVE : "")
                        + " ORDER BY (k.status IN " + LIVE + ") DESC, k.created_at DESC, k.card_number DESC")) {
            ps.setObject(1, residentId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new CardSummary(SqlUtil.uuid(rs, 1), rs.getString(2), rs.getString(3), rs.getString(4),
                            rs.getString(5), SqlUtil.ts(rs, 6)));
                }
            }
        }
        return out;
    }

    public List<ResidentLookup> lookup(Connection c, String q, int limit, boolean activeOnly) throws SQLException {
        List<Object> args = new ArrayList<>();
        StringBuilder w = new StringBuilder(" WHERE 1=1");
        if (activeOnly) w.append(" AND r.status = 'ACTIVE'");
        if (SqlUtil.notBlank(q)) {
            w.append(" AND (r.resident_code ILIKE ? ESCAPE '\\' OR r.full_name ILIKE ? ESCAPE '\\' OR a.apartment_code ILIKE ? ESCAPE '\\')");
            String k = SqlUtil.like(q);
            args.add(k); args.add(k); args.add(k);
        }
        return lookupQuery(c, w.toString(), args, limit);
    }

    /** Cư dân ACTIVE và chưa có thẻ sống (cho wizard cấp thẻ). */
    public List<ResidentLookup> eligibleForCard(Connection c, String q, int limit) throws SQLException {
        List<Object> args = new ArrayList<>();
        StringBuilder w = new StringBuilder(" WHERE r.status = 'ACTIVE' AND NOT EXISTS (SELECT 1 FROM resident_card k "
                + "WHERE k.resident_id = r.resident_id AND k.status IN " + LIVE + ")");
        if (SqlUtil.notBlank(q)) {
            w.append(" AND (r.resident_code ILIKE ? ESCAPE '\\' OR r.full_name ILIKE ? ESCAPE '\\' OR a.apartment_code ILIKE ? ESCAPE '\\')");
            String k = SqlUtil.like(q);
            args.add(k); args.add(k); args.add(k);
        }
        return lookupQuery(c, w.toString(), args, limit);
    }

    private List<ResidentLookup> lookupQuery(Connection c, String where, List<Object> args, int limit) throws SQLException {
        List<ResidentLookup> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT r.resident_id, r.resident_code, r.full_name, a.apartment_code, r.status "
                + "FROM resident r LEFT JOIN apartment a ON a.apartment_id = r.apartment_id" + where
                + " ORDER BY r.resident_code LIMIT ?")) {
            int i = SqlUtil.bind(ps, args, 1);
            ps.setInt(i, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new ResidentLookup(SqlUtil.uuid(rs, 1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5)));
                }
            }
        }
        return out;
    }

    private static String where(ResidentFilter f, List<Object> args) {
        StringBuilder w = new StringBuilder(" WHERE 1=1");
        if (f != null) {
            if (SqlUtil.notBlank(f.keyword())) {
                w.append(" AND (r.resident_code ILIKE ? ESCAPE '\\' OR r.full_name ILIKE ? ESCAPE '\\' "
                        + "OR r.phone ILIKE ? ESCAPE '\\' OR a.apartment_code ILIKE ? ESCAPE '\\')");
                String k = SqlUtil.like(f.keyword());
                args.add(k); args.add(k); args.add(k); args.add(k);
            }
            if (SqlUtil.notBlank(f.status())) { w.append(" AND r.status = ?"); args.add(f.status().trim().toUpperCase()); }
            if (f.buildingId() != null) { w.append(" AND a.building_id = ?"); args.add(f.buildingId()); }
            if (f.apartmentId() != null) { w.append(" AND r.apartment_id = ?"); args.add(f.apartmentId()); }
            if (SqlUtil.notBlank(f.cardStatus())) {
                String cs = f.cardStatus().trim().toUpperCase();
                if (ResidentFilter.NO_CARD.equals(cs)) w.append(" AND ").append(CARD_STATUS_SUBQUERY).append(" IS NULL");
                else { w.append(" AND ").append(CARD_STATUS_SUBQUERY).append(" = ?"); args.add(cs); }
            }
        }
        return w.toString();
    }

    private static ResidentRow mapRow(ResultSet rs) throws SQLException {
        return new ResidentRow(SqlUtil.uuid(rs, 1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                SqlUtil.uuid(rs, 6), rs.getString(7), rs.getString(8), rs.getString(9), rs.getString(10), rs.getString(11));
    }

    private static Resident map(ResultSet rs) throws SQLException {
        java.sql.Date dob = rs.getDate(4);
        return new Resident(SqlUtil.uuid(rs, 1), rs.getString(2), rs.getString(3), dob == null ? null : dob.toLocalDate(),
                rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), SqlUtil.uuid(rs, 9), rs.getString(10),
                SqlUtil.ts(rs, 11), SqlUtil.ts(rs, 12));
    }
}
