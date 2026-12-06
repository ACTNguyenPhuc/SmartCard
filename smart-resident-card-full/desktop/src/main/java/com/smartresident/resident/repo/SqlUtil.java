package com.smartresident.resident.repo;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/** Tiện ích JDBC dùng chung cho repository của resident/cards (chỉ PreparedStatement). */
public final class SqlUtil {
    private SqlUtil() {}

    /** Mẫu LIKE '%x%' đã escape % _ \ (dùng cùng ESCAPE '\'). */
    public static String like(String s) {
        String t = s.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return "%" + t + "%";
    }

    public static boolean notBlank(String s) { return s != null && !s.isBlank(); }

    public static String trimToNull(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    /** Gán lần lượt các tham số (UUID, String, Integer, BigDecimal, LocalDate...), trả vị trí tham số kế tiếp. */
    public static int bind(PreparedStatement ps, List<Object> args, int start) throws SQLException {
        int i = start;
        for (Object a : args) setObject(ps, i++, a);
        return i;
    }

    public static void setObject(PreparedStatement ps, int idx, Object v) throws SQLException {
        if (v == null) ps.setNull(idx, Types.OTHER);
        else if (v instanceof java.time.LocalDate d) ps.setObject(idx, d);
        else ps.setObject(idx, v);
    }

    public static void setString(PreparedStatement ps, int idx, String v) throws SQLException {
        if (v == null) ps.setNull(idx, Types.VARCHAR); else ps.setString(idx, v);
    }

    public static void setUuid(PreparedStatement ps, int idx, UUID v) throws SQLException {
        if (v == null) ps.setNull(idx, Types.OTHER); else ps.setObject(idx, v);
    }

    public static LocalDateTime ts(ResultSet rs, int col) throws SQLException {
        Timestamp t = rs.getTimestamp(col);
        return t == null ? null : t.toLocalDateTime();
    }

    public static UUID uuid(ResultSet rs, int col) throws SQLException { return rs.getObject(col, UUID.class); }
}
