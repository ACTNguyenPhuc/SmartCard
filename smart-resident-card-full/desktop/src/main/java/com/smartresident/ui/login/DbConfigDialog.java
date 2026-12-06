package com.smartresident.ui.login;

import com.smartresident.error.AppException;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.FormDialog;
import com.smartresident.ui.components.FormField;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;
import com.smartresident.ui.util.Backend;

import javax.swing.*;
import java.awt.*;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** "Cấu hình kết nối (Admin)": URL / user / password DB, nút Thử kết nối, Lưu ra db.properties (thư mục chạy). */
public class DbConfigDialog extends FormDialog {
    public static final Path FILE = Path.of("db.properties");

    private JTextField url, user;
    private JPasswordField password;
    private FormField fUrl, fUser;
    private JButton test;

    public DbConfigDialog(Component parent) {
        super(parent, "Cấu hình kết nối cơ sở dữ liệu", "Dành cho Admin • Lưu vào db.properties cạnh nơi chạy ứng dụng");
        setOkText("Lưu").setBodyWidth(520);
        test = Buttons.secondary("Thử kết nối", "plug");
        test.addActionListener(e -> testConnection());
        addFooterButton(test);
    }

    @Override protected JComponent createBody() {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        String[] cur = Backend.currentDbConfig();
        url = new JTextField(cur != null ? cur[0] : "jdbc:postgresql://localhost:5432/smart_resident");
        user = new JTextField(cur != null ? cur[1] : "postgres");
        password = new JPasswordField();
        password.putClientProperty("JTextField.placeholderText", "Để trống nếu giữ mật khẩu hiện tại");
        fUrl = new FormField("JDBC URL", url);
        fUser = new FormField("Tên đăng nhập DB", user);
        FormField fPass = new FormField("Mật khẩu DB", password);
        for (FormField f : new FormField[]{fUrl, fUser, fPass}) { f.setAlignmentX(Component.LEFT_ALIGNMENT); p.add(f); p.add(Box.createVerticalStrut(10)); }
        return p;
    }

    @Override protected String validateForm() {
        if (url.getText().trim().isEmpty() || !url.getText().trim().startsWith("jdbc:")) { fUrl.setError("URL phải bắt đầu bằng jdbc:"); return "Vui lòng kiểm tra lại URL kết nối."; }
        fUrl.clearError();
        return null;
    }

    private void testConnection() {
        String u = url.getText().trim(), usr = user.getText().trim();
        char[] pw = password.getPassword();
        String pwd = new String(pw);
        java.util.Arrays.fill(pw, '\0');
        test.setEnabled(false);
        clearMessage();
        Async.run(() -> { Backend.testConnection(u, usr, pwd.isEmpty() ? existingPassword() : pwd); return Boolean.TRUE; },
                ok -> { test.setEnabled(true); showMessage(Theme.Tone.SUCCESS, "Kết nối thành công."); },
                (AppException e) -> { test.setEnabled(true); showError(e.userMessage()); });
    }

    @Override protected boolean onOk() {
        char[] pw = password.getPassword();
        String pwd = pw.length == 0 ? existingPassword() : new String(pw);
        java.util.Arrays.fill(pw, '\0');
        Properties p = new Properties();
        try {
            if (java.nio.file.Files.isRegularFile(FILE)) try (Reader r = Files.newBufferedReader(FILE, StandardCharsets.UTF_8)) { p.load(r); }
            p.setProperty("db.url", url.getText().trim());
            p.setProperty("db.user", user.getText().trim());
            p.setProperty("db.password", pwd);
            try (Writer w = Files.newBufferedWriter(FILE, StandardCharsets.UTF_8)) { p.store(w, "Smart Resident Card - cấu hình kết nối DB"); }
        } catch (IOException e) {
            showError("Không ghi được db.properties (kiểm tra quyền ghi thư mục chạy).");
            return false;
        }
        Backend.configureDb(url.getText().trim(), user.getText().trim(), pwd);
        return true;
    }

    private static String existingPassword() {
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(FILE, StandardCharsets.UTF_8)) { p.load(r); } catch (IOException ignored) { /* chưa có file */ }
        return p.getProperty("db.password", "");
    }
}
