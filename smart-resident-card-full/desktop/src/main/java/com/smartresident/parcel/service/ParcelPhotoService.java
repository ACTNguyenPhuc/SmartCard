package com.smartresident.parcel.service;

import com.smartresident.audit.Audit;
import com.smartresident.db.Db;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.photo.PhotoCodec;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.UUID;

/**
 * Ảnh chụp bưu phẩm (một ảnh / bưu phẩm, bảng parcel_photo). Ảnh gốc được thu nhỏ (cạnh dài tối đa {@link #MAX_SIDE} px) và lưu JPEG
 * để nhẹ DB. Xem: PARCEL_VIEW; thêm / đổi / xóa: PARCEL_CREATE.
 */
public class ParcelPhotoService {
    public static final int MAX_SIDE = 1280;
    public static final int MAX_FILE_BYTES = 10 * 1024 * 1024;

    /** Ảnh đã lưu: JPEG + kích thước. */
    public record ParcelPhoto(UUID parcelId, byte[] data, int width, int height) {}

    static final String DDL = """
            CREATE TABLE IF NOT EXISTS parcel_photo (
                parcel_id  UUID PRIMARY KEY REFERENCES parcel (parcel_id) ON DELETE RESTRICT,
                photo_data BYTEA       NOT NULL,
                mime_type  VARCHAR(30) NOT NULL DEFAULT 'image/jpeg',
                width_px   INTEGER     NOT NULL,
                height_px  INTEGER     NOT NULL,
                byte_size  INTEGER     NOT NULL,
                updated_by UUID        REFERENCES app_user (user_id) ON DELETE RESTRICT,
                created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
                updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
                CONSTRAINT ck_parcel_photo_size CHECK (byte_size BETWEEN 1 AND 10485760)
            )""";
    private static volatile boolean ensured;

    private static void ensure(Connection c) throws SQLException {
        if (ensured) return;
        try (Statement st = c.createStatement()) { st.execute(DDL); }
        ensured = true;
    }

    /** Thêm hoặc thay ảnh của bưu phẩm. @return ảnh đã lưu (đã thu nhỏ). */
    public ParcelPhoto save(UUID parcelId, byte[] file) {
        var s = Guard.require(Permission.PARCEL_CREATE);
        if (parcelId == null) throw bad("Thiếu mã bưu phẩm.");
        if (file == null || file.length == 0) throw bad("Tệp ảnh trống.");
        if (file.length > MAX_FILE_BYTES) throw bad("Ảnh quá lớn (" + file.length / 1024 / 1024 + " MB). Tối đa " + MAX_FILE_BYTES / 1024 / 1024 + " MB.");
        BufferedImage src = PhotoCodec.decode(file);
        byte[] jpeg = toJpeg(src);
        BufferedImage out = decodeOf(jpeg);
        int w = out.getWidth(), h = out.getHeight();
        return Db.tx(c -> {
            ensure(c);
            String code;
            try (PreparedStatement ps = c.prepareStatement("SELECT parcel_code FROM parcel WHERE parcel_id = ?")) {
                ps.setObject(1, parcelId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy bưu phẩm.");
                    code = rs.getString(1);
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO parcel_photo (parcel_id, photo_data, width_px, height_px, byte_size, updated_by) VALUES (?,?,?,?,?,?) "
                            + "ON CONFLICT (parcel_id) DO UPDATE SET photo_data = EXCLUDED.photo_data, width_px = EXCLUDED.width_px, "
                            + "height_px = EXCLUDED.height_px, byte_size = EXCLUDED.byte_size, updated_by = EXCLUDED.updated_by, updated_at = now()")) {
                ps.setObject(1, parcelId);
                ps.setBytes(2, jpeg);
                ps.setInt(3, w);
                ps.setInt(4, h);
                ps.setInt(5, jpeg.length);
                ps.setObject(6, s.userId());
                ps.executeUpdate();
            }
            Audit.log(c, "PARCEL_PHOTO_SET", "PARCEL", code, Audit.SUCCESS, Map.of("bytes", jpeg.length));
            return new ParcelPhoto(parcelId, jpeg, w, h);
        });
    }

    /** Ảnh của bưu phẩm hoặc null nếu chưa có. */
    public ParcelPhoto get(UUID parcelId) {
        Guard.require(Permission.PARCEL_VIEW);
        return Db.tx(c -> {
            ensure(c);
            try (PreparedStatement ps = c.prepareStatement("SELECT photo_data, width_px, height_px FROM parcel_photo WHERE parcel_id = ?")) {
                ps.setObject(1, parcelId);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? new ParcelPhoto(parcelId, rs.getBytes(1), rs.getInt(2), rs.getInt(3)) : null;
                }
            }
        });
    }

    public void remove(UUID parcelId) {
        Guard.require(Permission.PARCEL_CREATE);
        Db.txVoid(c -> {
            ensure(c);
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM parcel_photo WHERE parcel_id = ?")) {
                ps.setObject(1, parcelId);
                if (ps.executeUpdate() > 0) Audit.log(c, "PARCEL_PHOTO_REMOVE", "PARCEL", parcelId.toString(), Audit.SUCCESS, Map.of());
            }
        });
    }

    // ------------------------------------------------------------------ xử lý ảnh

    static byte[] toJpeg(BufferedImage src) {
        int w = src.getWidth(), h = src.getHeight();
        double scale = Math.min(1.0, (double) MAX_SIDE / Math.max(w, h));
        int nw = Math.max(1, (int) Math.round(w * scale)), nh = Math.max(1, (int) Math.round(h * scale));
        BufferedImage rgb = new BufferedImage(nw, nh, BufferedImage.TYPE_INT_RGB);   // bỏ kênh alpha (nền trắng)
        Graphics2D g = rgb.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, nw, nh);
        g.drawImage(src, 0, 0, nw, nh, null);
        g.dispose();
        ImageWriter wr = ImageIO.getImageWritersByFormatName("jpeg").next();
        try {
            ImageWriteParam p = wr.getDefaultWriteParam();
            p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            p.setCompressionQuality(0.82f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (MemoryCacheImageOutputStream out = new MemoryCacheImageOutputStream(bos)) {
                wr.setOutput(out);
                wr.write(null, new IIOImage(rgb, null, null), p);
            }
            return bos.toByteArray();
        } catch (IOException e) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Không xử lý được ảnh.", e);
        } finally {
            wr.dispose();
        }
    }

    private static BufferedImage decodeOf(byte[] jpeg) { return PhotoCodec.decode(jpeg); }

    private static AppException bad(String m) { return new AppException(ErrorCode.VALIDATION_ERROR, m); }
}
