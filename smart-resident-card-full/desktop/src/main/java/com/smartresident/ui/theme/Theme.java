package com.smartresident.ui.theme;

import com.formdev.flatlaf.FlatDarkLaf;
import com.formdev.flatlaf.FlatLaf;
import com.formdev.flatlaf.FlatLightLaf;

import javax.swing.*;
import java.awt.*;
import java.util.HashMap;
import java.util.Map;

/**
 * Design tokens (ARCHITECTURE §5) + cài đặt FlatLaf. Màu là biến static (đổi được khi {@link #setDark(boolean)});
 * component tự vẽ nên đọc màu lúc paint. Cửa sổ đã tạo được làm mới bằng updateComponentTreeUI.
 * Dark theme: bản tối thiểu (token + FlatDarkLaf); màn hình nên đọc màu từ Theme thay vì hard-code.
 */
public final class Theme {
    private Theme() {}

    // ---- Kích thước / spacing (lưới 8px) ----
    public static final int ARC = 6;
    public static final int SP_XS = 4, SP_S = 8, SP_M = 12, SP_L = 16, SP_XL = 24, SP_XXL = 32;
    public static final int SIDEBAR_WIDTH = 220, TOPBAR_HEIGHT = 56, STATUSBAR_HEIGHT = 28;
    public static final int ROW_HEIGHT = 40, CONTROL_HEIGHT = 36;

    // ---- Màu (light mặc định) ----
    public static Color PRIMARY, PRIMARY_HOVER, PRIMARY_PRESSED, PRIMARY_DISABLED;
    public static Color SUCCESS, SUCCESS_BG, WARNING, WARNING_BG, DANGER, DANGER_BG, NEUTRAL, NEUTRAL_BG;
    public static Color INFO_BG;
    public static Color BG, SURFACE, BORDER, TEXT, TEXT_SECONDARY, TEXT_DISABLED;
    public static Color SIDEBAR_ACTIVE_BG, HOVER_BG, TABLE_HEADER_BG, TABLE_ZEBRA, TABLE_SELECTION;
    public static Color DANGER_HOVER, DANGER_PRESSED, DANGER_DISABLED;

    // ---- Font ----
    public static final String FONT_FAMILY = pickFamily();
    public static final Font FONT_BODY = font(12, Font.PLAIN);          // body 12
    public static final Font FONT_SMALL = font(11, Font.PLAIN);         // chip, helper
    public static final Font FONT_LABEL = font(13, Font.PLAIN);         // label 13
    public static final Font FONT_LABEL_BOLD = font(13, Font.BOLD);
    public static final Font FONT_TABLE_HEADER = font(13, Font.BOLD);   // table header 13 bold
    public static final Font FONT_SECTION = font(16, Font.BOLD);        // section 16 bold
    public static final Font FONT_TITLE = font(20, Font.BOLD);          // title 20 bold
    public static final Font FONT_KPI = font(24, Font.BOLD);

    /** Tông màu ngữ nghĩa dùng cho badge / chip / banner. */
    public enum Tone {
        SUCCESS, WARNING, DANGER, NEUTRAL, INFO;
        public Color fg() {
            switch (this) {
                case SUCCESS: return Theme.SUCCESS;
                case WARNING: return Theme.WARNING;
                case DANGER: return Theme.DANGER;
                case INFO: return Theme.PRIMARY;
                default: return Theme.NEUTRAL;
            }
        }
        public Color bg() {
            switch (this) {
                case SUCCESS: return Theme.SUCCESS_BG;
                case WARNING: return Theme.WARNING_BG;
                case DANGER: return Theme.DANGER_BG;
                case INFO: return Theme.INFO_BG;
                default: return Theme.NEUTRAL_BG;
            }
        }
    }

    private static boolean dark = false;
    static { applyTokens(); }

    public static boolean isDark() { return dark; }

    /** Bật/tắt dark theme. Gọi sớm (trước khi dựng UI) là tốt nhất; nếu gọi sau, cửa sổ đang mở được cập nhật. */
    public static void setDark(boolean value) {
        if (dark == value) return;
        dark = value;
        applyTokens();
        if (UIManager.getLookAndFeel() instanceof FlatLaf) {
            applyLookAndFeel();
            for (Window w : Window.getWindows()) SwingUtilities.updateComponentTreeUI(w);
        }
    }

