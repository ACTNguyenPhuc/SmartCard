package com.smartresident.ui.screens;

import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.FormDialog;
import com.smartresident.ui.components.Toaster;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Html;

import javax.swing.*;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.UUID;

/** Tiện ích dùng chung cho các màn hình thẻ (UI-05/UI-06): định dạng, nhãn trường, chuyển PIN/PUK. Không chứa nghiệp vụ. */
final class CardUi {
    private CardUi() {}

    static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss");

    static String date(LocalDateTime t) { return t == null ? "—" : DATE.format(t); }

    static String dateTime(LocalDateTime t) { return t == null ? "—" : DATE_TIME.format(t); }

    static String dateTime(Instant t) {
        return t == null ? "—" : DATE_TIME.format(LocalDateTime.ofInstant(t, ZoneId.systemDefault()));
    }

    /** 8 ký tự đầu của UUID, in hoa (hiển thị rút gọn). */
    static String shortId(UUID id) { return id == null ? "—" : id.toString().substring(0, 8).toUpperCase(); }

    static String orDash(String s) { return s == null || s.isBlank() ? "—" : s; }

    /** Nhãn trường nhỏ màu xám (11). */
    static JLabel fieldLabel(String text) {
        JLabel l = Theme.label(text, Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        l.setBorder(BorderFactory.createEmptyBorder(10, 0, 2, 0));
        return l;
    }

    /** Giá trị trường (13, đậm vừa); văn bản dài tự xuống dòng theo {@code wrapWidth} (0 = một dòng). */
    static JLabel fieldValue(String text, int wrapWidth) {
        JLabel l = new JLabel(wrapWidth > 0 ? Html.wrap(orDash(text), wrapWidth) : orDash(text));
        l.setFont(Theme.font(13, Font.PLAIN));
        l.setForeground(Theme.TEXT);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }

    /** Giá trị dạng mã/kỹ thuật (monospace). */
    static JLabel mono(String text, int wrapWidth) {
        JLabel l = new JLabel(wrapWidth > 0 ? Html.wrap(orDash(text), wrapWidth) : orDash(text));
        l.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        l.setForeground(Theme.TEXT);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }

    /** Sao chép văn bản vào clipboard; trả false nếu không có clipboard (headless). */
    static boolean copy(String text) {
        try {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
            return true;
        } catch (HeadlessException | IllegalStateException | SecurityException e) {
            return false;
        }
    }

    /** PUK/PIN dạng ký tự số -> byte ASCII (người gọi tự xóa mảng). */
    static byte[] asciiBytes(char[] c) {
        byte[] b = new byte[c.length];
        for (int i = 0; i < c.length; i++) b[i] = (byte) c[i];
        return b;
    }

    static boolean allDigits(char[] c, int min, int max) {
        if (c == null || c.length < min || c.length > max) return false;
        for (char ch : c) if (ch < '0' || ch > '9') return false;
        return true;
    }

    static void wipe(char[]... arrays) {
        for (char[] a : arrays) if (a != null) Arrays.fill(a, '\0');
    }

    static void wipe(byte[] a) { if (a != null) Arrays.fill(a, (byte) 0); }

    /** Cửa sổ chứa component (hoặc null). */
    static Window windowOf(Component c) { return c == null ? null : SwingUtilities.getWindowAncestor(c); }

    /** Hộp thoại xem đầy đủ public key (hex kỹ thuật) + fingerprint, có nút sao chép. Không chứa khóa riêng. */
    static void showKey(Component parent, String title, String subtitle, String hex, String fingerprint) {
        if (hex == null) return;
        FormDialog dlg = new FormDialog(parent, title, subtitle);
        dlg.setOkText("Đóng").setShowCancel(false).setBodyWidth(520);
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.add(fieldLabel("Public key (hex, 65 byte)"));
        p.add(textBox(hex, 4));
        p.add(fieldLabel("Fingerprint SHA-256 của public key"));
        p.add(textBox(fingerprint == null ? "—" : fingerprint, 2));
        JLabel note = Theme.label("Chỉ khóa công khai được hiển thị; khóa riêng không bao giờ rời khỏi thẻ.", Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
        note.setAlignmentX(Component.LEFT_ALIGNMENT);
        note.setBorder(BorderFactory.createEmptyBorder(10, 0, 0, 0));
        p.add(note);
        dlg.setBody(p);
        JButton copy = Buttons.secondary("Sao chép", "copy");
        copy.addActionListener(e -> {
            if (copy(hex)) Toaster.success(parent, "Đã sao chép public key (hex).");
            else Toaster.warn(parent, "Không truy cập được clipboard.");
        });
        dlg.addFooterButton(copy);
        dlg.showDialog();
    }

    private static JComponent textBox(String text, int rows) {
        JTextArea a = new JTextArea(text, rows, 40);
        a.setEditable(false);
        a.setLineWrap(true);
        a.setWrapStyleWord(false);
        a.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        a.setBackground(Theme.BG);
        a.setForeground(Theme.TEXT);
        a.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));
        JScrollPane sp = new JScrollPane(a);
        sp.setBorder(BorderFactory.createLineBorder(Theme.BORDER));
        sp.setAlignmentX(Component.LEFT_ALIGNMENT);
        return sp;
    }

    /** Cột dọc (BoxLayout Y) bám chiều rộng viewport của JScrollPane, chiều cao theo nội dung — tránh bị cắt ngang/giãn dọc. */
    static JPanel column() { return new Column(); }

    private static final class Column extends JPanel implements Scrollable {
        Column() {
            setOpaque(false);
            setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        }

        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle r, int o, int d) { return 16; }
        @Override public int getScrollableBlockIncrement(Rectangle r, int o, int d) { return Math.max(16, r.height - 16); }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }
}
