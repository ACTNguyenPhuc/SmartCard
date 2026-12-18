package com.smartresident.ui.login;

import com.smartresident.auth.AuthService;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Session;
import com.smartresident.ui.components.Banner;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.FormDialog;
import com.smartresident.ui.components.FormField;
import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;
import java.util.Arrays;

/**
 * Đổi mật khẩu BẮT BUỘC sau đăng nhập khi {@link Session#mustChangePassword()} (mật khẩu tạm do ban quản lý cấp).
 * Không đóng/bỏ qua được: nút X, Esc và Hủy đều bị chặn; chỉ thoát bằng đổi mật khẩu thành công hoặc "Đăng xuất".
 * Lỗi chính sách/mật khẩu cũ sai do service ném được hiện ngay trong hộp thoại. Mảng mật khẩu được xóa sau khi gửi.
 */
public final class ChangePasswordDialog extends FormDialog {
    private final AuthService auth;
    private JPasswordField oldPw, newPw, confirmPw;
    private FormField fOld, fNew, fConfirm;
    private boolean allowClose;
    private boolean loggedOut;
    private final Runnable onLogout;

    public ChangePasswordDialog(Component parent, Runnable onLogout) {
        this(parent, new AuthService(), onLogout);
    }

    ChangePasswordDialog(Component parent, AuthService auth, Runnable onLogout) {
        super(parent, "Đổi mật khẩu lần đầu", "Bắt buộc • Mật khẩu tạm chỉ dùng một lần");
        this.auth = auth;
        this.onLogout = onLogout;
        setOkText("Đổi mật khẩu").setShowCancel(false).setBodyWidth(500);
        JButton logout = Buttons.text("Đăng xuất", "arrow-right-from-bracket");
        logout.addActionListener(e -> { loggedOut = true; allowClose = true; if (this.onLogout != null) this.onLogout.run(); dispose(); });
        addFooterButton(logout);
    }

    /** true nếu người dùng chọn Đăng xuất thay vì đổi mật khẩu. */
    public boolean isLoggedOut() { return loggedOut; }

    /** Hiển thị modal; trả true khi đã đổi mật khẩu thành công (phiên được mở khóa), false nếu đăng xuất/đóng. */
    public boolean showAndWait() { return showDialog() && !loggedOut; }

    @Override protected JComponent createBody() {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        Banner b = new Banner(Theme.Tone.WARNING, "Tài khoản của bạn đang dùng mật khẩu tạm do ban quản lý cấp. "
                + "Hãy đặt mật khẩu mới trước khi tiếp tục. Mật khẩu mới tối thiểu 8 ký tự và phải khác mật khẩu tạm.", 440);
        b.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(b);
        p.add(Box.createVerticalStrut(12));
        oldPw = field("Mật khẩu tạm hiện tại");
        newPw = field("Tối thiểu 8 ký tự");
        confirmPw = field("Nhập lại mật khẩu mới");
        fOld = new FormField("Mật khẩu hiện tại (mật khẩu tạm)", oldPw).setRequired(true);
        fNew = new FormField("Mật khẩu mới", newPw).setRequired(true);
        fConfirm = new FormField("Nhập lại mật khẩu mới", confirmPw).setRequired(true);
        for (FormField f : new FormField[]{fOld, fNew, fConfirm}) {
            f.setAlignmentX(Component.LEFT_ALIGNMENT);
            p.add(f);
            p.add(Box.createVerticalStrut(10));
        }
        return p;
    }

    private static JPasswordField field(String placeholder) {
        JPasswordField f = new JPasswordField();
        f.putClientProperty("JPasswordField.showRevealButton", true);
        f.putClientProperty("JTextField.placeholderText", placeholder);
        f.setPreferredSize(new Dimension(300, Theme.CONTROL_HEIGHT));
        return f;
    }

    @Override protected String validateForm() {
        fOld.clearError(); fNew.clearError(); fConfirm.clearError();
        char[] a = oldPw.getPassword(), b = newPw.getPassword(), c = confirmPw.getPassword();
        try {
            boolean ok = true;
            if (a.length == 0) { fOld.setError("Vui lòng nhập mật khẩu hiện tại"); ok = false; }
            if (b.length == 0) { fNew.setError("Vui lòng nhập mật khẩu mới"); ok = false; }
            else if (Arrays.equals(a, b)) { fNew.setError("Mật khẩu mới phải khác mật khẩu hiện tại"); ok = false; }
            if (!Arrays.equals(b, c)) { fConfirm.setError("Mật khẩu nhập lại không khớp"); ok = false; }
            return ok ? null : "Vui lòng kiểm tra lại các trường được đánh dấu.";
        } finally {
            Arrays.fill(a, '\0'); Arrays.fill(b, '\0'); Arrays.fill(c, '\0');
        }
    }

    @Override protected boolean onOk() {
        final char[] a = oldPw.getPassword(), b = newPw.getPassword();
        clearFields();
        runAsync(() -> {
            try {
                auth.changePassword(a, b);
                return Boolean.TRUE;
            } finally {
                Arrays.fill(a, '\0');
                Arrays.fill(b, '\0');
            }
        }, ok -> allowClose = true);
        return false;   // runAsync tự đóng khi thành công
    }

    @Override protected void afterAsyncError(AppException e) {
        // Chính sách / mật khẩu sai hiện ngay dưới trường tương ứng (banner lỗi chung vẫn hiện trong dialog)
        if (e.code() == ErrorCode.AUTH_FAILED) fOld.setError("Mật khẩu hiện tại không đúng");
        else if (e.code() == ErrorCode.VALIDATION_ERROR) fNew.setError(e.getMessage());
        else if (e.code() == ErrorCode.ACCOUNT_LOCKED) {
            // quá nhiều lần sai: tài khoản bị khóa, không còn cách nào ngoài đăng xuất
            allowClose = true;
        }
    }

    private void clearFields() {
        if (oldPw != null) { oldPw.setText(""); newPw.setText(""); confirmPw.setText(""); }
    }

    /** Chỉ đóng thật khi đổi mật khẩu xong hoặc người dùng chọn Đăng xuất (X/Esc/Hủy bị chặn). */
    @Override public void dispose() {
        if (!allowClose) return;
        clearFields();
        super.dispose();
    }
}
