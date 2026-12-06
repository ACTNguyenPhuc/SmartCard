package com.smartresident.ui.components;

import com.smartresident.ui.theme.Icons;
import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;

/**
 * Nút theo Figma: primary / secondary / danger / text(link), icon trái tùy chọn, 4 trạng thái
 * (normal, hover, pressed, disabled) cấu hình qua FlatLaf style. Chiều cao 36.
 */
public final class Buttons {
    private Buttons() {}

    public static JButton primary(String text) { return primary(text, null); }
    public static JButton primary(String text, String icon) {
        return make(text, icon, Theme.PRIMARY, Color.WHITE, Theme.PRIMARY, Theme.PRIMARY_HOVER, Theme.PRIMARY_PRESSED,
                Theme.PRIMARY, Theme.PRIMARY_HOVER, Theme.PRIMARY_PRESSED, Theme.PRIMARY_DISABLED, Color.WHITE, Theme.PRIMARY_DISABLED);
    }

    public static JButton secondary(String text) { return secondary(text, null); }
    public static JButton secondary(String text, String icon) {
        return make(text, icon, Theme.SURFACE, Theme.TEXT, Theme.BORDER, Theme.HOVER_BG, Theme.BORDER,
                Theme.hex("#CBD5E1"), Theme.hex("#CBD5E1"), Theme.hex("#94A3B8"), Theme.SURFACE, Theme.TEXT_DISABLED, Theme.BORDER);
    }

    public static JButton danger(String text) { return danger(text, null); }
    public static JButton danger(String text, String icon) {
        return make(text, icon, Theme.DANGER, Color.WHITE, Theme.DANGER, Theme.DANGER_HOVER, Theme.DANGER_PRESSED,
                Theme.DANGER, Theme.DANGER_HOVER, Theme.DANGER_PRESSED, Theme.DANGER_DISABLED, Color.WHITE, Theme.DANGER_DISABLED);
    }

    /** Nút chữ (link xanh, không nền) — dùng cho "Xem", "Sửa", "Hủy"... */
    public static JButton text(String text) { return text(text, null); }
    public static JButton text(String text, String icon) {
        Color none = Theme.alpha(Theme.SURFACE, 0);
        return make(text, icon, none, Theme.PRIMARY, none, Theme.hex("#EFF6FF"), Theme.hex("#DBEAFE"),
                none, none, none, none, Theme.TEXT_DISABLED, none);
    }

    /** Nút chỉ có icon (toolbar / đóng dialog). */
    public static JButton icon(String icon, String tooltip) {
        Color none = Theme.alpha(Theme.SURFACE, 0);
        JButton b = make(null, icon, none, Theme.TEXT_SECONDARY, none, Theme.HOVER_BG, Theme.BORDER,
                none, none, none, none, Theme.TEXT_DISABLED, none);
        b.setToolTipText(tooltip);
        b.putClientProperty("FlatLaf.style", style(none, Theme.TEXT_SECONDARY, none, Theme.HOVER_BG, Theme.BORDER, none, none, none, none,
                Theme.TEXT_DISABLED, none, "margin:6,6,6,6;minimumWidth:28;minimumHeight:28"));
        return b;
    }

    /** Đổi nút sang trạng thái bận (vô hiệu + đổi chữ) và ngược lại. */
    public static void busy(JButton b, boolean busy, String busyText) {
        if (busy) {
            b.putClientProperty("src.text", b.getText());
            if (busyText != null) b.setText(busyText);
            b.setEnabled(false);
        } else {
            Object t = b.getClientProperty("src.text");
            if (t instanceof String) b.setText((String) t);
            b.setEnabled(true);
        }
    }

    private static JButton make(String text, String icon, Color bg, Color fg, Color border, Color hoverBg, Color pressedBg,
                                Color borderCol, Color hoverBorder, Color pressedBorder, Color disabledBg, Color disabledFg, Color disabledBorder) {
        JButton b = new JButton(text);
        b.setFont(Theme.FONT_BODY.deriveFont(Font.PLAIN, 13f));
        b.setFocusable(true);
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.putClientProperty("FlatLaf.style", style(bg, fg, border, hoverBg, pressedBg, hoverBorder, pressedBorder, disabledBg, disabledBg,
                disabledFg, disabledBorder, "margin:6,16,6,16;minimumHeight:" + Theme.CONTROL_HEIGHT + ";iconTextGap:8"));
        if (icon != null) {
            b.setIcon(Icons.get(icon, 14, fg));
            b.setDisabledIcon(Icons.get(icon, 14, disabledFg));
            if (text == null) b.setIconTextGap(0);
        }
        return b;
    }

    private static String style(Color bg, Color fg, Color border, Color hoverBg, Color pressedBg, Color hoverBorder, Color pressedBorder,
                                Color disabledBg, Color unused, Color disabledFg, Color disabledBorder, String extra) {
        return "background:" + Theme.hex(bg) + ";foreground:" + Theme.hex(fg)
                + ";borderColor:" + Theme.hex(border) + ";hoverBorderColor:" + Theme.hex(hoverBorder) + ";pressedBorderColor:" + Theme.hex(pressedBorder)
                + ";hoverBackground:" + Theme.hex(hoverBg) + ";pressedBackground:" + Theme.hex(pressedBg)
                + ";disabledBackground:" + Theme.hex(disabledBg) + ";disabledText:" + Theme.hex(disabledFg)
                + ";disabledBorderColor:" + Theme.hex(disabledBorder) + ";focusedBorderColor:" + Theme.hex(Theme.PRIMARY)
                + ";default.background:" + Theme.hex(bg) + ";default.foreground:" + Theme.hex(fg)
                + ";default.borderColor:" + Theme.hex(border) + ";default.hoverBorderColor:" + Theme.hex(hoverBorder)
                + ";default.pressedBorderColor:" + Theme.hex(pressedBorder)
                + ";default.hoverBackground:" + Theme.hex(hoverBg) + ";default.pressedBackground:" + Theme.hex(pressedBg)
                + ";default.focusedBorderColor:" + Theme.hex(border) + ";default.focusColor:" + Theme.hex(Theme.alpha(Theme.PRIMARY, 90))
                + ";default.boldText:false"
                + ";focusWidth:1;arc:" + Theme.ARC + ";" + extra;
    }
}
