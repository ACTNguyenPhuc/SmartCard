package com.smartresident;

import com.smartresident.admin.ConfigService;
import com.smartresident.db.Db;
import com.smartresident.db.DbConfig;
import com.smartresident.db.Migrator;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Khởi động PostgreSQL nhúng (zonky) cho {@link DemoMain}: cổng ngẫu nhiên, nạp schema.sql + seed.sql
 * (chỉ khi CSDL còn trống), rồi {@code Db.configure}. Có thể giữ dữ liệu giữa các lần chạy bằng {@code persistDir}.
 */
final class DemoDb {
    private DemoDb() {}

    private static EmbeddedPostgres pg;

    /** @param persistDir thư mục dữ liệu PG giữ lại giữa các lần chạy; null = thư mục tạm, xóa khi thoát. */
    static synchronized void start(Path persistDir) throws IOException, SQLException {
        if (pg != null) return;
        EmbeddedPostgres.Builder b = EmbeddedPostgres.builder();
        if (persistDir != null) {
            Files.createDirectories(persistDir);
            b.setDataDirectory(persistDir.toAbsolutePath()).setCleanDataDirectory(false);
        }
        EmbeddedPostgres p = b.start();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try { p.close(); } catch (Exception ignored) { /* thoát JVM */ }
        }, "demo-pg-shutdown"));
        pg = p;
        String url = p.getJdbcUrl("postgres", "postgres");
        boolean empty;
        try (Connection c = DriverManager.getConnection(url); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT to_regclass('public.app_user') IS NULL")) {
            rs.next();
            empty = rs.getBoolean(1);
        }
        if (empty) {
            try (Connection c = DriverManager.getConnection(url)) {
                c.setAutoCommit(false);
                Migrator.runScript(c, sql("schema.sql"));
                Migrator.runScript(c, sql("seed.sql"));
                c.commit();
            }
            System.out.println("[Demo] Đã nạp schema.sql + seed.sql");
        } else {
            System.out.println("[Demo] Dùng lại dữ liệu đã có trong " + persistDir);
        }
        Db.configure(DbConfig.of(url, "postgres", ""));
        ConfigService.clearCache();
        System.out.println("[Demo] PostgreSQL nhúng: " + url);
    }

    private static String sql(String file) throws IOException {
        for (String dir : new String[]{"../database/", "database/", "../../database/"}) {
            Path p = Path.of(dir + file);
            if (Files.isRegularFile(p)) {
                String s = Files.readString(p, StandardCharsets.UTF_8);
                return s.startsWith("﻿") ? s.substring(1) : s;
            }
        }
        return Migrator.readResource("/db/" + file);
    }
}
