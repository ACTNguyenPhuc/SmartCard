package com.smartresident.ui.screens;

import com.smartresident.ui.components.Banner;
import com.smartresident.ui.components.FormDialog;
import com.smartresident.ui.components.FormField;
import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;
import java.util.Arrays;

/**
 * Hỏi PUK (tùy chọn) để khóa luôn thẻ trên chip khi khóa/thu hồi thẻ đang nằm trong reader và khớp hồ sơ.
 * "Bỏ qua" hoặc để trống = chỉ khóa trong CSDL. PUK trả về dạng byte ASCII; người gọi không cần xóa vì service tự xóa
 * ({@code ChipOptions}), nhưng nếu không dùng thì nên {@code Arrays.fill}.
 */
final class CardPukDialog extends FormDialog {
    private final String message;
    private JPasswordField puk;
    private FormField field;
    private byte[] result;

    private CardPukDialog(Component parent, String title, String subtitle, String message) {
        super(parent, title, subtitle);
        this.message = message;
        setOkText("Khóa cả chip").setCancelText("Bỏ qua").setBodyWidth(480);
    }

    /** Dialog chưa hiển thị (chụp ảnh/kiểm giao diện). */
    static FormDialog create(Component parent, String title, String subtitle, String message) {
        return new CardPukDialog(parent, title, subtitle, message);
    }

    /** @return PUK 8 chữ số (ASCII) hoặc null nếu bỏ qua. */
    static byte[] ask(Component parent, String title, String subtitle, String message) {
        CardPukDialog d = new CardPukDialog(parent, title, subtitle, message);
        return d.showDialog() ? d.result : null;
    }

    @Override protected JComponent createBody() {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        Banner b = new Banner(Theme.Tone.INFO, message, 410);
        b.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(b);
        p.add(Box.createVerticalStrut(12));
        puk = new JPasswordField();
        puk.putClientProperty("JPasswordField.showRevealButton", false);
        puk.putClientProperty("JTextField.placeholderText", "8 chữ số (để trống để bỏ qua)");
        puk.setPreferredSize(new Dimension(260, Theme.CONTROL_HEIGHT));
        field = new FormField("Mã PUK (tùy chọn)", puk).setHelper("PUK chỉ được gửi tới thẻ, không lưu và không ghi log.");
        field.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(field);
        return p;
    }

    @Override protected String validateForm() {
        char[] c = puk.getPassword();
        try {
            if (c.length != 0 && !CardUi.allDigits(c, 8, 8)) {
                field.setError("PUK gồm đúng 8 chữ số");
                return "Mã PUK không hợp lệ.";
            }
            field.clearError();
            return null;
        } finally {
            Arrays.fill(c, '\0');
        }
    }

    @Override protected boolean onOk() {
        char[] c = puk.getPassword();
        try {
            result = c.length == 0 ? null : CardUi.asciiBytes(c);
        } finally {
            Arrays.fill(c, '\0');
        }
        return true;
    }

    @Override protected void onClosed() { if (puk != null) puk.setText(""); }
}
