package com.smartresident;

import com.smartresident.auth.AuthService;
import com.smartresident.error.AppException;
import com.smartresident.security.Session;
import com.smartresident.ui.components.StateView;
import com.smartresident.ui.shell.MainFrame;
import com.smartresident.ui.shell.NavItem;
import com.smartresident.ui.shell.ScreenPanel;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.ScreenshotUtil;

import javax.swing.*;
import java.awt.*;
import java.io.File;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Chạy ỨNG DỤNG THẬT trên PostgreSQL nhúng (cổng ngẫu nhiên, nạp schema.sql + seed.sql) hoặc chụp ảnh màn hình.
 *
 * <pre>
 * tools/demo.sh                                   # mở cửa sổ Login thật (admin/Admin@123, manager|reception|security|finance|facility/Demo@123)
 * tools/demo.sh --persist-dir .demo-data          # giữ dữ liệu PG giữa các lần chạy
 * tools/demo.sh --shots docs/ui-preview --user admin --screens Resident,Card
 * tools/demo.sh --shots docs/ui-preview/x --user manager --screens all --width 1366 --height 768
 * tools/demo.sh --list                            # liệt kê tên màn hình
 * </pre>
 *
 * Chế độ {@code --shots}: KHÔNG hiện cửa sổ; đăng nhập thật bằng AuthService, dựng MainFrame, chuyển lần lượt tới từng màn,
 * chờ dữ liệu nạp xong (không còn StateView ở LOADING, tối đa ~8s) rồi render PNG vào {@code <dir>/<Tên>.png}
 * ("Resident.png" cho ResidentScreen). Tên màn: tên NavItem (RESIDENTS), tên lớp (ResidentScreen) hoặc rút gọn (Resident),
 * không phân biệt hoa thường/số nhiều. {@code Tên#biến-thể} (vd {@code User#matrix}, {@code User#add-dialog}) gọi phương thức tùy chọn
 * {@code public Object shotVariant(String variant)} của màn hình: trả null (chỉ đổi trạng thái màn, chụp cửa sổ chính) hoặc một
 * {@link Window} (dialog đã {@code prepare()}, sẽ được chụp thay); ảnh lưu thành {@code <Tên>-<biến-thể>.png}.
 * Mã thoát: 0 = ok, 2 = đăng nhập thất bại, 3 = có màn bị lỗi/bỏ qua, 1 = lỗi khác.
 */
public final class DemoMain {
    private DemoMain() {}

    private static final long WAIT_TIMEOUT_MS = 8000;

    public static void main(String[] args) throws Exception {
        String persist = null, shots = null, user = "admin", password = null, screens = null;
        int width = 1366, height = 768, delay = 500;
        boolean dark = false, list = false;
        List<String> rest = new ArrayList<>();
        String cwd = System.getenv("DEMO_CWD");
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            switch (a) {
                case "--persist-dir" -> persist = need(args, ++i, a);
                case "--shots" -> shots = need(args, ++i, a);
                case "--user" -> user = need(args, ++i, a);
                case "--password" -> password = need(args, ++i, a);
                case "--screens" -> screens = need(args, ++i, a);
                case "--width" -> width = Integer.parseInt(need(args, ++i, a));
                case "--height" -> height = Integer.parseInt(need(args, ++i, a));
                case "--delay" -> delay = Integer.parseInt(need(args, ++i, a));
                case "--dark" -> { dark = true; rest.add(a); }
                case "--list" -> list = true;
                default -> rest.add(a);
            }
        }
        if (list) {
            for (NavItem it : NavItem.values()) System.out.println(shortName(it) + "\t(" + it.name() + ", " + it.label() + ")");
            return;
        }
        System.setProperty("file.encoding", "UTF-8");
        if (shots != null) System.setProperty("sun.java2d.uiScale", "1");   // ảnh luôn 1366x768 dù màn hình có scale
        DemoDb.start(persist == null ? null : resolve(cwd, persist));

        if (shots == null) {
            System.out.println("[Demo] Đăng nhập: admin / Admin@123  (manager, reception, security, finance, facility / Demo@123)");
            App.main(rest.toArray(new String[0]));
            return;   // JVM sống nhờ luồng AWT; shutdown hook dừng PG khi thoát
        }

        if (password == null) password = user.equals("admin") ? "Admin@123" : "Demo@123";
        final boolean useDark = dark;
        onEdt(() -> {
            if (useDark) Theme.setDark(true);
            Theme.applyLookAndFeel();
            return null;
        });
        int code = 0;
        try {
            Session s = new AuthService().login(user, password.toCharArray());
            System.out.println("[Demo] Đăng nhập OK: " + s.username() + " (" + s.role() + ")");
        } catch (AppException e) {
            System.out.println("[Demo] Đăng nhập THẤT BẠI: " + e.code() + " - " + e.getMessage());
            System.exit(2);
        }
        final int w = width, h = height;
        File dir = resolve(cwd, shots).toFile();
        MainFrame mf = onEdt(() -> {
            MainFrame f = new MainFrame();
            f.setUndecorated(true);   // không vẽ title bar HĐH/FlatLaf: ảnh đúng 1366x768 như khung Figma
            f.setMinimumSize(new Dimension(Math.min(w, 1100), Math.min(h, 680)));
            f.setSize(w, h);
            f.topbar().dbChip().setOnline(true);
            return f;
        });
        try {
            List<String> wanted = new ArrayList<>();
            if (screens == null || screens.equalsIgnoreCase("all")) {
                for (NavItem it : NavItem.values()) if (onEdt(() -> mf.sidebar().has(it))) wanted.add(shortName(it));
            } else {
                for (String t : screens.split(",")) if (!t.isBlank()) wanted.add(t.trim());
            }
            for (String spec : wanted) {
                try {
                    if (!shoot(mf, spec, dir, delay)) code = 3;
                } catch (Throwable t) {
                    System.out.println("[Demo] LỖI khi chụp " + spec + ": " + t);
                    t.printStackTrace(System.out);
                    code = 3;
                }
            }
        } finally {
            try { new AuthService().logout(); } catch (Throwable ignored) { Session.end(); }
            onEdt(() -> { mf.topbar().dispose(); mf.dispose(); return null; });
        }
        System.out.println("[Demo] Ảnh nằm ở " + dir.getAbsolutePath());
        System.exit(code);
    }

    // ------------------------------------------------------------------------------ chụp

    private static boolean shoot(MainFrame mf, String spec, File dir, int delay) throws Exception {
        String name = spec, variant = null;
        int hash = spec.indexOf('#');
        if (hash > 0) { name = spec.substring(0, hash); variant = spec.substring(hash + 1); }
        NavItem item = resolveItem(name);
        if (item == null) { System.out.println("[Demo] BỎ QUA " + spec + ": không có màn hình tên này (--list để xem)"); return false; }
        if (!onEdt(() -> mf.sidebar().has(item))) {
            System.out.println("[Demo] BỎ QUA " + spec + ": vai trò hiện tại không có quyền xem " + item.label());
            return false;
        }
        onEdt(() -> { mf.showScreen(item); return null; });
        ScreenPanel sp = onEdt(mf::currentScreen);
        String shown = sp == null ? "?" : sp.getClass().getSimpleName();
        waitLoaded(sp, delay);
        String base = shortName(item);
        String fileName = base + (variant == null ? "" : "-" + variant.replaceAll("[^A-Za-z0-9_.-]", "_")) + ".png";
        final String v = variant;
        Window target = null;
        if (v != null) {
            Object r = onEdt(() -> invokeVariant(sp, v));
            if (r instanceof Window) target = (Window) r;
            else waitLoaded(sp, delay);
        }
        final Window win = target;
        File out = new File(dir, fileName);
        onEdt(() -> {
            try {
                ScreenshotUtil.renderWindow(win != null ? win : mf, out);
                if (win != null) win.dispose();
            } catch (java.io.IOException e) { throw new RuntimeException(e); }
            return null;
        });
        boolean placeholder = shown.equals("PlaceholderScreen");
        System.out.println("[Demo] " + out.getPath() + "  <-  " + shown + (placeholder ? "  (CHƯA CÓ MÀN HÌNH THẬT: placeholder)" : ""));
        return true;
    }

    /** Chờ tới khi mọi StateView trong màn không còn LOADING (tối đa WAIT_TIMEOUT_MS) + thêm {@code settle} ms cho các tác vụ nền nhỏ. */
    private static void waitLoaded(ScreenPanel sp, int settle) throws Exception {
        long end = System.currentTimeMillis() + WAIT_TIMEOUT_MS;
        Thread.sleep(150);
        while (System.currentTimeMillis() < end) {
            if (!onEdt(() -> sp != null && anyLoading(sp))) break;
            Thread.sleep(100);
        }
        Thread.sleep(settle);
        // lần cuối: nếu trong thời gian settle lại có tác vụ nạp mới thì chờ nốt
        while (System.currentTimeMillis() < end && onEdt(() -> sp != null && anyLoading(sp))) Thread.sleep(100);
        if (onEdt(() -> sp != null && anyLoading(sp))) System.out.println("[Demo] CẢNH BÁO: màn hình vẫn đang LOADING sau " + WAIT_TIMEOUT_MS + " ms");
    }

    private static boolean anyLoading(Component c) {
        if (c instanceof StateView && ((StateView) c).state() == StateView.State.LOADING) return true;
        if (c instanceof Container) for (Component ch : ((Container) c).getComponents()) if (anyLoading(ch)) return true;
        return false;
    }

    private static Object invokeVariant(ScreenPanel sp, String variant) {
        try {
            Method m = sp.getClass().getMethod("shotVariant", String.class);
            return m.invoke(sp, variant);
        } catch (NoSuchMethodException e) {
            System.out.println("[Demo] " + sp.getClass().getSimpleName() + " không có shotVariant(String); bỏ qua biến thể '" + variant + "'");
            return null;
        } catch (Exception e) {
            Throwable c = e.getCause() != null ? e.getCause() : e;
            throw new RuntimeException("shotVariant(" + variant + ") lỗi: " + c, c);
        }
    }

    // ------------------------------------------------------------------------------ tiện ích

    static NavItem resolveItem(String name) {
        String n = norm(name);
        for (NavItem it : NavItem.values()) {
            if (norm(it.name()).equals(n) || norm(it.screenClassName()).equals(n) || norm(it.label()).equals(n)) return it;
        }
        return null;
    }

    static String shortName(NavItem it) {
        String c = it.screenClassName();
        return c.endsWith("Screen") ? c.substring(0, c.length() - 6) : c;
    }

    private static String norm(String s) {
        String t = s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        if (t.endsWith("screen")) t = t.substring(0, t.length() - 6);
        if (t.endsWith("ies")) t = t.substring(0, t.length() - 3) + "y";
        else if (t.endsWith("s") && !t.endsWith("ss")) t = t.substring(0, t.length() - 1);
        return t;
    }

    private static Path resolve(String cwd, String p) {
        Path path = Path.of(p);
        if (path.isAbsolute() || cwd == null || cwd.isBlank()) return path.toAbsolutePath();
        return Path.of(cwd).resolve(path).toAbsolutePath().normalize();
    }

    private static String need(String[] a, int i, String opt) {
        if (i >= a.length) throw new IllegalArgumentException("Thiếu giá trị cho " + opt);
        return a[i];
    }

    static <T> T onEdt(Callable<T> c) throws Exception {
        if (SwingUtilities.isEventDispatchThread()) return c.call();
        AtomicReference<T> res = new AtomicReference<>();
        AtomicReference<Throwable> err = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            try { res.set(c.call()); } catch (Throwable t) { err.set(t); }
        });
        if (err.get() != null) {
            Throwable t = err.get();
            if (t instanceof Exception) throw (Exception) t;
            throw new RuntimeException(t);
        }
        return res.get();
    }
}
