package com.smartresident.ui.components;

import com.smartresident.error.AppException;
import com.smartresident.ui.theme.Icons;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;
import com.smartresident.ui.util.Html;

import javax.swing.*;
import java.awt.*;
import java.util.Arrays;

/**
 * Dialog chuẩn (modal): confirm / info / error / reason / pin / changePin / text.
 * Các hàm *Dialog(...) trả FormDialog chưa hiển thị (dùng cho snapshot/test).
 */
public final class Dialogs {
    private Dialogs() {}

    public static final String[] DEFAULT_REASONS = {"LOST", "STOLEN", "DAMAGED", "EXPIRED", "OTHER"};

    /** Kết quả {@link #reason}. note có thể rỗng; bắt buộc khi reason == OTHER. */
    public record Reason(String reason, String note) {}

    // ---------- confirm ----------
    public static boolean confirm(Component parent, String title, String message, boolean danger) {
        return confirm(parent, title, message, danger, danger ? "Xác nhận" : "Đồng ý", "Hủy");
    }

    public static boolean confirm(Component parent, String title, String message, boolean danger, String okText, String cancelText) {
        return confirmDialog(parent, title, message, danger, okText, cancelText).showDialog();
    }

    public static FormDialog confirmDialog(Component parent, String title, String message, boolean danger, String okText, String cancelText) {
        FormDialog d = new FormDialog(parent, title, null);
        d.setOkText(okText).setCancelText(cancelText).setOkDanger(danger).setBodyWidth(440);
        d.setBody(messageBody(danger ? "triangle-exclamation" : "circle-question", danger ? Theme.DANGER : Theme.PRIMARY, message));
        return d;
    }

    // ---------- info ----------
    public static void info(Component parent, String title, String message) {
        infoDialog(parent, title, message).showDialog();
    }

    public static FormDialog infoDialog(Component parent, String title, String message) {
        FormDialog d = new FormDialog(parent, title, null);
        d.setOkText("Đóng").setShowCancel(false).setBodyWidth(440);
        d.setBody(messageBody("circle-info", Theme.PRIMARY, message));
        return d;
    }

    // ---------- error ----------
    public static void error(Component parent, AppException e) {
        if (!SwingUtilities.isEventDispatchThread()) { SwingUtilities.invokeLater(() -> error(parent, e)); return; }
        errorDialog(parent, e).showDialog();
    }

    /** Lỗi bất kỳ -> AppException an toàn rồi hiển thị. */
    public static void error(Component parent, Throwable t) { error(parent, Async.toAppException(t)); }

    public static void error(Component parent, String title, String message) {
        FormDialog d = new FormDialog(parent, title, null);
        d.setOkText("Đóng").setShowCancel(false).setBodyWidth(440);
        d.setBody(messageBody("circle-xmark", Theme.DANGER, message));
        d.showDialog();
    }

