package com.smartresident.ui.screens;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.photo.PhotoCodec;
import com.smartresident.ui.theme.Icons;
import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

/** Khung xem ảnh bưu phẩm (cắt vừa khung, bo góc); bấm vào ảnh để phóng to. Kèm tiện ích chọn tệp ảnh. */
final class ParcelPhotoView extends JComponent {
    private BufferedImage image;
    private static File lastDir;

    ParcelPhotoView(int w, int h) {
        setPreferredSize(new Dimension(w, h));
        setMinimumSize(new Dimension(w, h));
        setMaximumSize(new Dimension(w, h));
        addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) { if (image != null) zoom(); }
        });
    }

    void setImage(BufferedImage img) {
        image = img;
        setCursor(Cursor.getPredefinedCursor(img == null ? Cursor.DEFAULT_CURSOR : Cursor.HAND_CURSOR));
        setToolTipText(img == null ? null : "Bấm để xem ảnh lớn");
        repaint();
    }

    BufferedImage image() { return image; }

    @Override protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        int w = getWidth(), h = getHeight();
        RoundRectangle2D box = new RoundRectangle2D.Float(0, 0, w - 1, h - 1, 12, 12);
        g2.setColor(Theme.HOVER_BG);
        g2.fill(box);
        if (image != null) {
            Shape old = g2.getClip();
            g2.clip(box);
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            int iw = image.getWidth(), ih = image.getHeight();
            double s = Math.max((double) w / iw, (double) h / ih);   // cover
            int dw = (int) Math.round(iw * s), dh = (int) Math.round(ih * s);
            g2.drawImage(image, (w - dw) / 2, (h - dh) / 2, dw, dh, null);
            g2.setClip(old);
        } else {
            Icons.get("box", 28, Theme.TEXT_DISABLED).paintIcon(this, g2, (w - 28) / 2, h / 2 - 24);
            g2.setFont(Theme.FONT_SMALL);
            g2.setColor(Theme.TEXT_SECONDARY);
            String t = "Chưa có ảnh bưu phẩm";
            g2.drawString(t, (w - g2.getFontMetrics().stringWidth(t)) / 2, h / 2 + 22);
        }
        g2.setColor(Theme.BORDER);
        g2.draw(box);
        g2.dispose();
    }

    private void zoom() {
        Window owner = SwingUtilities.getWindowAncestor(this);
        JDialog d = new JDialog(owner, "Ảnh bưu phẩm", Dialog.ModalityType.APPLICATION_MODAL);
        Dimension scr = Toolkit.getDefaultToolkit().getScreenSize();
        int maxW = (int) (scr.width * 0.7), maxH = (int) (scr.height * 0.75);
        double s = Math.min(1.0, Math.min((double) maxW / image.getWidth(), (double) maxH / image.getHeight()));
        int dw = (int) (image.getWidth() * s), dh = (int) (image.getHeight() * s);
        JLabel l = new JLabel(new ImageIcon(image.getScaledInstance(dw, dh, Image.SCALE_SMOOTH)));
        d.setContentPane(l);
        d.pack();
        d.setLocationRelativeTo(owner);
        d.setVisible(true);
    }

    /** Hộp chọn tệp ảnh; trả về byte (đã kiểm tra dung lượng) hoặc null nếu hủy. @throws AppException nếu tệp quá lớn / không đọc được. */
    static byte[] chooseFile(Component parent) {
        JFileChooser fc = new JFileChooser(lastDir);
        fc.setDialogTitle("Chọn ảnh bưu phẩm");
        fc.setAcceptAllFileFilterUsed(false);
        fc.setFileFilter(new FileNameExtensionFilter("Ảnh (JPG, PNG, GIF, BMP)", "jpg", "jpeg", "png", "gif", "bmp"));
        if (fc.showOpenDialog(SwingUtilities.getWindowAncestor(parent)) != JFileChooser.APPROVE_OPTION) return null;
        File f = fc.getSelectedFile();
        lastDir = f.getParentFile();
        if (f.length() > com.smartresident.parcel.service.ParcelPhotoService.MAX_FILE_BYTES) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Ảnh quá lớn. Tối đa 10 MB.");
        }
        try {
            return Files.readAllBytes(f.toPath());
        } catch (IOException e) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Không đọc được tệp ảnh.", e);
        }
    }

    static BufferedImage decode(byte[] data) { return PhotoCodec.decode(data); }
}
