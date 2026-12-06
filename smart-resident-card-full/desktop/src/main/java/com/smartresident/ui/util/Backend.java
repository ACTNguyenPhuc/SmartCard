package com.smartresident.ui.util;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Session;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.Properties;

/**
 * Cầu nối reflection tới các lớp backend do agent khác viết (AuthService, Db, DbConfig) để UI biên dịch độc lập.
 * Thiếu lớp -> AppException(INTERNAL_ERROR) hoặc giá trị mặc định an toàn, không ném lỗi lạ.
 */
public final class Backend {
    private Backend() {}

    /** Đăng nhập qua com.smartresident.auth.AuthService#login(String, char[]). */
    public static Session login(String username, char[] password) {
        try {
            Class<?> c = Class.forName("com.smartresident.auth.AuthService");
            Object svc = c.getDeclaredConstructor().newInstance();
            Method m = c.getMethod("login", String.class, char[].class);
            return (Session) m.invoke(svc, username, password);
        } catch (ClassNotFoundException | NoSuchMethodException e) {
            throw new AppException(ErrorCode.INTERNAL_ERROR, "Chức năng đăng nhập chưa sẵn sàng (thiếu AuthService).", e);
        } catch (InvocationTargetException e) {
            throw Async.toAppException(e.getCause() == null ? e : e.getCause());
        } catch (ReflectiveOperationException e) {
            throw Async.toAppException(e);
        }
    }

    /** Đăng xuất: AuthService#logout(); luôn kết thúc Session dù lỗi. */
    public static void logout() {
        try {
            Class<?> c = Class.forName("com.smartresident.auth.AuthService");
            Object svc = c.getDeclaredConstructor().newInstance();
            c.getMethod("logout").invoke(svc);
        } catch (Throwable t) {
            System.err.println("[UI] logout: " + t);
        } finally {
            Session.end();
        }
    }

    /** Db.isOnline(); false nếu chưa có lớp Db hoặc lỗi. */
    public static boolean isDbOnline() {
        try {
            Class<?> c = Class.forName("com.smartresident.db.Db");
            return Boolean.TRUE.equals(c.getMethod("isOnline").invoke(null));
        } catch (Throwable t) {
            return false;
        }
    }

    /** Cấu hình hiện hành {url, user} (không trả mật khẩu); null nếu không đọc được. */
    public static String[] currentDbConfig() {
        try {
            Class<?> db = Class.forName("com.smartresident.db.Db");
            Object cfg = db.getMethod("config").invoke(null);
            String url = (String) cfg.getClass().getMethod("url").invoke(cfg);
            String user = (String) cfg.getClass().getMethod("user").invoke(cfg);
            return new String[]{url, user};
        } catch (Throwable t) {
            return null;
        }
    }

    /** Db.configure(DbConfig.of(url,user,password)). */
    public static void configureDb(String url, String user, String password) {
        try {
            Class<?> cfgC = Class.forName("com.smartresident.db.DbConfig");
            Object cfg = cfgC.getMethod("of", String.class, String.class, String.class).invoke(null, url, user, password);
            Class<?> db = Class.forName("com.smartresident.db.Db");
            db.getMethod("configure", cfgC).invoke(null, cfg);
        } catch (Throwable t) {
            System.err.println("[UI] Không áp dụng cấu hình DB trực tiếp (cần khởi động lại): " + t);
        }
    }

    /** Thử kết nối JDBC (timeout 5s). Ném AppException(DB_CONNECTION_ERROR) nếu thất bại. */
    public static void testConnection(String url, String user, String password) {
        Properties p = new Properties();
        p.setProperty("user", user == null ? "" : user);
        p.setProperty("password", password == null ? "" : password);
        p.setProperty("loginTimeout", "5");
        p.setProperty("connectTimeout", "5");
        try (Connection c = DriverManager.getConnection(url, p)) {
            if (!c.isValid(3)) throw new AppException(ErrorCode.DB_CONNECTION_ERROR);
        } catch (AppException e) {
            throw e;
        } catch (Exception e) {
            AppException ex = new AppException(ErrorCode.DB_CONNECTION_ERROR);
            System.err.println("[UI][" + ex.correlationId() + "] Thử kết nối DB thất bại: " + e.getClass().getSimpleName());
            throw ex;
        }
    }
}
