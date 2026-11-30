package com.smartresident.db;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;

/** Cấp kết nối JDBC. Đọc db.properties trong classpath, file db.properties cạnh thư mục chạy sẽ ghi đè. */
public final class Database {
    private static final Properties PROPS = load();

    private Database() {
    }

    private static Properties load() {
        Properties p = new Properties();
        p.setProperty("db.url", "jdbc:postgresql://localhost:5432/smart_resident");
        p.setProperty("db.user", "postgres");
        p.setProperty("db.password", "postgres");
        try (InputStream in = Database.class.getResourceAsStream("/db.properties")) {
            if (in != null) {
                p.load(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
            }
            Path external = Path.of("db.properties");
            if (Files.exists(external)) {
                try (var r = Files.newBufferedReader(external, StandardCharsets.UTF_8)) {
                    p.load(r);
                }
            }
        } catch (IOException e) {
            System.err.println("Không đọc được db.properties: " + e.getMessage());
        }
        return p;
    }

    public static Connection get() throws SQLException {
        return DriverManager.getConnection(PROPS.getProperty("db.url"),
                PROPS.getProperty("db.user"), PROPS.getProperty("db.password"));
    }

    /** Dịch SQLException sang thông báo dễ hiểu cho người dùng. */
    public static String friendlyMessage(SQLException e) {
        String state = e.getSQLState();
        if ("23505".equals(state)) {
            return "Dữ liệu bị trùng (mã, số CCCD, căn hộ hoặc thẻ đang hoạt động đã tồn tại).";
        }
        if ("23503".equals(state)) {
            return "Dữ liệu đang được tham chiếu ở nơi khác nên không thể xóa.";
        }
        if ("23514".equals(state)) {
            return "Dữ liệu không hợp lệ: " + e.getMessage();
        }
        if (state != null && state.startsWith("08")) {
            return "Không kết nối được PostgreSQL. Kiểm tra db.properties và dịch vụ PostgreSQL.";
        }
        return e.getMessage();
    }
}
