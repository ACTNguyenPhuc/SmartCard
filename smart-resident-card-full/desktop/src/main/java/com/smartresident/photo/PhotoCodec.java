package com.smartresident.photo;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.plugins.jpeg.JPEGImageWriteParam;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.Locale;

/**
 * Xử lý ảnh chân dung cư dân. Hai đầu ra từ một ảnh gốc:
 * <ul>
 *   <li><b>Ảnh đầy đủ</b> (lưu PostgreSQL): giữ nguyên byte JPEG/PNG gốc (GIF/BMP/... được đổi sang PNG), tối đa {@link #MAX_FILE_BYTES}.</li>
 *   <li><b>Bản cho thẻ</b> (ghi lên Java Card): cắt vuông ở giữa, thu nhỏ {@link #CARD_SIZE}×{@link #CARD_SIZE} px,
 *       chuyển thang xám 8 bit rồi nén JPEG (Huffman tối ưu, không metadata thừa); chọn chất lượng cao nhất mà vẫn
 *       ≤ {@link #CARD_TARGET_BYTES} byte để tiết kiệm bộ nhớ bền (EEPROM) của thẻ. Không bao giờ vượt {@link #CARD_MAX_BYTES}.</li>
 * </ul>
 */
public final class PhotoCodec {
    private PhotoCodec() {}

    /** Kích thước ảnh trên thẻ (px, vuông). */
    public static final int CARD_SIZE = 64;
    /** Mục tiêu dung lượng ảnh thẻ: giảm chất lượng JPEG dần cho tới khi ≤ mức này. */
    public static final int CARD_TARGET_BYTES = 1500;
    /** Trần cứng dung lượng ảnh thẻ (applet từ chối lớn hơn). */
    public static final int CARD_MAX_BYTES = 3072;
    /** Tệp ảnh gốc tối đa. */
    public static final int MAX_FILE_BYTES = 5 * 1024 * 1024;
    public static final int MIN_DIMENSION = 32;
    public static final int MAX_DIMENSION = 8000;

    private static final float[] QUALITIES = {0.85f, 0.75f, 0.65f, 0.55f, 0.45f, 0.35f, 0.25f, 0.15f};

    /** Ảnh đã xử lý, sẵn sàng lưu DB và ghi thẻ. */
    public record Processed(byte[] fullData, String mimeType, int width, int height, String fullSha256,
                            byte[] cardData, String cardSha256) {
        public byte[] cardTag() { return tagOf(cardData); }
    }

    /** Đọc, kiểm tra và xử lý tệp ảnh người dùng chọn. @throws AppException VALIDATION_ERROR nếu không dùng được. */
    public static Processed process(byte[] file) {
        if (file == null || file.length == 0) throw bad("Tệp ảnh trống.");
        if (file.length > MAX_FILE_BYTES) {
            throw bad("Ảnh quá lớn (" + (file.length / 1024) + " KB). Tối đa " + (MAX_FILE_BYTES / 1024 / 1024) + " MB.");
        }
        String format = detectFormat(file);
        BufferedImage img = decode(file);
        int w = img.getWidth(), h = img.getHeight();
        if (w < MIN_DIMENSION || h < MIN_DIMENSION) {
            throw bad("Ảnh quá nhỏ (" + w + "×" + h + "). Tối thiểu " + MIN_DIMENSION + "×" + MIN_DIMENSION + " px.");
        }
        if (w > MAX_DIMENSION || h > MAX_DIMENSION) {
            throw bad("Ảnh quá lớn (" + w + "×" + h + " px). Tối đa " + MAX_DIMENSION + " px mỗi chiều.");
        }
        byte[] full;
        String mime;
        if ("jpeg".equals(format)) { full = file; mime = "image/jpeg"; }
        else if ("png".equals(format)) { full = file; mime = "image/png"; }
        else { full = encodePng(img); mime = "image/png"; }
        if (full.length > MAX_FILE_BYTES) throw bad("Ảnh sau khi chuyển định dạng vượt quá " + (MAX_FILE_BYTES / 1024 / 1024) + " MB.");
        byte[] card = toCardJpeg(img);
        return new Processed(full, mime, w, h, sha256Hex(full), card, sha256Hex(card));
    }

    /** Ảnh → JPEG 64×64 thang xám nhỏ nhất có thể (xem mô tả lớp). */
    public static byte[] toCardJpeg(BufferedImage src) {
        BufferedImage gray = toSquareGray(src, CARD_SIZE);
        byte[] best = null;
        for (float q : QUALITIES) {
            byte[] b = encodeJpeg(gray, q);
            best = b;
            if (b.length <= CARD_TARGET_BYTES) break;
        }
        if (best.length > CARD_MAX_BYTES) throw bad("Không nén được ảnh thẻ xuống dưới " + CARD_MAX_BYTES + " byte.");
        return best;
    }

