package com.smartresident.db;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Khởi tạo DB trống từ /db/schema.sql + /db/seed.sql (copy từ ../database/*.sql vào classpath khi build).
 * Dùng ở màn cấu hình của Admin: {@link #isEmpty()} rồi {@link #migrate()}.
 */
public final class Migrator {
    private Migrator() {}

    public static final String SCHEMA_RESOURCE = "/db/schema.sql";
    public static final String SEED_RESOURCE = "/db/seed.sql";

    /** DB "trống" = chưa có bảng app_user. */
    public static boolean isEmpty() {
        try (Connection c = Db.open()) {
            return isEmpty(c);
        } catch (SQLException e) {
            throw Db.translate(e);
        }
    }

    public static boolean isEmpty(Connection c) throws SQLException {
        try (Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT to_regclass('public.app_user') IS NULL")) {
            return rs.next() && rs.getBoolean(1);
        }
    }

    /** Tạo schema + nạp seed trong MỘT transaction; từ chối nếu DB đã có dữ liệu. */
    public static void migrate() {
        Db.txVoid(c -> {
            if (!isEmpty(c)) throw new AppException(ErrorCode.INVALID_STATE, "Cơ sở dữ liệu đã được khởi tạo.");
            migrate(c);
        });
    }

    /** Chạy schema + seed (từ classpath) trên kết nối cho trước (người gọi lo transaction). */
    public static void migrate(Connection c) throws SQLException {
        runScript(c, readResource(SCHEMA_RESOURCE));
        runScript(c, readResource(SEED_RESOURCE));
    }

    /** Chạy một script SQL nhiều câu lệnh (driver tự tách; hỗ trợ dollar-quoting). */
    public static void runScript(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }

    public static String readResource(String path) {
        try (InputStream in = Migrator.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new AppException(ErrorCode.INTERNAL_ERROR, "Thiếu tài nguyên khởi tạo cơ sở dữ liệu: " + path);
            }
            String s = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return s.startsWith("﻿") ? s.substring(1) : s;
        } catch (IOException e) {
            throw new AppException(ErrorCode.INTERNAL_ERROR, ErrorCode.INTERNAL_ERROR.defaultMessage(), e);
        }
    }
}
