package com.smartresident.servicereq.repo;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/** Tiện ích JDBC nội bộ (không SQL nghiệp vụ). */
final class Sql {
    private Sql() {}

    /** Bind danh sách tham số theo kiểu; trả chỉ số tham số kế tiếp. */
    static int bind(PreparedStatement ps, List<Object> args, int from) throws SQLException {
        int i = from;
        for (Object a : args) {
            if (a instanceof LocalDateTime t) ps.setTimestamp(i++, Timestamp.valueOf(t));
            else ps.setObject(i++, a);
        }
        return i;
    }

    static LocalDateTime ts(ResultSet rs, int col) throws SQLException {
        Timestamp t = rs.getTimestamp(col);
        return t == null ? null : t.toLocalDateTime();
    }

    static UUID uuid(ResultSet rs, int col) throws SQLException { return rs.getObject(col, UUID.class); }

    /** Mẫu ILIKE an toàn (escape % _ \). */
    static String like(String s) {
        String t = s.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return "%" + t + "%";
    }

    static boolean blank(String s) { return s == null || s.isBlank(); }
}
