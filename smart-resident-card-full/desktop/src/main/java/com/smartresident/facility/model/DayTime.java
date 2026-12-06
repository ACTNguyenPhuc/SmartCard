package com.smartresident.facility.model;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

/**
 * Giờ trong ngày có hỗ trợ "24:00" (hết ngày) để tiện ích mở cửa 24/24. {@link LocalTime} không biểu diễn được 24:00,
 * nên dùng {@link LocalTime#MAX} làm dấu hiệu: ở DB là {@code TIME '24:00:00'} (PostgreSQL cho phép), ở booking là
 * 00:00 của ngày hôm sau ({@link #at}).
 */
public final class DayTime {
    private DayTime() {}

    /** 24:00 */
    public static final LocalTime END = LocalTime.MAX;

    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");

    public static boolean isEnd(LocalTime t) {
        return t != null && t.getHour() == 23 && t.getMinute() == 59 && t.getSecond() == 59;
    }

    /** "HH:mm", riêng hết ngày là "24:00". */
    public static String fmt(LocalTime t) {
        return t == null ? "—" : isEnd(t) ? "24:00" : HM.format(t);
    }

    /** "6:00" / "06:00" / "24:00" -> LocalTime (24:00 = {@link #END}); null nếu sai. */
    public static LocalTime parse(Object o) {
        if (o == null) return null;
        String[] p = o.toString().trim().split(":");
        if (p.length != 2) return null;
        try {
            int h = Integer.parseInt(p[0].trim()), m = Integer.parseInt(p[1].trim());
            if (h == 24 && m == 0) return END;
            if (h < 0 || h > 23 || m < 0 || m > 59) return null;
            return LocalTime.of(h, m);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Bỏ giây/nano (trừ hết ngày). */
    public static LocalTime norm(LocalTime t) {
        return t == null || isEnd(t) ? (t == null ? null : END) : t.withSecond(0).withNano(0);
    }

    /** Thời điểm {@code t} của ngày {@code d}; 24:00 = 00:00 ngày hôm sau. */
    public static LocalDateTime at(LocalDate d, LocalTime t) {
        return isEnd(t) ? d.plusDays(1).atStartOfDay() : d.atTime(t);
    }

    /** Giờ trong ngày {@code day} của {@code dt}; 00:00 ngày hôm sau = 24:00. */
    public static LocalTime timeOf(LocalDateTime dt, LocalDate day) {
        return dt.toLocalDate().isAfter(day) && dt.toLocalTime().equals(LocalTime.MIDNIGHT) ? END : dt.toLocalTime();
    }

    /** Gán tham số kiểu TIME (24:00 ghi thành '24:00:00'). */
    public static void bind(PreparedStatement ps, int i, LocalTime t) throws SQLException {
        if (isEnd(t)) ps.setObject(i, "24:00:00", java.sql.Types.OTHER);
        else ps.setObject(i, t);
    }

    /** Đọc cột TIME (24:00:00 -> {@link #END}). */
    public static LocalTime read(java.sql.ResultSet rs, int i) throws SQLException {
        String s = rs.getString(i);
        if (s == null) return null;
        if (s.startsWith("24:")) return END;
        return LocalTime.parse(s);
    }
}
