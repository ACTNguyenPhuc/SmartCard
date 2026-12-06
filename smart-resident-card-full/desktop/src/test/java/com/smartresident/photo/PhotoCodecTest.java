package com.smartresident.photo;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

class PhotoCodecTest {

    static BufferedImage sample(int w, int h) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setPaint(new GradientPaint(0, 0, new Color(200, 60, 40), w, h, new Color(30, 90, 200)));
        g.fillRect(0, 0, w, h);
        g.setColor(Color.WHITE);
        g.fillOval(w / 4, h / 5, w / 2, h / 2);
        g.dispose();
        return img;
    }

    static byte[] encode(BufferedImage img, String fmt) {
        try {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            ImageIO.write(img, fmt, o);
            return o.toByteArray();
        } catch (IOException e) { throw new AssertionError(e); }
    }

    static void rejects(byte[] data) {
        AppException e = assertThrows(AppException.class, () -> PhotoCodec.process(data));
        assertEquals(ErrorCode.VALIDATION_ERROR, e.code(), e.getMessage());
    }

    @Test
    void cardVersionIs64x64GrayJpegAndSmall() throws Exception {
        PhotoCodec.Processed p = PhotoCodec.process(encode(sample(640, 480), "png"));
        assertEquals(640, p.width());
        assertEquals(480, p.height());
        assertEquals("image/png", p.mimeType());
        assertTrue(p.cardData().length <= PhotoCodec.CARD_MAX_BYTES);
        assertTrue(p.cardData().length < 3000, "ảnh thẻ phải rất nhỏ, thực tế " + p.cardData().length);
        assertEquals((byte) 0xFF, p.cardData()[0]);
        assertEquals((byte) 0xD8, p.cardData()[1]);          // SOI của JPEG
        BufferedImage back = ImageIO.read(new ByteArrayInputStream(p.cardData()));
        assertEquals(64, back.getWidth());
        assertEquals(64, back.getHeight());
        assertEquals(1, back.getColorModel().getNumColorComponents(), "phải là thang xám");
        assertEquals(64, p.cardSha256().length());
        assertEquals(8, p.cardTag().length);
    }

    @Test
    void jpegInputKeptAsFullImageAndDeterministic() {
        byte[] jpg = encode(sample(300, 300), "jpg");
        PhotoCodec.Processed a = PhotoCodec.process(jpg), b = PhotoCodec.process(jpg);
        assertEquals("image/jpeg", a.mimeType());
        assertArrayEquals(jpg, a.fullData());
        assertArrayEquals(a.cardData(), b.cardData());
        assertEquals(a.cardSha256(), b.cardSha256());
    }

    @Test
    void nonSquareImageIsCoverCroppedToSquare() throws Exception {
        PhotoCodec.Processed p = PhotoCodec.process(encode(sample(900, 300), "png"));
        BufferedImage back = ImageIO.read(new ByteArrayInputStream(p.cardData()));
        assertEquals(64, back.getWidth());
        assertEquals(64, back.getHeight());
    }

    @Test
    void rejectsInvalidFiles() {
        rejects(null);
        rejects(new byte[0]);
        rejects("day khong phai anh".getBytes());
        rejects(encode(sample(16, 16), "png"));                           // nhỏ hơn MIN_DIMENSION
        rejects(new byte[PhotoCodec.MAX_FILE_BYTES + 1]);                 // quá 5 MB
        byte[] cut = encode(sample(300, 300), "png");
        rejects(java.util.Arrays.copyOf(cut, cut.length / 2));            // ảnh bị cắt cụt
    }
}
