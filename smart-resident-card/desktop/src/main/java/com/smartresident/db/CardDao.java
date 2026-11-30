package com.smartresident.db;

import com.smartresident.model.CardLog;
import com.smartresident.model.CardRecord;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public class CardDao {

    private static final String BASE =
            "SELECT c.id, c.resident_id, r.resident_code, r.full_name, c.puk, c.status, c.issued_at "
          + "FROM cards c JOIN residents r ON r.id = c.resident_id ";

    public List<CardRecord> search(String keyword) throws SQLException {
        String sql = BASE + "WHERE r.full_name ILIKE ? OR r.resident_code ILIKE ? ORDER BY c.id DESC";
        String like = "%" + (keyword == null ? "" : keyword.trim()) + "%";
        try (Connection c = Database.get(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, like);
            ps.setString(2, like);
            return map(ps.executeQuery());
        }
    }

    /** Thẻ mới nhất của một mã cư dân (mã đọc từ thẻ). */
    public Optional<CardRecord> findLatestByCode(String residentCode) throws SQLException {
        String sql = BASE + "WHERE r.resident_code = ? ORDER BY c.id DESC LIMIT 1";
        try (Connection c = Database.get(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, residentCode);
            return map(ps.executeQuery()).stream().findFirst();
        }
    }

    /** Ghi nhận cấp thẻ mới và nhật ký, trong một transaction. */
    public int issue(int residentId, String puk) throws SQLException {
        try (Connection c = Database.get()) {
            c.setAutoCommit(false);
            try {
                int cardId;
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO cards(resident_id, puk) VALUES (?, ?)", Statement.RETURN_GENERATED_KEYS)) {
                    ps.setInt(1, residentId);
                    ps.setString(2, puk);
                    ps.executeUpdate();
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        keys.next();
                        cardId = keys.getInt(1);
                    }
                }
                writeLog(c, cardId, "ISSUE", "Cấp thẻ mới");
                c.commit();
                return cardId;
            } catch (SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    public void changeStatus(int cardId, String newStatus, String reason) throws SQLException {
        try (Connection c = Database.get()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE cards SET status = ?, updated_at = now() WHERE id = ?")) {
                    ps.setString(1, newStatus);
                    ps.setInt(2, cardId);
                    ps.executeUpdate();
                }
                writeLog(c, cardId, newStatus, reason);
                c.commit();
            } catch (SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    public void log(int cardId, String action, String detail) throws SQLException {
        try (Connection c = Database.get()) {
            writeLog(c, cardId, action, detail);
        }
    }

    public List<CardLog> logs(int cardId) throws SQLException {
        String sql = "SELECT logged_at, action, detail FROM card_logs WHERE card_id = ? ORDER BY id DESC";
        List<CardLog> list = new ArrayList<>();
        try (Connection c = Database.get(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setInt(1, cardId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new CardLog(rs.getTimestamp(1).toLocalDateTime(), rs.getString(2), rs.getString(3)));
                }
            }
        }
        return list;
    }

    private void writeLog(Connection c, int cardId, String action, String detail) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO card_logs(card_id, action, detail) VALUES (?,?,?)")) {
            ps.setInt(1, cardId);
            ps.setString(2, action);
            ps.setString(3, detail);
            ps.executeUpdate();
        }
    }

    private List<CardRecord> map(ResultSet rs) throws SQLException {
        List<CardRecord> list = new ArrayList<>();
        try (rs) {
            while (rs.next()) {
                list.add(new CardRecord(rs.getInt("id"), rs.getInt("resident_id"),
                        rs.getString("resident_code"), rs.getString("full_name"), rs.getString("puk"),
                        rs.getString("status"), rs.getTimestamp("issued_at").toLocalDateTime()));
            }
        }
        return list;
    }
}
