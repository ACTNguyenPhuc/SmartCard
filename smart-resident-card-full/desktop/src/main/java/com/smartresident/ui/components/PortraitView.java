package com.smartresident.ui.components;

import com.smartresident.ui.theme.Icons;
import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;

/**
 * Khung ảnh chân dung vuông bo góc. Ảnh được cắt vuông giữa (cover) và vẽ mượt; chưa có ảnh thì hiện hình người xám.
 * {@code pixelated}: phóng ảnh 64×64 của thẻ bằng nearest-neighbor để thấy đúng điểm ảnh trên thẻ.
 */
public class PortraitView extends JComponent {
    private final int size;
    private BufferedImage image;
    private boolean pixelated;
    private String placeholderIcon = "user";

    public PortraitView(int size) {
        this.size = size;
        setOpaque(false);
        setPreferredSize(new Dimension(size, size));
        setMinimumSize(new Dimension(size, size));
        setMaximumSize(new Dimension(size, size));
    }

    public PortraitView setImage(BufferedImage img) {
        this.image = img;
        repaint();
        return this;
    }

    public PortraitView setPixelated(boolean p) { this.pixelated = p; return this; }

    public PortraitView setPlaceholderIcon(String icon) { this.placeholderIcon = icon; return this; }

    public BufferedImage image() { return image; }

    @Override protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        int w = getWidth(), h = getHeight();
        float arc = Math.max(10, size / 8f);
        RoundRectangle2D box = new RoundRectangle2D.Float(0, 0, w - 1, h - 1, arc, arc);
        g2.setColor(Theme.HOVER_BG);
        g2.fill(box);
        if (image != null) {
            Shape old = g2.getClip();
            g2.clip(box);
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, pixelated
                    ? RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR : RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            int iw = image.getWidth(), ih = image.getHeight();
            int side = Math.min(iw, ih);
            g2.drawImage(image, 0, 0, w, h, (iw - side) / 2, (ih - side) / 2, (iw + side) / 2, (ih + side) / 2, null);
            g2.setClip(old);
        } else {
            int is = Math.max(16, size / 2);
            Icons.get(placeholderIcon, is, Theme.TEXT_DISABLED).paintIcon(this, g2, (w - is) / 2, (h - is) / 2);
        }
        g2.setColor(Theme.BORDER);
        g2.draw(box);
        g2.dispose();
    }
}
