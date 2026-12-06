package com.smartresident.report.service;

import com.smartresident.report.model.ChartSeries;
import com.smartresident.report.model.ReportResult;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/**
 * Dựng nội dung xuất báo cáo (thuần, không quyền/IO — {@link ReportService} kiểm quyền, audit và ghi tệp).
 *
 * <p><b>CSV</b>: UTF-8 có BOM (Excel đọc đúng tiếng Việt), dấu phẩy, xuống dòng CRLF, trường chứa dấu phẩy/nháy kép/xuống dòng/
 * khoảng trắng đầu-cuối được bọc nháy kép và nhân đôi nháy; chuỗi bắt đầu bằng {@code = + - @ TAB CR} (không phải số) được thêm
 * dấu nháy đơn phía trước để chống CSV/formula injection. Số xuất dạng thô (không phân tách hàng nghìn) để máy đọc được.
 *
 * <p><b>HTML</b>: trang độc lập, có CSS in (A4); người dùng mở bằng trình duyệt rồi "In -> Lưu thành PDF". Chưa có thư viện PDF
 * trong dự án nên không xuất PDF trực tiếp.
 */
public final class ReportExport {
    private ReportExport() {}

    public static final String BOM = "\uFEFF";
    private static final DateTimeFormatter DT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter DT_VN = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss");

    // ------------------------------------------------------------------ CSV

    /** Toàn bộ CSV (đã gồm BOM ở đầu): hàng tiêu đề cột trước, rồi dữ liệu, khối "Tổng hợp" và chú thích (tên báo cáo, thời điểm sinh, phạm vi) ở cuối. */
    public static String csv(ReportResult r) {
        StringBuilder sb = new StringBuilder(BOM);
        row(sb, r.columns().stream().map(c -> (Object) c).toList());
        for (Object[] line : r.rows()) row(sb, java.util.Arrays.asList(line));
        if (!r.summary().isEmpty()) {
            row(sb, List.of(""));
            row(sb, List.of("Tổng hợp"));
            for (Map.Entry<String, Object> e : r.summary().entrySet()) row(sb, List.of(e.getKey(), e.getValue() == null ? "" : e.getValue()));
        }
        row(sb, List.of(""));
        row(sb, List.of(r.title()));
        row(sb, List.of("Sinh lúc", format(r.generatedAt())));
        if (r.scopeNote() != null && !r.scopeNote().isBlank()) row(sb, List.of(r.scopeNote()));
        return sb.toString();
    }

    public static byte[] csvBytes(ReportResult r) { return csv(r).getBytes(StandardCharsets.UTF_8); }

