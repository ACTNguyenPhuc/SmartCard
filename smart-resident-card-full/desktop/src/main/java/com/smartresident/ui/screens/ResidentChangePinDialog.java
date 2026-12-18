package com.smartresident.ui.screens;

import com.smartresident.cards.service.PinPolicy;
import com.smartresident.cards.service.ResidentCardService;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.ui.components.Banner;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.FormDialog;
import com.smartresident.ui.components.FormField;
import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;
import java.util.Arrays;

/**
 * Cư dân tự đổi PIN trên thẻ của mình (CARD_SELF): PIN hiện tại + PIN mới + nhập lại (che ký tự, xóa ngay sau khi gửi).
 * Mọi lệnh thẻ chạy trong {@link #runAsync}. PIN sai hiện số lần thử còn lại; PIN bị khóa/thẻ lỗi hiện ngay trong dialog.
 *
 * <p>Lần đăng nhập đầu ({@code firstTime}): thẻ đang dùng PIN MẶC ĐỊNH công khai do ban quản lý cấp; dialog không hiện giá trị đó,
 * chỉ có nút "Dùng PIN mặc định" điền sẵn vào ô PIN hiện tại, và PIN mới phải khác PIN mặc định.
 */
final class ResidentChangePinDialog extends FormDialog {
    private final ResidentCardService service;
    private final boolean firstTime;
    private JPasswordField cur, nw, cf;
    private FormField fCur, fNew, fCf;
    private boolean changed;

    ResidentChangePinDialog(Component parent, ResidentCardService service, boolean firstTime) {
        super(parent, firstTime ? "Đổi PIN lần đầu" : "Đổi PIN", "CARD_SELF • PIN chỉ được kiểm tra trên chip");
        this.service = service;
        this.firstTime = firstTime;
        setOkText("Đổi PIN").setBodyWidth(520);
    }

    boolean isChanged() { return changed; }

    @Override protected JComponent createBody() {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        Banner b = new Banner(firstTime ? Theme.Tone.WARNING : Theme.Tone.INFO,
                firstTime
                        ? "Thẻ của bạn đang dùng PIN mặc định do ban quản lý cấp (PIN này không bí mật). Bạn phải đặt PIN riêng "
                        + "trước khi dùng thẻ cho giao dịch hoặc xem dữ liệu trên thẻ."
                        : "Nhập PIN hiện tại rồi đặt PIN mới. Thẻ phải đang nằm trong đầu đọc. PIN hiện tại mở khóa riêng RSA trên thẻ và thẻ ký challenge "
                        + "(RSA-PSS) để chứng minh thẻ thật trước khi đổi; khóa riêng và dữ liệu trên thẻ giữ nguyên, chỉ lớp bảo vệ bằng PIN được đổi.", 470);
        b.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(b);
        p.add(Box.createVerticalStrut(12));
        cur = field(firstTime ? "PIN mặc định do ban quản lý cấp" : "PIN hiện tại");
        nw = field("6–8 chữ số");
        cf = field("Nhập lại PIN mới");
        fCur = new FormField("PIN hiện tại", cur).setRequired(true);
        fNew = new FormField("PIN mới", nw).setRequired(true)
                .setHelper("Chính sách: 6–8 chữ số, không dùng dãy lặp/liên tiếp (111111, 123456) và không dùng PIN mặc định.");
        fCf = new FormField("Nhập lại PIN mới", cf).setRequired(true);
        fCur.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(fCur);
        if (firstTime) {
            JButton useDefault = Buttons.text("Dùng PIN mặc định do ban quản lý cấp", "key");
            useDefault.setAlignmentX(Component.LEFT_ALIGNMENT);
            useDefault.addActionListener(e -> {
                char[] d = PinPolicy.defaultPin();   // chỉ điền vào ô che ký tự; không hiển thị, không log
                cur.setText(new String(d));
                Arrays.fill(d, '\0');
                nw.requestFocusInWindow();
            });
            JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            row.setOpaque(false);
            row.setAlignmentX(Component.LEFT_ALIGNMENT);
            row.add(useDefault);
            p.add(row);
        }
        p.add(Box.createVerticalStrut(10));
        for (FormField f : new FormField[]{fNew, fCf}) {
            f.setAlignmentX(Component.LEFT_ALIGNMENT);
            p.add(f);
            p.add(Box.createVerticalStrut(10));
        }
        return p;
    }

    private static JPasswordField field(String placeholder) {
        JPasswordField f = new JPasswordField();
        f.putClientProperty("JPasswordField.showRevealButton", false);
        f.putClientProperty("JTextField.placeholderText", placeholder);
        f.setPreferredSize(new Dimension(300, Theme.CONTROL_HEIGHT));
        return f;
    }

    @Override protected String validateForm() {
        fCur.clearError(); fNew.clearError(); fCf.clearError();
        char[] a = cur.getPassword(), b = nw.getPassword(), c = cf.getPassword();
        try {
            boolean ok = true;
            if (!CardUi.allDigits(a, 4, 16)) { fCur.setError("Nhập PIN hiện tại (chỉ chữ số)"); ok = false; }
            try {
                PinPolicy.validateNewPin(b);   // 6–8 số, không dãy dễ đoán, không trùng PIN mặc định
                if (Arrays.equals(a, b)) { fNew.setError("PIN mới phải khác PIN hiện tại"); ok = false; }
            } catch (AppException e) {
                fNew.setError(e.getMessage());
                ok = false;
            }
            if (!Arrays.equals(b, c)) { fCf.setError("PIN nhập lại không khớp"); ok = false; }
            return ok ? null : "Vui lòng kiểm tra lại các trường được đánh dấu.";
        } finally {
            Arrays.fill(a, '\0'); Arrays.fill(b, '\0'); Arrays.fill(c, '\0');
        }
    }

    @Override protected boolean onOk() {
        final char[] a = cur.getPassword(), b = nw.getPassword();
        clear();
        runAsync(() -> {
            try {
                service.changePin(a, b);
                return Boolean.TRUE;
            } finally {
                Arrays.fill(a, '\0');
                Arrays.fill(b, '\0');
            }
        }, ok -> changed = true);
        return false;   // runAsync tự đóng khi thành công
    }

    @Override protected void afterAsyncError(AppException e) {
        if (e.code() == ErrorCode.PIN_INVALID) {
            fCur.setError(e.retriesLeft() >= 0 ? "PIN hiện tại sai. Còn " + e.retriesLeft() + " lần thử." : "PIN hiện tại sai.");
            showMessage(Theme.Tone.WARNING, CardUi.friendly(e));
        } else if (e.code() == ErrorCode.PIN_BLOCKED) {
            showMessage(Theme.Tone.DANGER, CardUi.friendly(e));
        } else if (e.code() == ErrorCode.VALIDATION_ERROR) {
            fNew.setError(e.getMessage());
        }
    }

    private void clear() {
        if (cur != null) { cur.setText(""); nw.setText(""); cf.setText(""); }
    }

    @Override protected void onClosed() { clear(); }
}