    private static void applyTokens() {
        PRIMARY = hex("#2563EB"); PRIMARY_HOVER = hex("#1D4ED8"); PRIMARY_PRESSED = hex("#1E40AF"); PRIMARY_DISABLED = hex("#93C5FD");
        DANGER_HOVER = hex("#B91C1C"); DANGER_PRESSED = hex("#991B1B"); DANGER_DISABLED = hex("#FCA5A5");
        if (!dark) {
            SUCCESS = hex("#16A34A"); SUCCESS_BG = hex("#DCFCE7");
            WARNING = hex("#D97706"); WARNING_BG = hex("#FEF3C7");
            DANGER = hex("#DC2626"); DANGER_BG = hex("#FEE2E2");
            NEUTRAL = hex("#6B7280"); NEUTRAL_BG = hex("#F3F4F6");
            INFO_BG = hex("#E0E7FF");
            BG = hex("#F8FAFC"); SURFACE = hex("#FFFFFF"); BORDER = hex("#E2E8F0");
            TEXT = hex("#0F172A"); TEXT_SECONDARY = hex("#64748B"); TEXT_DISABLED = hex("#94A3B8");
            SIDEBAR_ACTIVE_BG = hex("#E0E7FF"); HOVER_BG = hex("#F1F5F9");
            TABLE_HEADER_BG = hex("#F8FAFC"); TABLE_ZEBRA = hex("#FBFCFE"); TABLE_SELECTION = hex("#EFF6FF");
        } else {
            SUCCESS = hex("#4ADE80"); SUCCESS_BG = hex("#14532D");
            WARNING = hex("#FBBF24"); WARNING_BG = hex("#78350F");
            DANGER = hex("#F87171"); DANGER_BG = hex("#7F1D1D");
            NEUTRAL = hex("#9CA3AF"); NEUTRAL_BG = hex("#374151");
            INFO_BG = hex("#1E3A8A");
            BG = hex("#0F172A"); SURFACE = hex("#1E293B"); BORDER = hex("#334155");
            TEXT = hex("#F1F5F9"); TEXT_SECONDARY = hex("#94A3B8"); TEXT_DISABLED = hex("#64748B");
            SIDEBAR_ACTIVE_BG = hex("#1E3A8A"); HOVER_BG = hex("#273449");
            TABLE_HEADER_BG = hex("#243247"); TABLE_ZEBRA = hex("#223047"); TABLE_SELECTION = hex("#1E3A8A");
        }
    }

    // ---- Tiện ích màu / font ----
    public static Color hex(String s) {
        String h = s.startsWith("#") ? s.substring(1) : s;
        if (h.length() == 8) {
            long v = Long.parseLong(h, 16);
            return new Color((int) ((v >> 24) & 0xFF), (int) ((v >> 16) & 0xFF), (int) ((v >> 8) & 0xFF), (int) (v & 0xFF));
        }
        return new Color(Integer.parseInt(h, 16));
    }

    /** "#RRGGBB" hoặc "#RRGGBBAA" (định dạng FlatLaf style hiểu được). */
    public static String hex(Color c) {
        if (c.getAlpha() == 255) return String.format("#%02X%02X%02X", c.getRed(), c.getGreen(), c.getBlue());
        return String.format("#%02X%02X%02X%02X", c.getRed(), c.getGreen(), c.getBlue(), c.getAlpha());
    }

    public static Color alpha(Color c, int a) { return new Color(c.getRed(), c.getGreen(), c.getBlue(), a); }

    public static Font font(float size, int style) { return new Font(FONT_FAMILY, style, Math.round(size)); }

    private static String pickFamily() {
        try {
            java.util.Set<String> fams = new java.util.HashSet<>(
                    java.util.Arrays.asList(GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()));
            for (String f : new String[]{"Segoe UI", "Inter"}) if (fams.contains(f)) return f;
        } catch (Throwable ignored) { /* môi trường không có font enumeration */ }
        return Font.SANS_SERIF;
    }

    /** JLabel nhanh với font/màu theo token. */
    public static JLabel label(String text, Font font, Color color) {
        JLabel l = new JLabel(text);
        l.setFont(font);
        l.setForeground(color);
        return l;
    }

