package com.smartresident;

import com.smartresident.error.AppException;
import com.smartresident.security.Role;
import com.smartresident.security.Session;
import com.smartresident.ui.components.Dialogs;
import com.smartresident.ui.login.LoginFrame;
import com.smartresident.ui.shell.MainFrame;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;
import com.smartresident.ui.util.Backend;
import com.smartresident.ui.util.ScreenshotUtil;

import javax.swing.*;
import java.io.File;
import java.util.UUID;

/**
 * Điểm vào ứng dụng desktop. Cờ tùy chọn: {@code --screenshot-dir <thư mục>} render LoginFrame và MainFrame
 * (phiên giả Admin, không cần DB) ra PNG rồi thoát; {@code --dark} bật dark theme.
 */
public final class App {
    private App() {}

    private static MainFrame mainFrame;

    public static void main(String[] args) {
        String shotDir = null;
        boolean dark = false;
        for (int i = 0; i < args.length; i++) {
            if ("--screenshot-dir".equals(args[i]) && i + 1 < args.length) shotDir = args[++i];
            else if ("--dark".equals(args[i])) dark = true;
        }
        final String dir = shotDir;
        final boolean useDark = dark;
        System.setProperty("sun.java2d.uiScale.enabled", System.getProperty("sun.java2d.uiScale.enabled", "true"));
        SwingUtilities.invokeLater(() -> {
            installErrorHandler();
            if (useDark) Theme.setDark(true);
            Theme.applyLookAndFeel();
            if (dir != null) { screenshots(new File(dir)); return; }
            showLogin();
        });
    }

    /** Mở màn hình đăng nhập (lúc khởi động và sau khi đăng xuất). */
    public static void showLogin() {
        LoginFrame lf = new LoginFrame(Backend::login, App::showMain);
        lf.setVisible(true);
    }

    /** Mở cửa sổ chính sau khi đăng nhập thành công (Session đã được AuthService đặt). */
    public static void showMain(Session s) {
        MainFrame f = new MainFrame();
        f.setAfterLogout(old -> showLogin());
        mainFrame = f;
        f.setVisible(true);
        f.startBackgroundWork();
    }

    private static boolean handling;

    private static void installErrorHandler() {
        Thread.UncaughtExceptionHandler h = (t, e) -> {
            AppException ex = Async.toAppException(e);   // ghi stderr kèm mã tham chiếu, không lộ stack ra UI
            if (handling) return;
            handling = true;
            SwingUtilities.invokeLater(() -> {
                try { Dialogs.error(mainFrame, ex); } finally { handling = false; }
            });
        };
        Thread.setDefaultUncaughtExceptionHandler(h);
    }

    private static void screenshots(File dir) {
        try {
            LoginFrame lf = new LoginFrame(Backend::login, s -> {});
            lf.dbChip().setOnline(true);
            ScreenshotUtil.renderWindow(lf, new File(dir, "login.png"));
            lf.dispose();
            Session.start(UUID.randomUUID(), "admin", "Nguyễn Văn A", Role.ADMIN, "QL-01");
            MainFrame mf = new MainFrame();
            mf.topbar().dbChip().setOnline(true);
            ScreenshotUtil.renderWindow(mf, new File(dir, "main.png"));
            mf.topbar().dispose();
            mf.dispose();
            Session.end();
            System.out.println("Đã lưu ảnh vào " + dir.getAbsolutePath());
        } catch (Throwable t) {
            t.printStackTrace();
        }
        System.exit(0);
    }
}
