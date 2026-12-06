package com.smartresident.db;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Cấu hình kết nối DB. {@link #load()} gộp các nguồn theo thứ tự ưu tiên giảm dần:
 * -Dsrc.db=&lt;file&gt;, ./db.properties, ~/.smartresident/db.properties, classpath /db.properties
 * (nguồn ưu tiên cao ghi đè từng khóa của nguồn thấp hơn). Khóa: db.url, db.user, db.password.
 * Mật khẩu không bao giờ được in ra log ({@link #toString()} che mật khẩu).
 */
public record DbConfig(String url, String user, String password) {

    public static final String DEFAULT_URL = "jdbc:postgresql://localhost:5432/smart_resident";

    public DbConfig {
        if (url == null || url.isBlank()) url = DEFAULT_URL;
        if (user == null) user = "postgres";
        if (password == null) password = "";
    }

    public static DbConfig of(String url, String user, String password) { return new DbConfig(url, user, password); }

    public static DbConfig load() {
        Properties p = new Properties();
        // thấp -> cao
        try (InputStream in = DbConfig.class.getResourceAsStream("/db.properties")) {
            if (in != null) try (Reader r = new java.io.InputStreamReader(in, StandardCharsets.UTF_8)) { p.load(r); }
        } catch (IOException e) {
            warn("classpath:/db.properties", e);
        }
        String home = System.getProperty("user.home");
        if (home != null) merge(p, Path.of(home, ".smartresident", "db.properties"));
        merge(p, Path.of("db.properties"));
        String explicit = System.getProperty("src.db");
        if (explicit != null && !explicit.isBlank()) merge(p, Path.of(explicit));
        // ghi đè trực tiếp bằng system property (tiện cho test/CI)
        for (String k : new String[]{"db.url", "db.user", "db.password"}) {
            String v = System.getProperty(k);
            if (v != null) p.setProperty(k, v);
        }
        return new DbConfig(p.getProperty("db.url"), p.getProperty("db.user"), p.getProperty("db.password"));
    }

    private static void merge(Properties target, Path file) {
        if (!Files.isRegularFile(file)) return;
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            target.load(r);
        } catch (IOException e) {
            warn(file.toString(), e);
        }
    }

    private static void warn(String what, IOException e) {
        System.err.println("[DB] Không đọc được " + what + ": " + e.getClass().getSimpleName());
    }

    @Override public String toString() { return "DbConfig[url=" + url + ", user=" + user + ", password=***]"; }
}
