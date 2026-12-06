package com.smartresident.testsupport;

import com.smartresident.admin.ConfigService;
import com.smartresident.auth.AuthService;
import com.smartresident.db.Db;
import com.smartresident.db.DbConfig;
import com.smartresident.db.Migrator;
import com.smartresident.security.Session;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * PostgreSQL nhúng (zonky, 16.4) cho test repository/service.
 *
 * <p>Cách dùng:
 * <pre>
 * &#64;ExtendWith(PgTestSupport.class)                         // một DB riêng cho cả lớp test (schema + seed), Db.configure tự gọi
 * class FooTest { ... PgTestSupport.resetData(); ... }       // khôi phục dữ liệu seed khi cần
 *
 * &#64;ExtendWith({PgTestSupport.class, PgTestSupport.ResetEach.class})   // reset trước MỖI test
 * </pre>
 * Server nhúng chỉ khởi động MỘT lần cho mỗi JVM (shutdown hook tự dừng). Schema + seed được nạp một lần vào DB mẫu
 * {@code src_template}; mỗi lớp test (và mỗi lần {@link #resetData()}) sao chép DB mẫu nên rất nhanh.
 * Nguồn SQL: {@code ../database/*.sql} (cwd = desktop/) hoặc {@code database/*.sql}, nếu không có thì classpath {@code /db/}.
 *
 * <p>Tiện ích: {@link #loginAs(String, String)} (tài khoản demo trong seed: admin/Admin@123, manager|reception|security|
 * finance|facility/Demo@123), {@link #logout()}, {@link #connection()}.
 */
public final class PgTestSupport implements BeforeAllCallback, AfterAllCallback {

    public static final String ADMIN_USER = "admin";
    public static final String ADMIN_PASSWORD = "Admin@123";
    public static final String DEMO_PASSWORD = "Demo@123";

    private static final String TEMPLATE = "src_template";
    private static final AtomicInteger SEQ = new AtomicInteger();

    private static EmbeddedPostgres pg;
    private static String currentDb;

    // ------------------------------------------------------------------------------ JUnit

    @Override
    public void beforeAll(ExtensionContext context) throws Exception {
        newDatabase();
    }

    @Override
    public void afterAll(ExtensionContext context) {
        Session.end();
    }

    /** Reset DB về dữ liệu seed trước mỗi test (đăng ký cùng {@link PgTestSupport}). */
    public static final class ResetEach implements BeforeEachCallback, AfterEachCallback {
        @Override public void beforeEach(ExtensionContext context) { resetData(); }
        @Override public void afterEach(ExtensionContext context) { Session.end(); }
    }

    // ------------------------------------------------------------------------------ API

    /** Khôi phục DB về trạng thái schema + seed (tạo lại từ DB mẫu), hủy phiên đăng nhập, xóa cache cấu hình. */
    public static synchronized void resetData() {
        try {
            if (currentDb == null) { newDatabase(); return; }
            String old = currentDb;
            currentDb = null;
            Session.end();
            admin("DROP DATABASE IF EXISTS " + old + " WITH (FORCE)");
            newDatabase();
        } catch (Exception e) {
            throw new IllegalStateException("resetData thất bại: " + e.getMessage(), e);
        }
    }

    /** Kết nối trực tiếp (superuser) tới DB test hiện tại, để kiểm chứng/chuẩn bị dữ liệu bằng SQL. */
    public static Connection connection() throws SQLException {
        if (currentDb == null) throw new IllegalStateException("Chưa khởi tạo DB test (dùng @ExtendWith(PgTestSupport.class)).");
        return DriverManager.getConnection(pg.getJdbcUrl("postgres", currentDb));
    }

    /** Đăng nhập thật qua AuthService (phiên được đặt vào {@link Session}). */
    public static Session loginAs(String username, String password) {
        return new AuthService().login(username, password.toCharArray());
    }

    public static Session loginAdmin() { return loginAs(ADMIN_USER, ADMIN_PASSWORD); }

    public static void logout() { Session.end(); }

    /** Tạo một DB TRỐNG (chưa có bảng) và trả cấu hình kết nối; KHÔNG gọi Db.configure. Dùng test Migrator. */
    public static synchronized DbConfig emptyDatabase() {
        try {
            start();
            String name = "empty_" + SEQ.incrementAndGet() + "_" + Long.toString(System.nanoTime(), 36);
            admin("CREATE DATABASE " + name);
            return DbConfig.of(pg.getJdbcUrl("postgres", name), "postgres", "");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Cấu hình kết nối tới DB test hiện tại. */
    public static DbConfig currentConfig() { return DbConfig.of(jdbcUrl(), "postgres", ""); }

    public static String jdbcUrl() { return pg.getJdbcUrl("postgres", currentDb); }

    // ------------------------------------------------------------------------------ nội bộ

    private static synchronized void newDatabase() throws Exception {
        start();
        String name = "test_" + SEQ.incrementAndGet() + "_" + Long.toString(System.nanoTime(), 36);
        admin("CREATE DATABASE " + name + " TEMPLATE " + TEMPLATE);
        currentDb = name;
        Session.end();
        Db.configure(DbConfig.of(pg.getJdbcUrl("postgres", name), "postgres", ""));
        ConfigService.clearCache();
    }

    private static synchronized void start() throws Exception {
        if (pg != null) return;
        EmbeddedPostgres p = EmbeddedPostgres.builder().start();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try { p.close(); } catch (Exception ignored) { /* thoát JVM */ }
        }, "pg-embedded-shutdown"));
        pg = p;
        admin("CREATE DATABASE " + TEMPLATE);
        try (Connection c = DriverManager.getConnection(p.getJdbcUrl("postgres", TEMPLATE))) {
            c.setAutoCommit(false);
            Migrator.runScript(c, sql("schema.sql"));
            Migrator.runScript(c, sql("seed.sql"));
            c.commit();
        }
    }

    private static void admin(String sql) throws SQLException {
        try (Connection c = pg.getPostgresDatabase().getConnection(); Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }

    private static String sql(String file) throws IOException {
        for (String dir : new String[]{"../database/", "database/", "../../database/"}) {
            Path p = Path.of(dir + file);
            if (Files.isRegularFile(p)) return strip(Files.readString(p, StandardCharsets.UTF_8));
        }
        return Migrator.readResource("/db/" + file);
    }

    private static String strip(String s) { return s.startsWith("﻿") ? s.substring(1) : s; }
}
