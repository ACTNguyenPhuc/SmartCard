package com.smartresident.resident.repo;

import com.smartresident.resident.model.Building;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** JDBC cho bảng building. */
public class BuildingRepository {

    private static final String COLS = "building_id, building_code, name, address, status";

    public List<Building> list(Connection c, boolean activeOnly) throws SQLException {
        String sql = "SELECT " + COLS + " FROM building" + (activeOnly ? " WHERE status = 'ACTIVE'" : "") + " ORDER BY building_code";
        List<Building> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) out.add(map(rs));
        }
        return out;
    }

    public Building find(Connection c, UUID id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT " + COLS + " FROM building WHERE building_id = ?")) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? map(rs) : null; }
        }
    }

    public boolean codeExists(Connection c, String code) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM building WHERE upper(building_code) = upper(?)")) {
            ps.setString(1, code);
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }

    public UUID insert(Connection c, String code, String name, String address) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO building (building_code, name, address) VALUES (?, ?, ?) RETURNING building_id")) {
            ps.setString(1, code);
            ps.setString(2, name);
            ps.setString(3, address);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return SqlUtil.uuid(rs, 1); }
        }
    }

    private static Building map(ResultSet rs) throws SQLException {
        return new Building(SqlUtil.uuid(rs, 1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5));
    }
}
