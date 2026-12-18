package com.smartresident.admin;

import com.smartresident.audit.Audit;
import com.smartresident.db.Db;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.security.Session;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Cấu hình hệ thống (UI-15, bảng app_setting). Đọc (getString/getInt/...) không yêu cầu quyền (mọi service dùng),
 * có cache ngắn ({@value #CACHE_MS} ms); liệt kê/ghi cần CONFIG_MANAGE; ghi được validate theo kiểu và audit CONFIG_CHANGED.
 */
public class ConfigService {

    public static final long CACHE_MS = 5000;

    /** Một dòng cấu hình. */
    public record Setting(String key, String value, String category, String description,
                          LocalDateTime updatedAt, String updatedBy) {}

    private enum Type { INT, BOOL, DECIMAL, STRING, ENUM }

    private record Spec(Type type, Long min, Long max, java.util.Set<String> allowed) {
        static Spec ofInt(long min, long max) { return new Spec(Type.INT, min, max, null); }
        static Spec ofEnum(String... values) { return new Spec(Type.ENUM, null, null, java.util.Set.of(values)); }
        static Spec ofBool() { return new Spec(Type.BOOL, null, null, null); }
    }

    /** Khóa đã biết: kiểu + khoảng giá trị hợp lệ. Khóa khác: suy ra kiểu từ giá trị hiện có. */
    private static final Map<String, Spec> KNOWN = new LinkedHashMap<>();
    static {
        KNOWN.put("auth.max_failed", Spec.ofInt(1, 20));
        KNOWN.put("auth.lock_minutes", Spec.ofInt(0, 1440));
        KNOWN.put("auth.idle_lock_minutes", Spec.ofInt(0, 1440));
        KNOWN.put("card.challenge_ttl_seconds", Spec.ofInt(10, 300));
        KNOWN.put("card.authenticated_ttl_seconds", Spec.ofInt(10, 600));
        KNOWN.put("card.apdu_timeout_ms", Spec.ofInt(500, 60000));
        KNOWN.put("card.pin_min_len", Spec.ofInt(4, 12));
        KNOWN.put("card.pin_max_len", Spec.ofInt(4, 12));
        KNOWN.put("card.pin_retry_limit", Spec.ofInt(1, 10));
        KNOWN.put("card.puk_retry_limit", Spec.ofInt(1, 10));
        KNOWN.put("card.kdf_iterations", Spec.ofInt(1000, 65535));        // khớp giới hạn applet (APDU_SPEC PERSONALIZE)
        KNOWN.put("card.kdf_iterations_min", Spec.ofInt(1000, 65535));
        KNOWN.put("card.puk_min_len", Spec.ofInt(8, 16));
        KNOWN.put("card.puk_max_len", Spec.ofInt(8, 16));
        KNOWN.put("recovery.request_ttl_days", Spec.ofInt(1, 90));
        KNOWN.put("card.default_pin", new Spec(Type.STRING, null, null, null));          // chuỗi chữ số: không chuẩn hóa thành số
        KNOWN.put("card.recovery.store_path", new Spec(Type.STRING, null, null, null));
        KNOWN.put("booking.requires_pin", Spec.ofBool());
        KNOWN.put("booking.default_status", Spec.ofEnum("PENDING", "CONFIRMED"));
        KNOWN.put("wallet.max_topup_amount", Spec.ofInt(1, 10_000_000_000L));
        KNOWN.put("wallet.payment_requires_signature", Spec.ofBool());
        KNOWN.put("parcel.duplicate_tracking_policy", Spec.ofEnum("WARN", "REJECT"));
        KNOWN.put("parcel.handover_requires_signature", Spec.ofBool());
        KNOWN.put("report.max_range_days", Spec.ofInt(1, 3660));
    }

    /** Khóa cho phép giá trị rỗng (rỗng = dùng mặc định của hệ thống). */
    private static final java.util.Set<String> ALLOW_EMPTY = java.util.Set.of("card.recovery.store_path");

    /** Giá trị mặc định của các khóa lõi khi bảng chưa có dòng tương ứng. */
    private static final Map<String, String> DEFAULTS = Map.of(
            "auth.max_failed", "5",
            "card.challenge_ttl_seconds", "45");

    private record Cached(String value, long at) {}
    private static final Map<String, Cached> CACHE = new ConcurrentHashMap<>();

    public static void clearCache() { CACHE.clear(); }

    // ---- đọc không cần quyền -----------------------------------------------------------------

    public String getString(String key, String def) {
        String v = read(key);
        return v == null ? def : v;
    }

    public int getInt(String key, int def) {
        String v = read(key);
        if (v == null) return def;
        try { return Integer.parseInt(v.trim()); } catch (NumberFormatException e) { return def; }
    }

    public long getLong(String key, long def) {
        String v = read(key);
        if (v == null) return def;
        try { return Long.parseLong(v.trim()); } catch (NumberFormatException e) { return def; }
    }

    public boolean getBoolean(String key, boolean def) {
        String v = read(key);
        if (v == null) return def;
        String t = v.trim();
        if (t.equalsIgnoreCase("true") || t.equals("1")) return true;
        if (t.equalsIgnoreCase("false") || t.equals("0")) return false;
        return def;
    }

    /** Đọc trực tiếp (không cache) trên một kết nối sẵn có; null nếu thiếu và không có mặc định lõi. */
    public static String read(Connection c, String key) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT setting_value FROM app_setting WHERE setting_key = ?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) return rs.getString(1);
            }
        }
        return DEFAULTS.get(key);
    }

    public static int readInt(Connection c, String key, int def) throws SQLException {
        String v = read(c, key);
        if (v == null) return def;
        try { return Integer.parseInt(v.trim()); } catch (NumberFormatException e) { return def; }
    }

    private static String read(String key) {
        long now = System.currentTimeMillis();
        Cached c = CACHE.get(key);
        if (c != null && now - c.at() < CACHE_MS) return c.value();
        try (Connection con = Db.open()) {
            String v = read(con, key);
            CACHE.put(key, new Cached(v, now));
            return v;
        } catch (SQLException e) {
            throw Db.translate(e);
        }
    }

    // ---- quản trị (CONFIG_MANAGE) ------------------------------------------------------------

    public List<Setting> list() {
        Guard.require(Permission.CONFIG_MANAGE);
        return Db.tx(c -> {
            List<Setting> out = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT s.setting_key, s.setting_value, s.category, s.description, s.updated_at, u.username "
                            + "FROM app_setting s LEFT JOIN app_user u ON u.user_id = s.updated_by "
                            + "ORDER BY s.category, s.setting_key");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(map(rs));
            }
            return out;
        });
    }

    public Setting get(String key) {
        Guard.require(Permission.CONFIG_MANAGE);
        return Db.tx(c -> find(c, key));
    }

    /** Đặt giá trị cấu hình: validate theo kiểu, audit CONFIG_CHANGED (fail-closed, cùng transaction). */
    public Setting set(String key, String value) {
        Session s = Guard.require(Permission.CONFIG_MANAGE);
        if (key == null || key.isBlank()) throw new AppException(ErrorCode.VALIDATION_ERROR, "Khóa cấu hình không được để trống.");
        String k = key.trim();
        String v = value == null ? "" : value.trim();
        Setting result = Db.tx(c -> {
            Setting old = lockExisting(c, k);
            if (old == null && !KNOWN.containsKey(k)) {
                throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy khóa cấu hình: " + k);
            }
            String normalized = validate(k, v, old == null ? null : old.value());
            if (old == null) {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO app_setting(setting_key, setting_value, category, updated_by) VALUES (?,?,?,?)")) {
                    ps.setString(1, k);
                    ps.setString(2, normalized);
                    ps.setString(3, categoryOf(k));
                    ps.setObject(4, s.userId());
                    ps.executeUpdate();
                }
            } else {
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE app_setting SET setting_value = ?, updated_at = now(), updated_by = ? WHERE setting_key = ?")) {
                    ps.setString(1, normalized);
                    ps.setObject(2, s.userId());
                    ps.setString(3, k);
                    ps.executeUpdate();
                }
            }
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("key", k);
            d.put("old", old == null ? null : old.value());
            d.put("new", normalized);
            Audit.logCritical(c, "CONFIG_CHANGED", "CONFIG", k, Audit.SUCCESS, d);
            return find(c, k);
        });
        CACHE.remove(k);
        return result;
    }

    // ---- nội bộ ------------------------------------------------------------------------------

    private static Setting lockExisting(Connection c, String key) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT s.setting_key, s.setting_value, s.category, s.description, s.updated_at, u.username "
                        + "FROM app_setting s LEFT JOIN app_user u ON u.user_id = s.updated_by "
                        + "WHERE s.setting_key = ? FOR UPDATE OF s")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? map(rs) : null;
            }
        }
    }

    private static Setting find(Connection c, String key) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT s.setting_key, s.setting_value, s.category, s.description, s.updated_at, u.username "
                        + "FROM app_setting s LEFT JOIN app_user u ON u.user_id = s.updated_by WHERE s.setting_key = ?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy khóa cấu hình: " + key);
                return map(rs);
            }
        }
    }

    private static Setting map(ResultSet rs) throws SQLException {
        Timestamp ts = rs.getTimestamp(5);
        return new Setting(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                ts == null ? null : ts.toLocalDateTime(), rs.getString(6));
    }

    private static String categoryOf(String key) {
        int i = key.indexOf('.');
        String p = i > 0 ? key.substring(0, i) : "general";
        return p.toUpperCase(java.util.Locale.ROOT);
    }

    /** Trả giá trị đã chuẩn hóa hoặc ném VALIDATION_ERROR (tiếng Việt, nêu rõ khóa). */
    static String validate(String key, String value, String currentValue) {
        Spec spec = KNOWN.get(key);
        Type type = spec != null ? spec.type() : infer(currentValue);
        if (value.length() > 2000) throw bad(key, "quá dài");
        switch (type) {
            case INT -> {
                long n;
                try { n = Long.parseLong(value); } catch (NumberFormatException e) { throw bad(key, "phải là số nguyên"); }
                if (spec != null) {
                    if (spec.min() != null && n < spec.min()) throw bad(key, "phải >= " + spec.min());
                    if (spec.max() != null && n > spec.max()) throw bad(key, "phải <= " + spec.max());
                }
                return Long.toString(n);
            }
            case DECIMAL -> {
                try { return new BigDecimal(value).toPlainString(); } catch (NumberFormatException e) { throw bad(key, "phải là số"); }
            }
            case BOOL -> {
                if (value.equalsIgnoreCase("true")) return "true";
                if (value.equalsIgnoreCase("false")) return "false";
                throw bad(key, "phải là true hoặc false");
            }
            case ENUM -> {
                String u = value.toUpperCase(java.util.Locale.ROOT);
                if (spec == null || !spec.allowed().contains(u)) {
                    throw bad(key, "chỉ nhận một trong: " + String.join(", ", new java.util.TreeSet<>(spec.allowed())));
                }
                return u;
            }
            default -> {
                if (value.isEmpty() && !ALLOW_EMPTY.contains(key)) throw bad(key, "không được để trống");
                if (key.equals("card.default_pin") && !value.matches("[0-9]{6,8}")) throw bad(key, "PIN mặc định gồm 6–8 chữ số");
                return value;
            }
        }
    }

    private static Type infer(String current) {
        if (current == null) return Type.STRING;
        String t = current.trim();
        if (t.equalsIgnoreCase("true") || t.equalsIgnoreCase("false")) return Type.BOOL;
        if (t.matches("[-+]?\\d+")) return Type.INT;
        if (t.matches("[-+]?\\d*\\.\\d+")) return Type.DECIMAL;
        return Type.STRING;
    }

    private static AppException bad(String key, String why) {
        return new AppException(ErrorCode.VALIDATION_ERROR, "Giá trị cấu hình '" + key + "' không hợp lệ: " + why + ".");
    }
}
