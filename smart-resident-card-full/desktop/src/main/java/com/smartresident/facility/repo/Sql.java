package com.smartresident.facility.repo;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

/** Tiện ích JDBC nhỏ cho repository tiện ích (chỉ PreparedStatement). */
public final class Sql {
    private Sql() {}

    /** Gán tham số theo thứ tự; trả về chỉ số tham số kế tiếp. */
    public static int bind(PreparedStatement ps, List<Object> args, int start) throws SQLException {
        int i = start;
        for (Object a : args) {
            if (a instanceof LocalDateTime t) ps.setTimestamp(i, Timestamp.valueOf(t));
            else if (a instanceof LocalTime t) ps.setObject(i, t);
            else if (a instanceof LocalDate d) ps.setObject(i, d);
            else ps.setObject(i, a);
            i++;
        }
        return i;
    }

    public static void setUuid(PreparedStatement ps, int i, UUID v) throws SQLException {
        if (v == null) ps.setNull(i, Types.OTHER); else ps.setObject(i, v);
    }

    /** Mẫu ILIKE an toàn (đã escape %, _, \). Dùng với {@code ILIKE ? ESCAPE '\'}. */
    public static String like(String s) {
        String t = s.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return "%" + t + "%";
    }

    public static boolean blank(String s) { return s == null || s.isBlank(); }

    /** Dựng map chi tiết audit (cặp khóa, giá trị; bỏ giá trị null). */
    public static java.util.Map<String, Object> details(Object... kv) {
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) if (kv[i + 1] != null) m.put(String.valueOf(kv[i]), kv[i + 1]);
        return m;
    }

    public static LocalDateTime ts(ResultSet rs, int i) throws SQLException {
        Timestamp t = rs.getTimestamp(i);
        return t == null ? null : t.toLocalDateTime();
    }

    public static UUID uuid(ResultSet rs, int i) throws SQLException { return rs.getObject(i, UUID.class); }

    public static LocalTime time(ResultSet rs, int i) throws SQLException { return com.smartresident.facility.model.DayTime.read(rs, i); }

    public static Integer intOrNull(ResultSet rs, int i) throws SQLException {
        int v = rs.getInt(i);
        return rs.wasNull() ? null : v;
    }
}