    private static void row(StringBuilder sb, List<?> cells) {
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(escapeCsv(cells.get(i)));
        }
        sb.append("\r\n");
    }

    /** Một ô CSV đã escape. null -> rỗng. */
    public static String escapeCsv(Object v) {
        if (v == null) return "";
        String s = format(v);
        boolean numeric = v instanceof Number;
        if (!numeric && !s.isEmpty()) {
            char c = s.charAt(0);
            if (c == '=' || c == '+' || c == '-' || c == '@' || c == '\t' || c == '\r') s = "'" + s;
        }
        boolean quote = s.indexOf(',') >= 0 || s.indexOf('"') >= 0 || s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0
                || (!s.isEmpty() && (Character.isWhitespace(s.charAt(0)) || Character.isWhitespace(s.charAt(s.length() - 1))));
        if (quote) s = "\"" + s.replace("\"", "\"\"") + "\"";
        return s;
    }

    /** Định dạng giá trị ô (máy đọc được): BigDecimal toPlainString, thời gian yyyy-MM-dd HH:mm:ss. */
    public static String format(Object v) {
        if (v == null) return "";
        if (v instanceof BigDecimal b) return b.toPlainString();
        if (v instanceof LocalDateTime t) return t.format(DT);
        if (v instanceof LocalDate d) return d.toString();
        return String.valueOf(v);
    }

    // ------------------------------------------------------------------ HTML

    /** Trang HTML in được (UTF-8). Mọi văn bản được escape HTML. */
    public static String html(ReportResult r) {
        StringBuilder sb = new StringBuilder(4096);
        sb.append("<!DOCTYPE html>\n<html lang=\"vi\"><head><meta charset=\"UTF-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
                .append("<title>").append(esc(r.title())).append("</title><style>")
                .append("body{font-family:'Segoe UI',Arial,sans-serif;color:#0F172A;margin:24px}")
                .append("h1{font-size:20px;margin:0 0 4px}h2{font-size:16px;margin:24px 0 8px}")
                .append(".meta{color:#64748B;font-size:12px;margin-bottom:16px}")
                .append("table{border-collapse:collapse;width:100%;font-size:12px}")
                .append("th,td{border:1px solid #E2E8F0;padding:6px 8px;text-align:left}")
                .append("th{background:#F1F5F9;font-weight:700}td.num{text-align:right}")
                .append("tr:nth-child(even) td{background:#F8FAFC}")
                .append(".sum td:first-child{width:40%;color:#475569}")
                .append("@media print{body{margin:12mm}@page{size:A4;margin:12mm}}")
                .append("</style></head><body>");
        sb.append("<h1>").append(esc(r.title())).append("</h1>");
        sb.append("<div class=\"meta\">Sinh lúc ").append(esc(r.generatedAt() == null ? "" : r.generatedAt().format(DT_VN)));
        if (r.scopeNote() != null && !r.scopeNote().isBlank()) sb.append(" &bull; ").append(esc(r.scopeNote()));
        sb.append("</div>");
        if (!r.summary().isEmpty()) {
            sb.append("<h2>Tổng hợp</h2><table class=\"sum\"><tbody>");
            for (Map.Entry<String, Object> e : r.summary().entrySet()) {
                sb.append("<tr><td>").append(esc(e.getKey())).append("</td><td class=\"num\">").append(esc(format(e.getValue()))).append("</td></tr>");
            }
            sb.append("</tbody></table>");
        }
        if (r.chart() != null && !r.chart().labels().isEmpty()) chart(sb, r.chart());
        sb.append("<h2>Chi tiết</h2><table><thead><tr>");
        for (String c : r.columns()) sb.append("<th>").append(esc(c)).append("</th>");
        sb.append("</tr></thead><tbody>");
        for (Object[] line : r.rows()) {
            sb.append("<tr>");
            for (Object cell : line) {
                sb.append(cell instanceof Number ? "<td class=\"num\">" : "<td>").append(esc(format(cell))).append("</td>");
            }
            sb.append("</tr>");
        }
        if (r.rows().isEmpty()) sb.append("<tr><td colspan=\"").append(Math.max(1, r.columns().size())).append("\">Không có dữ liệu.</td></tr>");
        sb.append("</tbody></table></body></html>\n");
        return sb.toString();
    }

    private static void chart(StringBuilder sb, ChartSeries ch) {
        int n = ch.labels().size();
        double max = ch.values().stream().mapToDouble(BigDecimal::doubleValue).max().orElse(1);
        if (max <= 0) max = 1;
        int w = 40 + n * 56, h = 180;
        sb.append("<h2>").append(esc(ch.name() == null ? "Biểu đồ" : ch.name())).append("</h2>");
        sb.append("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"").append(w).append("\" height=\"").append(h + 30).append("\" role=\"img\">");
        for (int i = 0; i < n; i++) {
            double v = Math.max(0, ch.values().get(i).doubleValue());
            int bh = (int) Math.round(v / max * (h - 24));
            int x = 20 + i * 56;
            sb.append("<rect x=\"").append(x).append("\" y=\"").append(h - bh).append("\" width=\"36\" height=\"").append(bh)
                    .append("\" fill=\"#2563EB\"/>");
            sb.append("<text x=\"").append(x + 18).append("\" y=\"").append(h - bh - 4)
                    .append("\" font-size=\"10\" text-anchor=\"middle\">").append(esc(ch.values().get(i).stripTrailingZeros().toPlainString())).append("</text>");
            sb.append("<text x=\"").append(x + 18).append("\" y=\"").append(h + 14)
                    .append("\" font-size=\"10\" text-anchor=\"middle\">").append(esc(ch.labels().get(i))).append("</text>");
        }
        sb.append("</svg>");
    }

    /** Escape HTML tối thiểu (& < > " '). */
    static String esc(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> b.append("&amp;");
                case '<' -> b.append("&lt;");
                case '>' -> b.append("&gt;");
                case '"' -> b.append("&quot;");
                case '\'' -> b.append("&#39;");
                default -> b.append(c);
            }
        }
        return b.toString();
    }
}