    /** Giải mã ảnh (JPEG/PNG/GIF/BMP) từ byte; null-safe -> VALIDATION_ERROR. */
    public static BufferedImage decode(byte[] data) {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(data))) {
            Iterator<ImageReader> it = ImageIO.getImageReaders(in);
            if (!it.hasNext()) throw bad("Không nhận dạng được định dạng ảnh. Hãy chọn tệp JPEG, PNG, GIF hoặc BMP.");
            ImageReader r = it.next();
            try {
                r.setInput(in, true, true);
                int w = r.getWidth(0), h = r.getHeight(0);
                if ((long) w * h > 40_000_000L) throw bad("Ảnh có độ phân giải quá lớn.");
                BufferedImage img = r.read(0);
                if (img == null) throw bad("Không đọc được ảnh.");
                return img;
            } finally {
                r.dispose();
            }
        } catch (IOException | RuntimeException e) {
            if (e instanceof AppException ae) throw ae;
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Tệp ảnh bị hỏng hoặc không đọc được.", e);
        }
    }

    /** Cắt vuông ở giữa, thu nhỏ về {@code size}×{@code size} (nhiều bước, làm mượt) và chuyển thang xám 8 bit. */
    static BufferedImage toSquareGray(BufferedImage src, int size) {
        int w = src.getWidth(), h = src.getHeight();
        int side = Math.min(w, h);
        BufferedImage cur = new BufferedImage(side, side, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = cur.createGraphics();
        g.setColor(java.awt.Color.WHITE);   // ảnh có nền trong suốt -> nền trắng
        g.fillRect(0, 0, side, side);
        g.drawImage(src, -(w - side) / 2, -(h - side) / 2, null);
        g.dispose();
        int s = side;
        while (s > size) {   // thu nhỏ từng bước ≤ 1/2 để giữ chi tiết (tránh răng cưa)
            int next = Math.max(size, s / 2);
            BufferedImage tmp = new BufferedImage(next, next, BufferedImage.TYPE_INT_RGB);
            Graphics2D gg = tmp.createGraphics();
            gg.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            gg.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            gg.drawImage(cur, 0, 0, next, next, null);
            gg.dispose();
            cur = tmp;
            s = next;
        }
        if (s < size) {   // ảnh vuông nhỏ hơn 64 (không xảy ra do MIN_DIMENSION, giữ cho chắc)
            BufferedImage tmp = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
            Graphics2D gg = tmp.createGraphics();
            gg.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            gg.drawImage(cur, 0, 0, size, size, null);
            gg.dispose();
            cur = tmp;
        }
        BufferedImage gray = new BufferedImage(size, size, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D gg = gray.createGraphics();
        gg.drawImage(cur, 0, 0, null);
        gg.dispose();
        return gray;
    }

    static byte[] encodeJpeg(BufferedImage gray, float quality) {
        Iterator<ImageWriter> it = ImageIO.getImageWritersByFormatName("jpeg");
        if (!it.hasNext()) throw new AppException(ErrorCode.INTERNAL_ERROR, "Máy không hỗ trợ ghi JPEG.");
        ImageWriter w = it.next();
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(2048);
            try (MemoryCacheImageOutputStream out = new MemoryCacheImageOutputStream(bos)) {
                JPEGImageWriteParam p = new JPEGImageWriteParam(null);
                p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                p.setCompressionQuality(quality);
                p.setOptimizeHuffmanTables(true);   // bảng Huffman riêng của ảnh: nhỏ hơn bảng chuẩn ~300 byte
                p.setProgressiveMode(ImageWriteParam.MODE_DISABLED);
                w.setOutput(out);
                w.write(null, new IIOImage(gray, null, null), p);   // metadata null: không JFIF thừa/EXIF
            }
            return bos.toByteArray();
        } catch (IOException e) {
            throw new AppException(ErrorCode.INTERNAL_ERROR, "Không nén được ảnh JPEG.", e);
        } finally {
            w.dispose();
        }
    }

    private static byte[] encodePng(BufferedImage img) {
        try {
            BufferedImage rgb = new BufferedImage(img.getWidth(), img.getHeight(), BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = rgb.createGraphics();
            g.drawImage(img, 0, 0, null);
            g.dispose();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            if (!ImageIO.write(rgb, "png", bos)) throw new IOException("không có bộ ghi PNG");
            return bos.toByteArray();
        } catch (IOException e) {
            throw new AppException(ErrorCode.INTERNAL_ERROR, "Không chuyển được ảnh sang PNG.", e);
        }
    }

    /** "jpeg" | "png" | "gif" | "bmp" | ... theo reader nhận dạng; không nhận ra -> VALIDATION_ERROR. */
    static String detectFormat(byte[] data) {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(data))) {
            Iterator<ImageReader> it = ImageIO.getImageReaders(in);
            if (!it.hasNext()) throw bad("Không nhận dạng được định dạng ảnh. Hãy chọn tệp JPEG, PNG, GIF hoặc BMP.");
            ImageReader r = it.next();
            try {
                return r.getFormatName().toLowerCase(Locale.ROOT);
            } finally {
                r.dispose();
            }
        } catch (IOException e) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Không đọc được tệp ảnh.", e);
        }
    }

    public static String sha256Hex(byte[] data) { return HexFormat.of().formatHex(sha256(data)); }

    /** 8 byte đầu của SHA-256: "thẻ nhận dạng" ảnh ghi trên thẻ để đối chiếu nhanh với CSDL. */
    public static byte[] tagOf(byte[] data) {
        byte[] h = sha256(data);
        byte[] t = new byte[8];
        System.arraycopy(h, 0, t, 0, 8);
        return t;
    }

    private static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static AppException bad(String m) { return new AppException(ErrorCode.VALIDATION_ERROR, m); }
}
