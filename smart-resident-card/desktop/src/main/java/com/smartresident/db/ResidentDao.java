package com.smartresident.db;

import com.smartresident.model.Resident;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;

public class ResidentDao {

    private static final String BASE =
            "SELECT r.id, r.resident_code, r.full_name, r.dob, r.gender, r.id_number, r.phone, r.email, "
          + "r.apartment_id, (a.building || '-' || a.unit_no) AS apt_label, r.relation, r.status, "
          + "(SELECT c.status FROM cards c WHERE c.resident_id = r.id ORDER BY c.id DESC LIMIT 1) AS card_status "
          + "FROM residents r LEFT JOIN apartments a ON a.id = r.apartment_id ";

    public List<Resident> search(String keyword) throws SQLException {
        String sql = BASE + "WHERE (r.full_name ILIKE ? OR r.resident_code ILIKE ? OR r.id_number ILIKE ? "
                + "OR r.phone ILIKE ? OR (a.building || '-' || a.unit_no) ILIKE ?) ORDER BY r.id";
        String like = "%" + (keyword == null ? "" : keyword.trim()) + "%";
        try (Connection c = Database.get(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 1; i <= 5; i++) {
                ps.setString(i, like);
            }
            return map(ps.executeQuery());
        }
    }

    /** Cư dân đang ở và chưa có thẻ ACTIVE/LOCKED - dùng cho cấp thẻ. */
    public List<Resident> findEligibleForCard() throws SQLException {
        String sql = BASE + "WHERE r.status = 'ACTIVE' AND NOT EXISTS (SELECT 1 FROM cards c "
                + "WHERE c.resident_id = r.id AND c.status IN ('ACTIVE','LOCKED')) ORDER BY r.full_name";
        try (Connection c = Database.get(); PreparedStatement ps = c.prepareStatement(sql)) {
            return map(ps.executeQuery());
        }
    }

    /** Thêm cư dân, trả về mã cư dân do CSDL sinh ra. */
    public String insert(Resident r) throws SQLException {
        String sql = "INSERT INTO residents(full_name, dob, gender, id_number, phone, email, apartment_id, "
                + "relation, status) VALUES (?,?,?,?,?,?,?,?,?) RETURNING resident_code";
        try (Connection c = Database.get(); PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, r);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getString(1);
            }
        }
    }

    public void update(Resident r) throws SQLException {
        String sql = "UPDATE residents SET full_name=?, dob=?, gender=?, id_number=?, phone=?, email=?, "
                + "apartment_id=?, relation=?, status=? WHERE id=?";
        try (Connection c = Database.get(); PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, r);
            ps.setInt(10, r.id());
            ps.executeUpdate();
        }
    }

    public void delete(int id) throws SQLException {
        try (Connection c = Database.get();
             PreparedStatement ps = c.prepareStatement("DELETE FROM residents WHERE id=?")) {
            ps.setInt(1, id);
            ps.executeUpdate();
        }
    }

    private void bind(PreparedStatement ps, Resident r) throws SQLException {
        ps.setString(1, r.fullName());
        ps.setDate(2, Date.valueOf(r.dob()));
        ps.setString(3, r.gender());
        ps.setString(4, r.idNumber());
        ps.setString(5, blankToNull(r.phone()));
        ps.setString(6, blankToNull(r.email()));
        if (r.apartmentId() == null) {
            ps.setNull(7, Types.INTEGER);
        } else {
            ps.setInt(7, r.apartmentId());
        }
        ps.setString(8, r.relation());
        ps.setString(9, r.status());
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private List<Resident> map(ResultSet rs) throws SQLException {
        List<Resident> list = new ArrayList<>();
        try (rs) {
            while (rs.next()) {
                int apt = rs.getInt("apartment_id");
                Integer aptId = rs.wasNull() ? null : apt;
                list.add(new Resident(rs.getInt("id"), rs.getString("resident_code"),
                        rs.getString("full_name"), rs.getDate("dob").toLocalDate(), rs.getString("gender"),
                        rs.getString("id_number"), rs.getString("phone"), rs.getString("email"),
                        aptId, rs.getString("apt_label"), rs.getString("relation"),
                        rs.getString("status"), rs.getString("card_status")));
            }
        }
        return list;
    }
}
