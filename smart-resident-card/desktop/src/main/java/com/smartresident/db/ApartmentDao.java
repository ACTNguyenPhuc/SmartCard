package com.smartresident.db;

import com.smartresident.model.Apartment;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;

public class ApartmentDao {

    public List<Apartment> findAll() throws SQLException {
        String sql = "SELECT id, building, floor_no, unit_no, area_m2 FROM apartments "
                + "ORDER BY building, floor_no, unit_no";
        List<Apartment> list = new ArrayList<>();
        try (Connection c = Database.get();
             PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                double area = rs.getDouble("area_m2");
                Double areaObj = rs.wasNull() ? null : area;
                list.add(new Apartment(rs.getInt("id"), rs.getString("building"),
                        rs.getInt("floor_no"), rs.getString("unit_no"), areaObj));
            }
        }
        return list;
    }

    public void insert(Apartment a) throws SQLException {
        String sql = "INSERT INTO apartments(building, floor_no, unit_no, area_m2) VALUES (?,?,?,?)";
        try (Connection c = Database.get(); PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, a);
            ps.executeUpdate();
        }
    }

    public void update(Apartment a) throws SQLException {
        String sql = "UPDATE apartments SET building=?, floor_no=?, unit_no=?, area_m2=? WHERE id=?";
        try (Connection c = Database.get(); PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, a);
            ps.setInt(5, a.id());
            ps.executeUpdate();
        }
    }

    public void delete(int id) throws SQLException {
        try (Connection c = Database.get();
             PreparedStatement ps = c.prepareStatement("DELETE FROM apartments WHERE id=?")) {
            ps.setInt(1, id);
            ps.executeUpdate();
        }
    }

    private void bind(PreparedStatement ps, Apartment a) throws SQLException {
        ps.setString(1, a.building());
        ps.setInt(2, a.floor());
        ps.setString(3, a.unitNo());
        if (a.areaM2() == null) {
            ps.setNull(4, Types.NUMERIC);
        } else {
            ps.setDouble(4, a.areaM2());
        }
    }
}
