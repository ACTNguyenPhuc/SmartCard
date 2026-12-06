package com.smartresident.ui.util;

import com.smartresident.ui.theme.Theme;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;

/** Render JComponent / Window ra PNG (không cần hiển thị cửa sổ) — dùng cho UiGallery, kiểm thử giao diện. */
public final class ScreenshotUtil {
    private ScreenshotUtil() {}

    /** Render component với chiều rộng cố định; height = 0 -> theo preferred. */
    public static File render(JComponent c, int width, int height, File png) throws IOException {
        JFrame f = new JFrame();
        f.setUndecorated(true);
        JPanel content = new JPanel(new BorderLayout());
        content.setBackground(Theme.BG);
        content.add(c, BorderLayout.CENTER);
        f.setContentPane(content);
        int h = height > 0 ? height : 10;
        content.setPreferredSize(new Dimension(width, h));
        f.pack();
        if (height <= 0) {
            content.setPreferredSize(null);
            h = Math.max(10, content.getPreferredSize().height);
            content.setPreferredSize(new Dimension(width, h));
            f.pack();
        }
        BufferedImage img = paint(f.getRootPane());
        f.dispose();
        return write(img, png);
    }

    /** Render cửa sổ (JFrame/JDialog) — pack nếu chưa có kích thước; bỏ qua title bar hệ điều hành. */
    public static File renderWindow(Window w, File png) throws IOException {
        Dimension d = w.getSize();
        w.pack();   // tạo peer để layout được khi chưa hiển thị
        if (d.width > 0 && d.height > 0) w.setSize(d);
        w.validate();
        BufferedImage img = paint(((RootPaneContainer) w).getRootPane());
        return write(img, png);
    }

    private static BufferedImage paint(JRootPane root) {
        layoutDeep(root);
        com.smartresident.ui.components.Toaster.reposition(root);
        int w = Math.max(1, root.getWidth()), h = Math.max(1, root.getHeight());
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Theme.BG);
        g.fillRect(0, 0, w, h);
        root.paint(g);
        g.dispose();
        return img;
    }

    private static void layoutDeep(Component c) {
        c.doLayout();
        if (c instanceof Container) for (Component ch : ((Container) c).getComponents()) layoutDeep(ch);
    }

    private static File write(BufferedImage img, File png) throws IOException {
        File dir = png.getAbsoluteFile().getParentFile();
        if (dir != null) dir.mkdirs();
        ImageIO.write(img, "png", png);
        return png;
    }
}
