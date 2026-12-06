package com.smartresident.photo;

import com.smartresident.db.Migrator;
import com.smartresident.resident.repo.SqlUtil;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

/** JDBC cho bảng resident_photo. Tự tạo bảng (idempotent) một lần/phiên chạy cho DB cũ chưa có. */
public class PhotoRepository {

    private static volatile boolean ensured;

    private static final String COLS = "resident_id, photo_data, mime_type, width_px, height_px, byte_size, sha256, card_data, "
            + "card_sha256, card_synced_card, card_synced_at, updated_at";
    private static final String META_COLS = "resident_id, mime_type, width_px, height_px, byte_size, length(card_data), "
            + "card_sha256, card_synced_card, card_synced_at, updated_at";

    /** Bảo đảm bảng tồn tại (DB tạo từ schema.sql cũ). Chạy trong transaction của người gọi. */
    public void ensureSchema(Connection c) throws SQLException {
        if (ensured) return;
        try (PreparedStatement ps = c.prepareStatement("SELECT to_regclass('public.resident_photo') IS NULL");
             ResultSet rs = ps.executeQuery()) {
            if (rs.next() && rs.getBoolean(1)) {
                Migrator.runScript(c, Migrator.readResource("/db/resident_photo.sql"));
            }
        }
        ensured = true;
    }

    public ResidentPhoto find(Connection c, UUID residentId) throws SQLException {
        ensureSchema(c);
        try (PreparedStatement ps = c.prepareStatement("SELECT " + COLS + " FROM resident_photo WHERE resident_id = ?")) {
            ps.setObject(1, residentId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                return new ResidentPhoto(rs.getObject(1, UUID.class), rs.getBytes(2), rs.getString(3), rs.getInt(4), rs.getInt(5),
                        rs.getInt(6), rs.getString(7).trim(), rs.getBytes(8), rs.getString(9).trim(),
                        rs.getObject(10, UUID.class), SqlUtil.ts(rs, 11), SqlUtil.ts(rs, 12));
            }
        }
    }

    public ResidentPhoto.Meta findMeta(Connection c, UUID residentId) throws SQLException {
        ensureSchema(c);
        try (PreparedStatement ps = c.prepareStatement("SELECT " + META_COLS + " FROM resident_photo WHERE resident_id = ?")) {
            ps.setObject(1, residentId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                return new ResidentPhoto.Meta(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3), rs.getInt(4), rs.getInt(5),
                        rs.getInt(6), rs.getString(7).trim(), rs.getObject(8, UUID.class), SqlUtil.ts(rs, 9), SqlUtil.ts(rs, 10));
            }
        }
    }

    /** Thêm mới hoặc thay ảnh; luôn xóa dấu "đã ghi lên thẻ" (ảnh đã đổi). */
    public void upsert(Connection c, UUID residentId, PhotoCodec.Processed p, UUID actor) throws SQLException {
        ensureSchema(c);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO resident_photo(resident_id, photo_data, mime_type, width_px, height_px, byte_size, sha256, card_data, "
                        + "card_sha256, updated_by) VALUES (?,?,?,?,?,?,?,?,?,?) "
                        + "ON CONFLICT (resident_id) DO UPDATE SET photo_data = EXCLUDED.photo_data, mime_type = EXCLUDED.mime_type, "
                        + "width_px = EXCLUDED.width_px, height_px = EXCLUDED.height_px, byte_size = EXCLUDED.byte_size, "
                        + "sha256 = EXCLUDED.sha256, card_data = EXCLUDED.card_data, card_sha256 = EXCLUDED.card_sha256, "
                        + "card_synced_card = NULL, card_synced_at = NULL, updated_by = EXCLUDED.updated_by, updated_at = now()")) {
            ps.setObject(1, residentId);
            ps.setBytes(2, p.fullData());
            ps.setString(3, p.mimeType());
            ps.setInt(4, p.width());
            ps.setInt(5, p.height());
            ps.setInt(6, p.fullData().length);
            ps.setString(7, p.fullSha256());
            ps.setBytes(8, p.cardData());
            ps.setString(9, p.cardSha256());
            ps.setObject(10, actor);
            ps.executeUpdate();
        }
    }

    public boolean delete(Connection c, UUID residentId) throws SQLException {
        ensureSchema(c);
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM resident_photo WHERE resident_id = ?")) {
            ps.setObject(1, residentId);
            return ps.executeUpdate() > 0;
        }
    }

    /** Ghi nhận: bản ảnh thẻ có mã băm {@code cardSha256} đã nằm trên thẻ {@code cardId}. false nếu ảnh đã đổi trong lúc ghi. */
    public boolean markSynced(Connection c, UUID residentId, UUID cardId, String cardSha256) throws SQLException {
        ensureSchema(c);
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE resident_photo SET card_synced_card = ?, card_synced_at = now() WHERE resident_id = ? AND card_sha256 = ?")) {
            ps.setObject(1, cardId);
            ps.setObject(2, residentId);
            ps.setString(3, cardSha256);
            return ps.executeUpdate() > 0;
        }
    }

    /** Xóa dấu "đã ghi lên thẻ" (ảnh trên thẻ đã bị xóa). */
    public void clearSynced(Connection c, UUID residentId) throws SQLException {
        ensureSchema(c);
        try (PreparedStatement ps = c.prepareStatement("UPDATE resident_photo SET card_synced_card = NULL, card_synced_at = NULL WHERE resident_id = ?")) {
            ps.setObject(1, residentId);
            ps.executeUpdate();
        }
    }

    public boolean residentExists(Connection c, UUID residentId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM resident WHERE resident_id = ?")) {
            ps.setObject(1, residentId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }

    /** {mã, họ tên} của cư dân, null nếu không có. */
    public String[] residentLabel(Connection c, UUID residentId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT resident_code, full_name FROM resident WHERE resident_id = ?")) {
            ps.setObject(1, residentId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? new String[]{rs.getString(1), rs.getString(2)} : null; }
        }
    }
}
