package com.smartresident.ui.screens;

import com.smartresident.admin.AuditEntry;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Logic thuần cho UI Audit/Người dùng: định dạng JSON đẹp (đọc-only), tóm tắt một dòng, parse ngày giờ nhập tay,
 * xuất CSV. Không phụ thuộc Swing để test được.
 */
public final class AuditFormat {
    private AuditFormat() {}

    public static final DateTimeFormatter FULL = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss");
    public static final DateTimeFormatter SHORT = DateTimeFormatter.ofPattern("dd/MM HH:mm");
    public static final DateTimeFormatter INPUT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    public static final DateTimeFormatter INPUT_DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    // ---------------------------------------------------------------------------- ngày giờ

    /**
     * Nhập "yyyy-MM-dd HH:mm" hoặc "yyyy-MM-dd" (khi {@code endOfDay} và chỉ có ngày -> trả 00:00 ngày kế tiếp, để dùng làm
     * cận trên LOẠI TRỪ). Rỗng -> null. Sai định dạng -> IllegalArgumentException (thông báo tiếng Việt).
     */
    public static LocalDateTime parseInput(String text, boolean endOfDay) {
        if (text == null || text.isBlank()) return null;
        String t = text.trim().replace('T', ' ');
        try {
            if (t.length() <= 10) {
                LocalDate d = LocalDate.parse(t, INPUT_DATE);
                return endOfDay ? d.plusDays(1).atStartOfDay() : d.atStartOfDay();
            }
            return LocalDateTime.parse(t, INPUT);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Nhập theo dạng yyyy-MM-dd HH:mm (ví dụ 2026-12-06 08:30) hoặc yyyy-MM-dd.");
        }
    }

    public static String time(LocalDateTime t) { return t == null ? "—" : t.format(FULL); }

    public static String shortTime(LocalDateTime t) { return t == null ? "—" : t.format(SHORT); }

    // ---------------------------------------------------------------------------- JSON

    /** Định dạng JSON thụt lề 2 khoảng trắng; null/rỗng -> "—"; JSON hỏng -> trả nguyên văn. */
    public static String pretty(String json) {
        if (json == null || json.isBlank()) return "—";
        try {
            Object v = new Parser(json).parseAll();
            StringBuilder sb = new StringBuilder();
            write(sb, v, 0);
            return sb.toString();
        } catch (RuntimeException e) {
            return json;
        }
    }

    /** Tóm tắt một dòng cho lịch sử: {"from":"ACTIVE","to":"LOCKED"} -> "from: ACTIVE • to: LOCKED". */
    public static String summary(String json, int maxLen) {
        if (json == null || json.isBlank()) return "";
        String s;
        try {
            Object v = new Parser(json).parseAll();
            if (v instanceof Map<?, ?> m) {
                List<String> parts = new ArrayList<>();
                for (Map.Entry<?, ?> e : m.entrySet()) parts.add(e.getKey() + ": " + flat(e.getValue()));
                s = String.join(" • ", parts);
            } else {
                s = flat(v);
            }
        } catch (RuntimeException e) {
            s = json;
        }
        return s.length() > maxLen ? s.substring(0, Math.max(0, maxLen - 1)) + "…" : s;
    }

    /** Các khóa cấp 1 của object JSON -> chuỗi giá trị (để hiển thị); JSON hỏng/không phải object -> map rỗng. */
    public static Map<String, String> fields(String json) {
        Map<String, String> out = new LinkedHashMap<>();
        if (json == null || json.isBlank()) return out;
        try {
            if (new Parser(json).parseAll() instanceof Map<?, ?> m) {
                for (Map.Entry<?, ?> e : m.entrySet()) out.put(String.valueOf(e.getKey()), flat(e.getValue()));
            }
        } catch (RuntimeException ignored) { /* trả map rỗng */ }
        return out;
    }

    private static String flat(Object v) {
        if (v == null) return "null";
        if (v instanceof List<?> l) {
            List<String> p = new ArrayList<>();
            for (Object o : l) p.add(flat(o));
            return String.join(", ", p);
        }
        if (v instanceof Map<?, ?> m) {
            List<String> p = new ArrayList<>();
            for (Map.Entry<?, ?> e : m.entrySet()) p.add(e.getKey() + "=" + flat(e.getValue()));
            return "{" + String.join(", ", p) + "}";
        }
        return String.valueOf(v);
    }

