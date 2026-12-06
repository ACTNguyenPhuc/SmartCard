package com.smartresident.db;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;

/**
 * Cổng truy cập PostgreSQL duy nhất của ứng dụng. SQLException luôn được chuyển thành {@link AppException}
 * (thông báo tiếng Việt, không lộ SQL); chi tiết kỹ thuật chỉ ghi ra stderr kèm correlationId.
 */
public final class Db {
    private Db() {}

    /** Công việc trả giá trị chạy trong một transaction. */
    @FunctionalInterface
    public interface TxWork<T> { T run(Connection c) throws SQLException; }

    /** Công việc không trả giá trị chạy trong một transaction. */
    @FunctionalInterface
    public interface TxVoid { void run(Connection c) throws SQLException; }

    private static final long ONLINE_CACHE_MS = 3000;

    private static volatile DbConfig config;
    private static volatile boolean onlineCached;
    private static volatile long onlineCheckedAt;

    /** Đặt cấu hình (UI cấu hình / test). Xóa cache trạng thái online. */
    public static void configure(DbConfig cfg) {
        config = cfg;
        onlineCheckedAt = 0;
    }

    /** Cấu hình hiện hành; nếu chưa configure thì nạp từ db.properties (xem {@link DbConfig#load()}). */
    public static DbConfig config() {
        DbConfig c = config;
        if (c == null) {
            synchronized (Db.class) {
                c = config;
                if (c == null) { c = DbConfig.load(); config = c; }
            }
        }
        return c;
    }

    /** Mở kết nối MỚI (autocommit bật). Người gọi phải đóng. Lỗi -> DB_CONNECTION_ERROR. */
    public static Connection open() throws AppException {
        DbConfig c = config();
        Properties p = new Properties();
        p.setProperty("user", c.user());
        p.setProperty("password", c.password());
        p.setProperty("loginTimeout", "5");
        p.setProperty("connectTimeout", "5");
        p.setProperty("ApplicationName", "SmartResidentCard");
        try {
            return DriverManager.getConnection(c.url(), p);
        } catch (SQLException e) {
            // 28xxx (sai thông tin đăng nhập) và mọi lỗi mở kết nối đều xem như lỗi kết nối
            AppException ex = new AppException(ErrorCode.DB_CONNECTION_ERROR);
            logTech(ex, "open", e);
            throw ex;
        }
    }

    public static <T> T tx(TxWork<T> work) {
        Connection c = open();
        try {
            c.setAutoCommit(false);
            T result;
            try {
                result = work.run(c);
                c.commit();
            } catch (SQLException e) {
                rollbackQuietly(c, e);
                throw translate(e, "tx");
            } catch (RuntimeException | Error e) {
                rollbackQuietly(c, e);
                throw e;
            }
            return result;
        } catch (SQLException e) {   // setAutoCommit
            throw translate(e, "tx-setup");
        } finally {
            closeQuietly(c);
        }
    }

    public static void txVoid(TxVoid work) {
        tx(c -> { work.run(c); return null; });
    }

    /** Ping nhanh, cache ~3 giây. Không bao giờ ném lỗi. */
    public static boolean isOnline() {
        long now = System.currentTimeMillis();
        if (now - onlineCheckedAt < ONLINE_CACHE_MS) return onlineCached;
        boolean ok = false;
        try (Connection c = open(); Statement st = c.createStatement()) {
            st.setQueryTimeout(3);
            st.execute("SELECT 1");
            ok = true;
        } catch (Exception ignored) {
            ok = false;
        }
        onlineCached = ok;
        onlineCheckedAt = System.currentTimeMillis();
        return ok;
    }

    /** Chuyển SQLException -> AppException (public để service tự dùng khi bắt SQLException). */
    public static AppException translate(SQLException e) { return translate(e, "sql"); }

    static AppException translate(SQLException e, String where) {
        String state = e.getSQLState() == null ? "" : e.getSQLState();
        AppException ex;
        if (state.startsWith("08") || state.startsWith("28") || state.startsWith("57P")) {
            ex = new AppException(ErrorCode.DB_CONNECTION_ERROR, ErrorCode.DB_CONNECTION_ERROR.defaultMessage(), e);
        } else if (state.equals("23505")) {
            ex = new AppException(ErrorCode.CONFLICT, ErrorCode.CONFLICT.defaultMessage(), e);
        } else if (state.equals("23503")) {
            ex = new AppException(ErrorCode.CONFLICT,
                    "Dữ liệu đang được tham chiếu bởi bản ghi khác hoặc tham chiếu tới bản ghi không tồn tại.", e);
        } else if (state.equals("23514") || state.equals("23502") || state.equals("23001") || state.startsWith("22")) {
            ex = new AppException(ErrorCode.VALIDATION_ERROR, ErrorCode.VALIDATION_ERROR.defaultMessage(), e);
        } else if (state.equals("P0001")) {       // RAISE EXCEPTION từ trigger/hàm: ràng buộc nghiệp vụ ở DB
            ex = new AppException(ErrorCode.VALIDATION_ERROR, ErrorCode.VALIDATION_ERROR.defaultMessage(), e);
        } else {
            ex = new AppException(ErrorCode.TRANSACTION_FAILED, ErrorCode.TRANSACTION_FAILED.defaultMessage(), e);
        }
        logTech(ex, where, e);
        return ex;
    }

    private static void logTech(AppException ex, String where, SQLException e) {
        System.err.println("[DB][" + ex.correlationId() + "] " + where + " -> " + ex.code()
                + " SQLState=" + e.getSQLState() + " " + firstLine(e.getMessage()));
    }

    private static String firstLine(String s) {
        if (s == null) return "";
        int i = s.indexOf('\n');
        return i < 0 ? s : s.substring(0, i);
    }

    private static void rollbackQuietly(Connection c, Throwable cause) {
        try { c.rollback(); } catch (SQLException re) { cause.addSuppressed(re); }
    }

    private static void closeQuietly(Connection c) {
        try { c.close(); } catch (SQLException ignored) { /* nothing */ }
    }
}
