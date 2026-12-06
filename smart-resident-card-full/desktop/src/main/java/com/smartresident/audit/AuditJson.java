package com.smartresident.audit;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Dựng JSON tối giản cho audit_log.details (không dùng thư viện ngoài) + bộ lọc khóa nhạy cảm mặc định.
 * Khóa nhạy cảm bị LOẠI BỎ hoàn toàn (không thay bằng ***), kể cả trong map lồng nhau.
 */
public final class AuditJson {
    private AuditJson() {}

    private static final Set<String> SENSITIVE_EXACT = Set.of(
            "pin", "newpin", "oldpin", "currentpin", "pincode", "pinvalue",
            "password", "newpassword", "oldpassword", "currentpassword", "passwordhash", "passwd", "pwd",
            "puk", "newpuk", "oldpuk", "pukvalue",
            "privatekey", "nonce", "secret", "clientsecret", "apikey", "accesstoken", "token", "sessiontoken");

    /** Khóa (không phân biệt hoa thường, bỏ ký tự không phải chữ/số) có nhạy cảm không. */
    public static boolean isSensitiveKey(String key) {
        if (key == null) return false;
        StringBuilder sb = new StringBuilder(key.length());
        for (int i = 0; i < key.length(); i++) {
            char ch = key.charAt(i);
            if (Character.isLetterOrDigit(ch)) sb.append(Character.toLowerCase(ch));
        }
        String k = sb.toString().toLowerCase(Locale.ROOT);
        if (SENSITIVE_EXACT.contains(k)) return true;
        return k.endsWith("password") || k.endsWith("secret") || k.endsWith("privatekey")
                || k.endsWith("nonce") || k.endsWith("puk") || (k.endsWith("pin") && k.length() <= 10);
    }

    /** Bản sao đã lọc (không sửa map gốc). */
    public static Map<String, Object> sanitize(Map<String, ?> details) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (details == null) return out;
        for (Map.Entry<String, ?> e : details.entrySet()) {
            if (e.getKey() == null || isSensitiveKey(e.getKey())) continue;
            out.put(e.getKey(), sanitizeValue(e.getValue()));
        }
        return out;
    }

    private static Object sanitizeValue(Object v) {
        if (v instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                String k = String.valueOf(e.getKey());
                if (!isSensitiveKey(k)) out.put(k, sanitizeValue(e.getValue()));
            }
            return out;
        }
        if (v instanceof Collection<?> c) {
            List<Object> out = new ArrayList<>();
            for (Object o : c) out.add(sanitizeValue(o));
            return out;
        }
        if (v instanceof char[]) return "[redacted]";
        if (v instanceof byte[] b) return "[bytes:" + b.length + "]";
        return v;
    }

    /** details -> chuỗi JSON object đã lọc khóa nhạy cảm. */
    public static String toJson(Map<String, ?> details) {
        StringBuilder sb = new StringBuilder();
        write(sb, sanitize(details));
        return sb.toString();
    }

    /** Ghi một giá trị bất kỳ thành JSON (KHÔNG lọc). */
    public static void write(StringBuilder sb, Object v) {
        if (v == null) { sb.append("null"); return; }
        if (v instanceof CharSequence || v instanceof Character || v instanceof java.util.UUID || v instanceof Enum<?>) {
            quote(sb, v.toString()); return;
        }
        if (v instanceof Boolean) { sb.append(v); return; }
        if (v instanceof Number n) {
            if (v instanceof Double d && (d.isNaN() || d.isInfinite())) { sb.append("null"); return; }
            if (v instanceof Float f && (f.isNaN() || f.isInfinite())) { sb.append("null"); return; }
            sb.append(n); return;
        }
        if (v instanceof Map<?, ?> m) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                quote(sb, String.valueOf(e.getKey()));
                sb.append(':');
                write(sb, e.getValue());
            }
            sb.append('}');
            return;
        }
        if (v instanceof Collection<?> c) {
            sb.append('[');
            boolean first = true;
            for (Object o : c) { if (!first) sb.append(','); first = false; write(sb, o); }
            sb.append(']');
            return;
        }
        if (v.getClass().isArray()) {
            if (v instanceof byte[] b) { quote(sb, "[bytes:" + b.length + "]"); return; }
            if (v instanceof char[]) { quote(sb, "[redacted]"); return; }
            sb.append('[');
            int n = Array.getLength(v);
            for (int i = 0; i < n; i++) { if (i > 0) sb.append(','); write(sb, Array.get(v, i)); }
            sb.append(']');
            return;
        }
        quote(sb, v.toString());   // thời gian, BigDecimal... dạng chuỗi
    }

    static void quote(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (c < 0x20 || c == 0x7f || c == (char) 0x2028 || c == (char) 0x2029) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }
}