    // ---- Look & Feel ----
    public static void applyLookAndFeel() {
        try {
            Map<String, String> extra = new HashMap<>();
            extra.put("@accentColor", hex(PRIMARY));
            extra.put("@foreground", hex(TEXT));
            extra.put("@background", hex(BG));
            FlatLaf.setGlobalExtraDefaults(extra);

            UIManager.put("defaultFont", FONT_BODY);
            UIManager.put("Component.arc", ARC);
            UIManager.put("Button.arc", ARC);
            UIManager.put("TextComponent.arc", ARC);
            UIManager.put("CheckBox.arc", 4);
            UIManager.put("ProgressBar.arc", 999);
            UIManager.put("Component.focusWidth", 0);
            UIManager.put("Component.innerFocusWidth", 0);
            UIManager.put("Button.focusWidth", 1);
            UIManager.put("Component.borderColor", BORDER);
            UIManager.put("Component.disabledBorderColor", BORDER);
            UIManager.put("Component.focusedBorderColor", PRIMARY);
            UIManager.put("Component.focusColor", alpha(PRIMARY, 90));
            UIManager.put("Component.error.borderColor", DANGER);
            UIManager.put("Component.error.focusedBorderColor", DANGER);
            UIManager.put("Component.warning.borderColor", WARNING);

            UIManager.put("Panel.background", BG);
            UIManager.put("Label.foreground", TEXT);
            UIManager.put("TextField.margin", new Insets(8, 10, 8, 10));
            UIManager.put("PasswordField.margin", new Insets(8, 10, 8, 10));
            UIManager.put("FormattedTextField.margin", new Insets(8, 10, 8, 10));
            UIManager.put("TextArea.margin", new Insets(6, 10, 6, 10));
            UIManager.put("ComboBox.padding", new Insets(8, 10, 8, 6));
            UIManager.put("Spinner.padding", new Insets(8, 10, 8, 6));
            UIManager.put("TextField.background", SURFACE);
            UIManager.put("PasswordField.background", SURFACE);
            UIManager.put("TextArea.background", SURFACE);
            UIManager.put("ComboBox.background", SURFACE);
            UIManager.put("Spinner.background", SURFACE);
            UIManager.put("TextField.placeholderForeground", TEXT_DISABLED);
            UIManager.put("Button.background", SURFACE);

            UIManager.put("Table.background", SURFACE);
            UIManager.put("Table.foreground", TEXT);
            UIManager.put("Table.selectionBackground", TABLE_SELECTION);
            UIManager.put("Table.selectionForeground", TEXT);
            UIManager.put("Table.selectionInactiveBackground", TABLE_SELECTION);
            UIManager.put("Table.selectionInactiveForeground", TEXT);
            UIManager.put("Table.gridColor", BORDER);
            UIManager.put("Table.rowHeight", ROW_HEIGHT);
            UIManager.put("Table.showHorizontalLines", true);
            UIManager.put("Table.showVerticalLines", false);
            UIManager.put("Table.intercellSpacing", new Dimension(0, 1));
            UIManager.put("Table.alternateRowColor", TABLE_ZEBRA);
            UIManager.put("Table.cellMargins", new Insets(4, 12, 4, 12));
            UIManager.put("TableHeader.background", TABLE_HEADER_BG);
            UIManager.put("TableHeader.foreground", TEXT_SECONDARY);
            UIManager.put("TableHeader.font", FONT_TABLE_HEADER);
            UIManager.put("TableHeader.bottomSeparatorColor", BORDER);
            UIManager.put("TableHeader.separatorColor", TABLE_HEADER_BG);
            UIManager.put("TableHeader.height", ROW_HEIGHT);
            UIManager.put("TableHeader.cellMargins", new Insets(4, 12, 4, 12));

            UIManager.put("ScrollBar.width", 10);
            UIManager.put("ScrollBar.thumbArc", 999);
            UIManager.put("ScrollBar.thumbInsets", new Insets(2, 2, 2, 2));
            UIManager.put("ScrollBar.trackArc", 999);
            UIManager.put("ScrollBar.trackInsets", new Insets(2, 2, 2, 2));
            UIManager.put("ScrollBar.showButtons", false);
            UIManager.put("ScrollBar.thumb", dark ? hex("#475569") : hex("#CBD5E1"));
            UIManager.put("ScrollBar.hoverThumbColor", dark ? hex("#64748B") : hex("#94A3B8"));
            UIManager.put("ScrollBar.pressedThumbColor", dark ? hex("#94A3B8") : hex("#64748B"));
            UIManager.put("ScrollBar.track", alpha(BG, 0));
            UIManager.put("ScrollPane.border", BorderFactory.createEmptyBorder());

            UIManager.put("TabbedPane.tabType", "underlined");
            UIManager.put("TabbedPane.underlineColor", PRIMARY);
            UIManager.put("TabbedPane.inactiveUnderlineColor", PRIMARY);
            UIManager.put("TabbedPane.selectedForeground", PRIMARY);
            UIManager.put("TabbedPane.foreground", TEXT_SECONDARY);
            UIManager.put("TabbedPane.hoverColor", HOVER_BG);
            UIManager.put("TabbedPane.focusColor", alpha(PRIMARY, 0));
            UIManager.put("TabbedPane.tabInsets", new Insets(10, 16, 10, 16));
            UIManager.put("TabbedPane.tabHeight", 40);
            UIManager.put("TabbedPane.font", FONT_LABEL);
            UIManager.put("TabbedPane.contentAreaColor", BORDER);
            UIManager.put("TabbedPane.showTabSeparators", false);
            UIManager.put("TabbedPane.tabSeparatorsFullHeight", false);
            UIManager.put("TabbedPane.contentSeparatorHeight", 1);

            UIManager.put("ProgressBar.foreground", PRIMARY);
            UIManager.put("ProgressBar.background", BORDER);
            UIManager.put("ProgressBar.horizontalSize", new Dimension(146, 4));
            UIManager.put("ToolTip.background", dark ? hex("#334155") : hex("#0F172A"));
            UIManager.put("ToolTip.foreground", hex("#F8FAFC"));
            UIManager.put("ToolTip.border", BorderFactory.createEmptyBorder(4, 8, 4, 8));
            UIManager.put("Separator.foreground", BORDER);
            UIManager.put("TitlePane.background", SURFACE);
            UIManager.put("TitlePane.inactiveBackground", SURFACE);
            UIManager.put("TitlePane.foreground", TEXT_SECONDARY);
            UIManager.put("TitlePane.inactiveForeground", TEXT_DISABLED);
            UIManager.put("TitlePane.unifiedBackground", false);
            UIManager.put("SplitPane.dividerSize", 6);

            if (dark) FlatDarkLaf.setup(); else FlatLightLaf.setup();
        } catch (Exception e) {
            System.err.println("[UI] Không áp dụng được FlatLaf: " + e);
        }
    }
}
