package com.smartresident.ui.screens;

import com.smartresident.admin.RoleInfo;
import com.smartresident.admin.UserRecord;
import com.smartresident.admin.UserService;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Role;
import com.smartresident.ui.components.Banner;
import com.smartresident.ui.components.FormDialog;
import com.smartresident.ui.components.FormField;
import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Hộp thoại Thêm / Sửa người dùng (FR-24). Validate cạnh trường (FormField.setError) trước khi gọi {@link UserService};
 * lỗi từ service hiện trong banner của dialog (và, nếu nhận ra được, cả cạnh trường). Mật khẩu là {@code char[]} và bị xóa sau dùng.
 * Có thêm hai dialog nhỏ: {@link RoleDialog} (đổi vai trò) và {@link PasswordDialog} (đặt lại mật khẩu).
 */
public class UserFormDialog extends UserDialogBase {
    public enum Mode { CREATE, EDIT }

    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9._-]{3,50}");
    private static final Pattern EMAIL = Pattern.compile("[^@\\s]+@[^@\\s]+\\.[^@\\s]+");
    private static final Pattern PHONE = Pattern.compile("[0-9+()\\-\\s.]{8,20}");

    private final Mode mode;
    private final UserService svc;
    private final List<RoleInfo> roles;
    private final UserRecord existing;
    private final Consumer<UserRecord> onSaved;

    private JTextField username, fullName, email, phone;
    private JComboBox<RoleInfo> role;
    private JPasswordField password, confirm;
    private FormField fUser, fName, fEmail, fPhone, fRole, fPass, fConfirm;

    /** Thêm mới. */
    public UserFormDialog(Component parent, UserService svc, List<RoleInfo> roles, Consumer<UserRecord> onSaved) {
        this(parent, Mode.CREATE, svc, roles, null, onSaved);
    }

    /** Sửa họ tên / email / điện thoại của {@code existing}. */
    public UserFormDialog(Component parent, UserService svc, UserRecord existing, Consumer<UserRecord> onSaved) {
        this(parent, Mode.EDIT, svc, List.of(), existing, onSaved);
    }

    private UserFormDialog(Component parent, Mode mode, UserService svc, List<RoleInfo> roles, UserRecord existing, Consumer<UserRecord> onSaved) {
        super(parent, mode == Mode.CREATE ? "Thêm người dùng" : "Sửa người dùng",
                mode == Mode.CREATE ? "FR-24 • Tài khoản nhân viên" : "FR-24 • " + existing.username(), 640);
        this.mode = mode;
        this.svc = svc;
        this.roles = assignable(roles);
        this.existing = existing;
        this.onSaved = onSaved;
        setOkText(mode == Mode.CREATE ? "Tạo tài khoản" : "Lưu");
    }

    @Override protected JComponent createBody() {
        username = new JTextField(existing == null ? "" : existing.username());
        fullName = new JTextField(existing == null ? "" : nz(existing.fullName()));
        email = new JTextField(existing == null ? "" : nz(existing.email()));
        phone = new JTextField(existing == null ? "" : nz(existing.phone()));
        username.putClientProperty("JTextField.placeholderText", "vd. reception02");
        fullName.putClientProperty("JTextField.placeholderText", "Nguyễn Văn A");
        email.putClientProperty("JTextField.placeholderText", "ten@smartresident.local");
        phone.putClientProperty("JTextField.placeholderText", "0901 000 000");
        fUser = new FormField("Tên đăng nhập", username).setRequired(mode == Mode.CREATE);
        fName = new FormField("Họ tên", fullName).setRequired(true);
        fEmail = new FormField("Email", email);
        fPhone = new FormField("Điện thoại", phone);
        JPanel grid = new JPanel(new GridLayout(0, 2, 16, 6));
        grid.setOpaque(false);
        grid.add(fUser);
        grid.add(fName);
        grid.add(fEmail);
        grid.add(fPhone);
        if (mode == Mode.EDIT) {
            username.setEditable(false);
            username.setEnabled(false);
            fUser.setHelper("Không đổi được tên đăng nhập");
        } else {
            role = new JComboBox<>(roles.toArray(new RoleInfo[0]));
            role.setRenderer(roleRenderer());
            if (role.getItemCount() > 0) role.setSelectedIndex(role.getItemCount() - 1 >= 2 ? 2 : 0);   // mặc định RECEPTION
            fRole = new FormField("Vai trò", role).setRequired(true);
            password = new JPasswordField();
            confirm = new JPasswordField();
            password.putClientProperty("JTextField.placeholderText", "Tối thiểu 8 ký tự");
            confirm.putClientProperty("JTextField.placeholderText", "Nhập lại mật khẩu");
            fPass = new FormField("Mật khẩu", password).setRequired(true);
            fConfirm = new FormField("Nhập lại mật khẩu", confirm).setRequired(true);
            grid.add(fRole);
            grid.add(new JPanel() {{ setOpaque(false); }});
            grid.add(fPass);
            grid.add(fConfirm);
        }
        JPanel p = sized(new BorderLayout(0, 8));
        p.setOpaque(false);
        p.add(grid, BorderLayout.CENTER);
        if (mode == Mode.CREATE) {
            p.add(new Banner(Theme.Tone.INFO, "Mật khẩu không được lưu dạng rõ. Hãy đưa mật khẩu ban đầu cho người dùng qua kênh an toàn.", 580),
                    BorderLayout.SOUTH);
        }
        return p;
    }

    @Override protected String validateForm() {
        boolean ok = true;
        for (FormField f : new FormField[]{fUser, fName, fEmail, fPhone, fRole, fPass, fConfirm}) if (f != null) f.clearError();
        if (mode == Mode.CREATE && !USERNAME.matcher(username.getText().trim()).matches()) {
            fUser.setError("3–50 ký tự: chữ, số, '.', '_' hoặc '-'");
            ok = false;
        }
        String name = fullName.getText().trim();
        if (name.isEmpty()) { fName.setError("Họ tên không được để trống"); ok = false; }
        else if (name.length() > 150) { fName.setError("Tối đa 150 ký tự"); ok = false; }
        String em = email.getText().trim();
        if (!em.isEmpty() && (em.length() > 150 || !EMAIL.matcher(em).matches())) { fEmail.setError("Email không hợp lệ"); ok = false; }
        String ph = phone.getText().trim();
        if (!ph.isEmpty() && !PHONE.matcher(ph).matches()) { fPhone.setError("Số điện thoại không hợp lệ"); ok = false; }
        if (mode == Mode.CREATE) {
            if (role.getSelectedItem() == null) { fRole.setError("Chọn vai trò"); ok = false; }
            char[] a = password.getPassword(), b = confirm.getPassword();
            try {
                if (a.length < 8) { fPass.setError("Tối thiểu 8 ký tự"); ok = false; }
                if (!Arrays.equals(a, b)) { fConfirm.setError("Mật khẩu nhập lại không khớp"); ok = false; }
            } finally {
                Arrays.fill(a, '\0');
                Arrays.fill(b, '\0');
            }
        }
        if (!ok) pack();
        return ok ? null : "Vui lòng kiểm tra lại các trường được đánh dấu.";
    }

    @Override protected boolean onOk() {
        String name = fullName.getText().trim(), em = email.getText().trim(), ph = phone.getText().trim();
        if (mode == Mode.EDIT) {
            UUID id = existing.userId();
            runAsync(() -> svc.update(id, name, em, ph), onSaved);
        } else {
            String u = username.getText().trim();
            RoleInfo r = (RoleInfo) role.getSelectedItem();
            char[] pw = password.getPassword();
            password.setText("");
            confirm.setText("");
            runAsync(() -> svc.create(u, name, em, ph, r.roleCode(), pw), onSaved);
        }
        return false;   // runAsync tự đóng dialog khi thành công
    }

    /** Chỉ để chụp ảnh/kiểm thử: chạy validate và hiện lỗi như khi bấm nút OK. */
    public void previewValidation() {
        String m = validateForm();
        if (m != null) showError(m);
    }

    @Override protected void afterAsyncError(AppException e) {
        String m = e.getMessage() == null ? "" : e.getMessage();
        if (e.code() == ErrorCode.CONFLICT && mode == Mode.CREATE) fUser.setError("Tên đăng nhập đã tồn tại");
        else if (e.code() == ErrorCode.VALIDATION_ERROR) {
            String l = m.toLowerCase();
            if (fPass != null && l.contains("mật khẩu")) fPass.setError(m);
            else if (l.contains("email")) fEmail.setError(m);
            else if (l.contains("điện thoại")) fPhone.setError(m);
            else if (l.contains("họ tên")) fName.setError(m);
            else if (fUser != null && l.contains("tên đăng nhập")) fUser.setError(m);
        }
        pack();
    }

    @Override protected void onClosed() {
        if (password != null) password.setText("");
        if (confirm != null) confirm.setText("");
    }

    // ------------------------------------------------------------------------------------------ tiện ích dùng chung

    static ListCellRenderer<Object> roleRenderer() {
        return new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean sel, boolean foc) {
                String t = value instanceof RoleInfo r ? roleLabel(r.roleCode()) + " — " + nz(r.roleName()) : String.valueOf(value);
                return super.getListCellRendererComponent(list, t, index, sel, foc);
            }
        };
    }

    /**
     * Vai trò gán được cho nhân viên: RESIDENT không nằm trong danh sách (tài khoản RESIDENT do hệ thống tạo khi cấp thẻ cho
     * cư dân, service từ chối gán/tạo thủ công). RESIDENT chỉ hiện ở dạng chỉ đọc trong danh sách người dùng.
     */
    static List<RoleInfo> assignable(List<RoleInfo> roles) {
        return roles.stream().filter(r -> !"RESIDENT".equals(r.roleCode())).toList();
    }

    /** "RECEPTION" -> "Reception"; RESIDENT -> "Resident (cư dân)". */
    static String roleLabel(String code) {
        if (code == null || code.isEmpty()) return "—";
        if ("RESIDENT".equals(code)) return "Resident (cư dân)";
        return code.charAt(0) + code.substring(1).toLowerCase();
    }

    private static String nz(String s) { return s == null ? "" : s; }

    // ------------------------------------------------------------------------------------------ đổi vai trò

    /** Đổi vai trò chính của một người dùng. */
    public static class RoleDialog extends UserDialogBase {
        private final UserService svc;
        private final List<RoleInfo> roles;
        private final UserRecord user;
        private final Consumer<UserRecord> onSaved;
        private JComboBox<RoleInfo> combo;

        public RoleDialog(Component parent, UserService svc, List<RoleInfo> roles, UserRecord user, Consumer<UserRecord> onSaved) {
            super(parent, "Đổi vai trò", "FR-24 • " + user.username() + " • " + user.fullName(), 520);
            this.svc = svc;
            this.roles = assignable(roles);
            this.user = user;
            this.onSaved = onSaved;
            setOkText("Đổi vai trò");
        }

        @Override protected JComponent createBody() {
            combo = new JComboBox<>(roles.toArray(new RoleInfo[0]));
            combo.setRenderer(roleRenderer());
            for (int i = 0; i < roles.size(); i++) if (roles.get(i).roleCode().equals(user.roleCode())) combo.setSelectedIndex(i);
            JPanel p = sized(null);
            p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
            FormField f = new FormField("Vai trò mới", combo);
            f.setAlignmentX(Component.LEFT_ALIGNMENT);
            f.setHelper("Hiện tại: " + roleLabel(user.roleCode()));
            p.add(f);
            p.add(Box.createVerticalStrut(12));
            Banner b = new Banner(Theme.Tone.WARNING,
                    "Quyền mới có hiệu lực ở lần đăng nhập kế tiếp của người dùng. Thay đổi được ghi vào audit log (trước → sau).", 480);
            b.setAlignmentX(Component.LEFT_ALIGNMENT);
            p.add(b);
            return p;
        }

        @Override protected String validateForm() {
            RoleInfo r = (RoleInfo) combo.getSelectedItem();
            if (r == null) return "Vui lòng chọn vai trò.";
            if (r.roleCode().equals(user.roleCode())) return "Vai trò mới trùng vai trò hiện tại.";
            return null;
        }

        @Override protected boolean onOk() {
            Role r = Role.fromCode(((RoleInfo) combo.getSelectedItem()).roleCode());
            UUID id = user.userId();
            runAsync(() -> svc.assignRole(id, r), onSaved);
            return false;
        }
    }

    // ------------------------------------------------------------------------------------------ đặt lại mật khẩu

    /** Đặt lại mật khẩu (Admin). */
    public static class PasswordDialog extends UserDialogBase {
        private final UserService svc;
        private final UserRecord user;
        private final Runnable onDone;
        private JPasswordField pw, cf;
        private FormField fPw, fCf;

        public PasswordDialog(Component parent, UserService svc, UserRecord user, Runnable onDone) {
            super(parent, "Đặt lại mật khẩu", "FR-24 • " + user.username() + " • " + user.fullName(), 520);
            this.svc = svc;
            this.user = user;
            this.onDone = onDone;
            setOkText("Đặt lại mật khẩu");
        }

        @Override protected JComponent createBody() {
            pw = new JPasswordField();
            cf = new JPasswordField();
            pw.putClientProperty("JTextField.placeholderText", "Tối thiểu 8 ký tự");
            fPw = new FormField("Mật khẩu mới", pw).setRequired(true);
            fCf = new FormField("Nhập lại mật khẩu mới", cf).setRequired(true);
            JPanel p = sized(null);
            p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
            fPw.setAlignmentX(Component.LEFT_ALIGNMENT);
            fCf.setAlignmentX(Component.LEFT_ALIGNMENT);
            p.add(fPw);
            p.add(Box.createVerticalStrut(6));
            p.add(fCf);
            p.add(Box.createVerticalStrut(8));
            Banner b = new Banner(Theme.Tone.WARNING, "Mật khẩu cũ bị thay thế ngay. Mật khẩu không bao giờ được ghi vào audit log.", 480);
            b.setAlignmentX(Component.LEFT_ALIGNMENT);
            p.add(b);
            return p;
        }

        @Override protected String validateForm() {
            fPw.clearError();
            fCf.clearError();
            boolean ok = true;
            char[] a = pw.getPassword(), b = cf.getPassword();
            try {
                if (a.length < 8) { fPw.setError("Tối thiểu 8 ký tự"); ok = false; }
                if (!Arrays.equals(a, b)) { fCf.setError("Mật khẩu nhập lại không khớp"); ok = false; }
            } finally {
                Arrays.fill(a, '\0');
                Arrays.fill(b, '\0');
            }
            if (!ok) pack();
            return ok ? null : "Vui lòng kiểm tra lại các trường được đánh dấu.";
        }

        @Override protected boolean onOk() {
            char[] a = pw.getPassword();
            pw.setText("");
            cf.setText("");
            UUID id = user.userId();
            runAsync(() -> { svc.resetPassword(id, a); return Boolean.TRUE; }, r -> { if (onDone != null) onDone.run(); });
            return false;
        }

        @Override protected void onClosed() {
            if (pw != null) pw.setText("");
            if (cf != null) cf.setText("");
        }
    }
}