    public static FormDialog errorDialog(Component parent, AppException e) {
        FormDialog d = new FormDialog(parent, "Có lỗi xảy ra", e.code().name());
        d.setOkText("Đóng").setShowCancel(false).setBodyWidth(440);
        JPanel p = new JPanel(new BorderLayout(14, 0));
        p.setOpaque(false);
        p.add(new JLabel(Icons.get("circle-xmark", 28, Theme.DANGER)), BorderLayout.WEST);
        JPanel txt = new JPanel();
        txt.setOpaque(false);
        txt.setLayout(new BoxLayout(txt, BoxLayout.Y_AXIS));
        JLabel m = new JLabel(Html.wrap(e.getMessage(), 330));
        m.setFont(Theme.FONT_LABEL);
        m.setForeground(Theme.TEXT);
        m.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel ref = Theme.label("Mã tham chiếu: " + e.correlationId(), Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
        ref.setBorder(BorderFactory.createEmptyBorder(8, 0, 0, 0));
        ref.setAlignmentX(Component.LEFT_ALIGNMENT);
        txt.add(m);
        txt.add(ref);
        p.add(txt, BorderLayout.CENTER);
        d.setBody(p);
        return d;
    }

    // ---------- reason ----------
    /** Chọn lý do (LOST/STOLEN/DAMAGED/EXPIRED/OTHER mặc định) + ghi chú. null nếu hủy. */
    public static Reason reason(Component parent, String title, String... options) {
        return reason(parent, title, null, null, "Xác nhận", true, options);
    }

    public static Reason reason(Component parent, String title, String subtitle, String warning, String okText, boolean danger, String... options) {
        ReasonDialog d = reasonDialog(parent, title, subtitle, warning, okText, danger, options);
        return d.showDialog() ? d.result : null;
    }

    public static ReasonDialog reasonDialog(Component parent, String title, String subtitle, String warning, String okText, boolean danger, String... options) {
        ReasonDialog d = new ReasonDialog(parent, title, subtitle, warning,
                options == null || options.length == 0 ? DEFAULT_REASONS : options);
        d.setOkText(okText).setOkDanger(danger).setBodyWidth(480);
        return d;
    }

    public static final class ReasonDialog extends FormDialog {
        private final String warning;
        private final String[] options;
        private JComboBox<String> combo;
        private JTextArea note;
        private FormField noteField;
        Reason result;

        ReasonDialog(Component parent, String title, String subtitle, String warning, String[] options) {
            super(parent, title, subtitle);
            this.warning = warning;
            this.options = options;
        }

        @Override protected JComponent createBody() {
            JPanel p = new JPanel();
            p.setOpaque(false);
            p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
            combo = new JComboBox<>(options);
            FormField f1 = new FormField("Lý do", combo);
            f1.setAlignmentX(Component.LEFT_ALIGNMENT);
            p.add(f1);
            p.add(Box.createVerticalStrut(12));
            note = new JTextArea(3, 20);
            note.setLineWrap(true);
            note.setWrapStyleWord(true);
            note.putClientProperty("JTextField.placeholderText", "Mô tả thêm (bắt buộc nếu chọn OTHER)");
            JScrollPane sp = new JScrollPane(note);
            sp.setBorder(BorderFactory.createLineBorder(Theme.BORDER));
            noteField = new FormField("Ghi chú", sp);
            noteField.component().setMaximumSize(new Dimension(Integer.MAX_VALUE, 90));
            noteField.setAlignmentX(Component.LEFT_ALIGNMENT);
            p.add(noteField);
            if (warning != null) {
                p.add(Box.createVerticalStrut(12));
                Banner b = new Banner(Theme.Tone.DANGER, warning, 400);
                b.setAlignmentX(Component.LEFT_ALIGNMENT);
                p.add(b);
            }
            return p;
        }

        @Override protected String validateForm() {
            String r = (String) combo.getSelectedItem();
            if ("OTHER".equals(r) && note.getText().trim().isEmpty()) {
                noteField.setError("Vui lòng nhập ghi chú khi chọn lý do OTHER");
                return "Cần ghi chú cho lý do OTHER.";
            }
            noteField.clearError();
            return null;
        }

        @Override protected boolean onOk() {
            result = new Reason((String) combo.getSelectedItem(), note.getText().trim());
            return true;
        }
    }

    // ---------- PIN ----------
    /**
     * Hộp nhập PIN. Trả char[] (6–8 chữ số) hoặc null nếu hủy. Người gọi PHẢI Arrays.fill(pin, '\0') sau dùng.
     * @param retriesLeft số lần thử còn lại (hiện cảnh báo vàng); < 0 = không hiện.
     */
    public static char[] pin(Component parent, String title, int retriesLeft) { return pin(parent, title, null, retriesLeft); }

    public static char[] pin(Component parent, String title, String context, int retriesLeft) {
        PinDialog d = pinDialog(parent, title, context, retriesLeft);
        return d.showDialog() ? d.takeResult() : null;
    }

    public static PinDialog pinDialog(Component parent, String title, String context, int retriesLeft) {
        PinDialog d = new PinDialog(parent, title, context, retriesLeft);
        d.setOkText("Xác thực").setBodyWidth(480);
        return d;
    }

    public static final class PinDialog extends FormDialog {
        private final String context;
        private final int retriesLeft;
        private JPasswordField pin;
        private FormField pinField;
        private char[] result;

        PinDialog(Component parent, String title, String context, int retriesLeft) {
            super(parent, title, "FR-09 • Xác thực chủ thẻ");
            this.context = context;
            this.retriesLeft = retriesLeft;
        }

        @Override protected JComponent createBody() {
            JPanel p = new JPanel();
            p.setOpaque(false);
            p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
            if (context != null) {
                JLabel c = Theme.label(context, Theme.FONT_LABEL, Theme.TEXT);
                c.setAlignmentX(Component.LEFT_ALIGNMENT);
                c.setBorder(BorderFactory.createEmptyBorder(0, 0, 12, 0));
                p.add(c);
            }
            pin = new JPasswordField();
            pin.putClientProperty("JTextField.placeholderText", "6–8 chữ số");
            pin.putClientProperty("JPasswordField.showRevealButton", false);
            pin.setPreferredSize(new Dimension(260, Theme.CONTROL_HEIGHT));
            pinField = new FormField("PIN", pin);
            pinField.setAlignmentX(Component.LEFT_ALIGNMENT);
            p.add(pinField);
            if (retriesLeft >= 0) {
                p.add(Box.createVerticalStrut(12));
                Banner b = new Banner(Theme.Tone.WARNING, "PIN sai. Còn " + retriesLeft + " lần thử trước khi bị khóa PIN.", 410);
                b.setAlignmentX(Component.LEFT_ALIGNMENT);
                p.add(b);
            }
            JLabel note = Theme.label("PIN được kiểm tra trên chip, ô nhập được xóa ngay sau khi gửi.", Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
            note.setBorder(BorderFactory.createEmptyBorder(12, 0, 0, 0));
            note.setAlignmentX(Component.LEFT_ALIGNMENT);
            p.add(note);
            return p;
        }

        @Override protected String validateForm() {
            char[] c = pin.getPassword();
            try {
                if (!validPin(c)) { pinField.setError("PIN gồm 6–8 chữ số"); return null; }
                pinField.clearError();
                return null;
            } finally { Arrays.fill(c, '\0'); }
        }

        @Override protected boolean onOk() {
            char[] c = pin.getPassword();
            if (!validPin(c)) { Arrays.fill(c, '\0'); return false; }
            result = c;
            pin.setText("");
            return true;
        }

        @Override protected void onClosed() { if (pin != null) pin.setText(""); }

        char[] takeResult() { char[] r = result; result = null; return r; }
    }

    static boolean validPin(char[] c) {
        if (c == null || c.length < 6 || c.length > 8) return false;
        for (char ch : c) if (ch < '0' || ch > '9') return false;
        return true;
    }

    /** Đổi PIN: {PIN hiện tại, PIN mới} hoặc null nếu hủy. Người gọi phải xóa cả hai mảng. */
    public static char[][] changePin(Component parent) {
        ChangePinDialog d = changePinDialog(parent);
        return d.showDialog() ? d.takeResult() : null;
    }

    public static ChangePinDialog changePinDialog(Component parent) {
        ChangePinDialog d = new ChangePinDialog(parent);
        d.setOkText("Đổi PIN").setBodyWidth(480);
        return d;
    }

    public static final class ChangePinDialog extends FormDialog {
        private JPasswordField cur, nw, cf;
        private FormField fCur, fNew, fCf;
        private char[][] result;

        ChangePinDialog(Component parent) { super(parent, "Đổi PIN", "FR-10"); }

        @Override protected JComponent createBody() {
            JPanel p = new JPanel();
            p.setOpaque(false);
            p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
            cur = new JPasswordField(); nw = new JPasswordField(); cf = new JPasswordField();
            for (JPasswordField f : new JPasswordField[]{cur, nw, cf}) {
                f.putClientProperty("JPasswordField.showRevealButton", false);
                f.setPreferredSize(new Dimension(260, Theme.CONTROL_HEIGHT));
            }
            fCur = new FormField("PIN hiện tại", cur);
            fNew = new FormField("PIN mới", nw);
            fCf = new FormField("Xác nhận PIN mới", cf).setHelper("Chính sách: 6–8 chữ số, không dùng dãy liên tiếp.");
            for (FormField f : new FormField[]{fCur, fNew, fCf}) { f.setAlignmentX(Component.LEFT_ALIGNMENT); p.add(f); p.add(Box.createVerticalStrut(10)); }
            return p;
        }

        @Override protected String validateForm() {
            char[] a = cur.getPassword(), b = nw.getPassword(), c = cf.getPassword();
            try {
                boolean ok = true;
                fCur.clearError(); fNew.clearError(); fCf.clearError();
                if (!validPin(a)) { fCur.setError("PIN gồm 6–8 chữ số"); ok = false; }
                if (!validPin(b)) { fNew.setError("PIN gồm 6–8 chữ số"); ok = false; }
                else if (isSequential(b)) { fNew.setError("Không dùng dãy số liên tiếp hoặc lặp lại"); ok = false; }
                if (!Arrays.equals(b, c)) { fCf.setError("PIN xác nhận không khớp"); ok = false; }
                return ok ? null : "Vui lòng kiểm tra lại các trường được đánh dấu.";
            } finally { Arrays.fill(a, '\0'); Arrays.fill(b, '\0'); Arrays.fill(c, '\0'); }
        }

        @Override protected boolean onOk() {
            result = new char[][]{cur.getPassword(), nw.getPassword()};
            clear();
            return true;
        }

        private void clear() { cur.setText(""); nw.setText(""); cf.setText(""); }
        @Override protected void onClosed() { if (cur != null) clear(); }
        char[][] takeResult() { char[][] r = result; result = null; return r; }

        private static boolean isSequential(char[] p) {
            boolean asc = true, desc = true, same = true;
            for (int i = 1; i < p.length; i++) {
                if (p[i] != p[i - 1] + 1) asc = false;
                if (p[i] != p[i - 1] - 1) desc = false;
                if (p[i] != p[0]) same = false;
            }
            return asc || desc || same;
        }
    }

    // ---------- nhập văn bản ----------
    /** Hộp nhập một dòng văn bản; null nếu hủy. */
    public static String text(Component parent, String title, String label, String initial) {
        JTextField tf = new JTextField(initial == null ? "" : initial);
        FormField ff = new FormField(label, tf);
        JPanel p = new JPanel(new BorderLayout());
        p.setOpaque(false);
        p.add(ff);
        FormDialog d = new FormDialog(parent, title, null) {
            @Override protected String validateForm() { return tf.getText().trim().isEmpty() ? "Vui lòng nhập " + label.toLowerCase() + "." : null; }
        };
        d.setBody(p).setBodyWidth(440);
        return d.showDialog() ? tf.getText().trim() : null;
    }

    // ---------- dùng chung ----------
    private static JComponent messageBody(String icon, Color color, String message) {
        JPanel p = new JPanel(new BorderLayout(14, 0));
        p.setOpaque(false);
        JLabel ic = new JLabel(Icons.get(icon, 26, color));
        ic.setVerticalAlignment(SwingConstants.TOP);
        p.add(ic, BorderLayout.WEST);
        JLabel m = new JLabel(Html.wrap(message, 340));
        m.setFont(Theme.FONT_LABEL);
        m.setForeground(Theme.TEXT);
        m.setVerticalAlignment(SwingConstants.TOP);
        p.add(m, BorderLayout.CENTER);
        return p;
    }
}