    private static void write(StringBuilder sb, Object v, int indent) {
        if (v == null) { sb.append("null"); return; }
        if (v instanceof Map<?, ?> m) {
            if (m.isEmpty()) { sb.append("{}"); return; }
            sb.append("{\n");
            int i = 0;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                pad(sb, indent + 1);
                quote(sb, String.valueOf(e.getKey()));
                sb.append(": ");
                write(sb, e.getValue(), indent + 1);
                if (++i < m.size()) sb.append(',');
                sb.append('\n');
            }
            pad(sb, indent);
            sb.append('}');
        } else if (v instanceof List<?> l) {
            if (l.isEmpty()) { sb.append("[]"); return; }
            sb.append("[\n");
            for (int i = 0; i < l.size(); i++) {
                pad(sb, indent + 1);
                write(sb, l.get(i), indent + 1);
                if (i < l.size() - 1) sb.append(',');
                sb.append('\n');
            }
            pad(sb, indent);
            sb.append(']');
        } else if (v instanceof String s) {
            quote(sb, s);
        } else {
            sb.append(v);   // số / boolean (giữ nguyên chữ số gốc)
        }
    }

    private static void pad(StringBuilder sb, int n) { for (int i = 0; i < n; i++) sb.append("  "); }

    private static void quote(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> { if (c < 0x20) sb.append(String.format("\\u%04x", (int) c)); else sb.append(c); }
            }
        }
        sb.append('"');
    }

    /** Parser JSON tối thiểu (đủ cho cột details do Audit ghi): object/array/string/số/boolean/null, giữ thứ tự khóa. */
    private static final class Parser {
        private final String s;
        private int i;

        Parser(String s) { this.s = s; }

        Object parseAll() {
            Object v = value();
            ws();
            if (i != s.length()) throw new IllegalArgumentException("thừa ký tự");
            return v;
        }

        private void ws() { while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++; }

        private Object value() {
            ws();
            if (i >= s.length()) throw new IllegalArgumentException("hết chuỗi");
            char c = s.charAt(i);
            if (c == '{') return object();
            if (c == '[') return array();
            if (c == '"') return string();
            if (s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
            if (s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
            if (s.startsWith("null", i)) { i += 4; return null; }
            return number();
        }

        private Map<String, Object> object() {
            Map<String, Object> m = new LinkedHashMap<>();
            i++;
            ws();
            if (peek() == '}') { i++; return m; }
            while (true) {
                ws();
                String k = string();
                ws();
                expect(':');
                m.put(k, value());
                ws();
                if (peek() == ',') { i++; continue; }
                expect('}');
                return m;
            }
        }

        private List<Object> array() {
            List<Object> l = new ArrayList<>();
            i++;
            ws();
            if (peek() == ']') { i++; return l; }
            while (true) {
                l.add(value());
                ws();
                if (peek() == ',') { i++; continue; }
                expect(']');
                return l;
            }
        }

        private String string() {
            if (peek() != '"') throw new IllegalArgumentException("cần chuỗi");
            i++;
            StringBuilder sb = new StringBuilder();
            while (i < s.length()) {
                char c = s.charAt(i++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (i >= s.length()) break;
                    char e = s.charAt(i++);
                    switch (e) {
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'u' -> {
                            sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                            i += 4;
                        }
                        default -> sb.append(e);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("chuỗi không đóng");
        }

        private Object number() {
            int st = i;
            while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
            if (st == i) throw new IllegalArgumentException("giá trị không hợp lệ");
            return new Raw(s.substring(st, i));
        }

        private char peek() { return i < s.length() ? s.charAt(i) : '\0'; }

        private void expect(char c) {
            if (peek() != c) throw new IllegalArgumentException("cần '" + c + "'");
            i++;
        }
    }

    /** Số giữ nguyên chữ số gốc (không đổi 500000 -> 5.0E5). */
    private record Raw(String text) {
        @Override public String toString() { return text; }
    }

    // ---------------------------------------------------------------------------- CSV

    /** CSV (UTF-8, có BOM do người gọi thêm nếu cần): cột theo bảng; chống CSV-injection bằng dấu nháy đơn đầu ô bắt đầu bằng = + - @. */
    public static String toCsv(List<AuditEntry> rows) {
        StringBuilder sb = new StringBuilder("event_time,actor,action,entity_type,entity_id,outcome,correlation_id,workstation,details\r\n");
        for (AuditEntry e : rows) {
            sb.append(csv(e.eventTime() == null ? "" : e.eventTime().format(FULL))).append(',')
                    .append(csv(e.actorUsername())).append(',')
                    .append(csv(e.action())).append(',')
                    .append(csv(e.entityType())).append(',')
                    .append(csv(e.entityId())).append(',')
                    .append(csv(e.outcome())).append(',')
                    .append(csv(e.correlationId())).append(',')
                    .append(csv(e.workstation())).append(',')
                    .append(csv(e.detailsJson())).append("\r\n");
        }
        return sb.toString();
    }

    static String csv(String v) {
        if (v == null) return "";
        String t = v;
        if (!t.isEmpty() && "=+-@".indexOf(t.charAt(0)) >= 0) t = "'" + t;
        if (t.contains(",") || t.contains("\"") || t.contains("\n") || t.contains("\r")) t = "\"" + t.replace("\"", "\"\"") + "\"";
        return t;
    }
}
