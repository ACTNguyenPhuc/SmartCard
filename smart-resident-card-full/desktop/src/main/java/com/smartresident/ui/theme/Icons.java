package com.smartresident.ui.theme;

import com.formdev.flatlaf.extras.FlatSVGIcon;

import javax.swing.*;
import java.awt.*;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Icon Font Awesome Free (SVG) từ classpath {@code /icons/fa/<tên>.svg}. Tải thêm bằng tools/fa-icon.ps1 (xem docs/ICONS.md).
 * Tên: "user", "magnifying-glass"; style khác solid: "regular-circle", "brands-github".
 * Thiếu file -> icon rỗng cùng kích thước + cảnh báo một lần (không ném lỗi).
 */
public final class Icons {
    private Icons() {}

    private static final Map<String, Icon> CACHE = new ConcurrentHashMap<>();
    private static final Set<String> WARNED = ConcurrentHashMap.newKeySet();

    /** Icon màu xám phụ (TEXT_SECONDARY). */
    public static Icon get(String name, int size) { return get(name, size, Theme.TEXT_SECONDARY); }

    public static Icon get(String name, int size, Color color) {
        if (name == null || name.isEmpty()) return new Blank(size);
        if (color == null) color = Theme.TEXT_SECONDARY;
        String key = name + "|" + size + "|" + Integer.toHexString(color.getRGB());
        Icon cached = CACHE.get(key);
        if (cached != null) return cached;
        Icon icon = create(name, size, color);
        CACHE.put(key, icon);
        return icon;
    }

    public static boolean exists(String name) {
        return name != null && Icons.class.getResource("/icons/fa/" + name + ".svg") != null;
    }

    /** Xóa cache (sau khi đổi theme). */
    public static void clearCache() { CACHE.clear(); }

    private static Icon create(String name, int size, Color color) {
        String path = "icons/fa/" + name + ".svg";
        if (Icons.class.getClassLoader().getResource(path) == null) {
            if (WARNED.add(name)) System.err.println("[Icons] Thiếu icon '" + name + "' (" + path + "). Chạy tools/fa-icon.ps1 " + name);
            return new Blank(size);
        }
        try {
            FlatSVGIcon icon = new FlatSVGIcon(path, size, size, Icons.class.getClassLoader());
            final Color c = color;
            icon.setColorFilter(new FlatSVGIcon.ColorFilter(old -> c));
            return icon;
        } catch (Throwable t) {
            if (WARNED.add(name)) System.err.println("[Icons] Không nạp được icon '" + name + "': " + t);
            return new Blank(size);
        }
    }

    /** Icon rỗng giữ chỗ. */
    private static final class Blank implements Icon {
        private final int size;
        Blank(int size) { this.size = size; }
        @Override public void paintIcon(Component c, Graphics g, int x, int y) { /* trống */ }
        @Override public int getIconWidth() { return size; }
        @Override public int getIconHeight() { return size; }
    }
}
