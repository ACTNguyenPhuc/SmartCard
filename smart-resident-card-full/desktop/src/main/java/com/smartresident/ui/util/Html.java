package com.smartresident.ui.util;

/** Tiện ích HTML nhỏ cho JLabel nhiều dòng. */
public final class Html {
    private Html() {}

    public static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\n", "<br>");
    }

    /** Bọc văn bản (đã escape) vào HTML với chiều rộng cố định để JLabel tự xuống dòng. */
    public static String wrap(String text, int widthPx) {
        return "<html><body style='width:" + Math.max(40, (int) (widthPx / 1.25)) + "px'>" + esc(text) + "</body></html>";
    }
}
