package com.smartresident.report.service;

import com.smartresident.admin.ConfigService;
import com.smartresident.audit.Audit;
import com.smartresident.db.Db;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.report.model.*;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.security.Session;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Báo cáo (FR-25). Cần REPORT_VIEW; từng báo cáo cần thêm quyền nghiệp vụ của {@link ReportType#domainPermission()} hoặc
 * REPORT_ALL (Admin, Manager xem tất cả; Reception: bưu phẩm + yêu cầu dịch vụ; Security: thẻ + tiện ích; Finance: ví, giao dịch,
 * đối soát (FINANCE_REPORT); Facility: tiện ích + yêu cầu dịch vụ). Báo cáo ngoài phạm vi -> PERMISSION_DENIED (có audit DENIED).
 *
 * <p>Mọi số liệu truy vấn trực tiếp từ DB tại thời điểm gọi (không cache). Báo cáo ví tính từ cột sổ cái bất biến
 * {@code wallet_transaction.ledger_delta} (không dùng {@code wallet_account.balance}) và kèm kết quả đối soát
 * {@code v_wallet_reconciliation}. Khoảng ngày vượt {@code report.max_range_days} (mặc định 366) -> VALIDATION_ERROR.
 *
 * <p>Xuất: {@link #exportCsv} (UTF-8 BOM), {@link #exportHtml} (trang in được; "In -> Lưu thành PDF" từ trình duyệt vì dự án chưa có
 * thư viện PDF). Mỗi lần xuất ghi audit REPORT_EXPORT (không chứa dữ liệu báo cáo).
 */
public class ReportService {

    public static final int DEFAULT_MAX_RANGE_DAYS = 366;
    private static final DateTimeFormatter D = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    // ================================================================== danh mục

    /** Có được xem loại báo cáo này không (REPORT_VIEW và REPORT_ALL hoặc quyền nghiệp vụ tương ứng). Không ném lỗi. */
    public boolean canRun(ReportType type) {
        return type != null && allowed(Session.current(), type);
    }

    private static boolean allowed(Session s, ReportType t) {
        return s != null && s.has(Permission.REPORT_VIEW) && (s.has(Permission.REPORT_ALL) || s.has(t.domainPermission()));
    }

    /** Danh mục báo cáo mà người dùng hiện tại được phép xem. */
    public List<ReportInfo> availableReports() {
        Session s = Guard.require(Permission.REPORT_VIEW);
        List<ReportInfo> out = new ArrayList<>();
        for (ReportType t : ReportType.values()) if (allowed(s, t)) out.add(ReportInfo.of(t));
        return out;
    }

    /** Khoảng ngày tối đa của một báo cáo (app_setting report.max_range_days). */
    public int maxRangeDays() {
        Guard.require(Permission.REPORT_VIEW);
        return Db.tx(ReportService::maxDays);
    }

    // ================================================================== chạy báo cáo

    /**
     * Chạy báo cáo. {@code f} null = mặc định (30 ngày gần nhất, groupBy mặc định). {@link ReportResult#filter()} chứa
     * tham số đã áp dụng thực tế.
     */
    public ReportResult run(ReportType type, ReportFilter f) {
        Session s = Guard.require(Permission.REPORT_VIEW);
        if (type == null) throw invalid("Chưa chọn loại báo cáo.");
        if (!allowed(s, type)) {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("report", type.name());
            Audit.log("REPORT_RUN", "REPORT", type.name(), Audit.DENIED, d);
            throw new AppException(ErrorCode.PERMISSION_DENIED, "Vai trò của bạn không được xem báo cáo \"" + type.title() + "\".");
        }
        ReportFilter in = f == null ? ReportFilter.none() : f;
        return Db.tx(c -> {
            ReportFilter flt = normalize(c, type, in);
            Timestamp from = flt.from() == null ? null : Timestamp.valueOf(flt.from().atStartOfDay());
            Timestamp to = flt.to() == null ? null : Timestamp.valueOf(flt.to().plusDays(1).atStartOfDay());
            Body b = switch (type) {
                case RESIDENTS_CARDS -> residentsCards(c);
                case FACILITY_BOOKINGS -> facilityBookings(c, flt, from, to);
                case FACILITY_USAGE -> facilityUsage(c, flt, from, to);
                case WALLET_TRANSACTIONS -> walletTransactions(c, flt, from, to);
                case WALLET_RECONCILIATION -> walletReconciliation(c, flt);
                case PARCELS -> parcels(c, flt, from, to);
                case SERVICE_REQUESTS -> serviceRequests(c, flt, from, to);
            };
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("report", type.name());
            d.put("rows", b.rows.size());
            Audit.log(c, "REPORT_RUN", "REPORT", type.name(), Audit.SUCCESS, d);
            return new ReportResult(type, type.title(), b.columns, b.rows, b.summary, b.chart, LocalDateTime.now(),
                    scopeNote(s, type, flt), flt);
        });
    }

    private static final class Body {
        List<String> columns;
        final List<Object[]> rows = new ArrayList<>();
        final Map<String, Object> summary = new LinkedHashMap<>();
        ChartSeries chart;
    }

    private ReportFilter normalize(Connection c, ReportType type, ReportFilter f) throws SQLException {
        String g = f.groupBy() == null || f.groupBy().isBlank() ? type.defaultGroupBy() : f.groupBy().trim().toUpperCase(Locale.ROOT);
        if (!type.groupByOptions().contains(g)) {
            throw invalid("Cách nhóm \"" + f.groupBy() + "\" không áp dụng cho báo cáo này (hỗ trợ: " + String.join(", ", type.groupByOptions()) + ").");
        }
        String st = f.status() == null || f.status().isBlank() ? null : f.status().trim().toUpperCase(Locale.ROOT);
        LocalDate from = f.from(), to = f.to();
        if (type.rangeBased()) {
            if (to == null) to = LocalDate.now();
            if (from == null) from = to.minusDays(29);
            if (from.isAfter(to)) throw invalid("Ngày bắt đầu phải trước hoặc bằng ngày kết thúc.");
            long days = ChronoUnit.DAYS.between(from, to) + 1;
            int max = maxDays(c);
            if (days > max) {
                throw invalid("Khoảng thời gian " + days + " ngày vượt giới hạn " + max + " ngày. Vui lòng thu hẹp khoảng thời gian.");
            }
        } else {
            from = null;
            to = null;
        }
        return new ReportFilter(from, to, g, st);
    }

    private static int maxDays(Connection c) throws SQLException {
        int v = ConfigService.readInt(c, "report.max_range_days", DEFAULT_MAX_RANGE_DAYS);
        return Math.max(1, Math.min(v, 3660));
    }

    private static String scopeNote(Session s, ReportType t, ReportFilter f) {
        StringBuilder sb = new StringBuilder("Phạm vi: ");
        sb.append(s.has(Permission.REPORT_ALL) ? "toàn bộ báo cáo (" + s.role().label() + ")" : "vai trò " + s.role().label());
        if (f.from() != null) sb.append(" • Từ ").append(f.from().format(D)).append(" đến ").append(f.to().format(D));
        sb.append(" • Dữ liệu truy vấn trực tiếp từ cơ sở dữ liệu");
        if (t == ReportType.WALLET_TRANSACTIONS || t == ReportType.WALLET_RECONCILIATION) sb.append(", đối chiếu sổ cái (không dùng cache)");
        return sb.toString();
    }

    // ================================================================== từng báo cáo

    private record Group(String key, String order) {}

    /** Biểu thức nhóm lấy từ whitelist (không bao giờ từ input người dùng). */
    private static Group group(String g, String dayCol, String entityExpr, String statusCol) {
        return switch (g) {
            case "DAY" -> new Group("to_char(" + dayCol + ", 'YYYY-MM-DD')", "1");
            case "STATUS" -> new Group(statusCol, "array_position(ARRAY['NEW','ASSIGNED','IN_PROGRESS','RESOLVED','CLOSED',"
                    + "'RECEIVED','DELIVERED','NEEDS_REVIEW','RETURNED'], " + statusCol + "::text), 1");
            default -> new Group(entityExpr, "1");
        };
    }

    private Body residentsCards(Connection c) throws SQLException {
        Body b = new Body();
        b.columns = List.of("Trạng thái thẻ", "Số thẻ", "Tỉ lệ (%)");
        List<String> order = List.of("PREPARING", "PENDING", "ACTIVE", "BLOCKED", "REVOKED", "PERSONALIZATION_FAILED");
        Map<String, Long> cnt = new LinkedHashMap<>();
        for (String o : order) cnt.put(o, 0L);
        long total = 0;
        try (PreparedStatement ps = c.prepareStatement("SELECT status, count(*) FROM resident_card GROUP BY status");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) { cnt.put(rs.getString(1), rs.getLong(2)); total += rs.getLong(2); }
        }
        List<String> labels = new ArrayList<>();
        List<BigDecimal> values = new ArrayList<>();
        for (Map.Entry<String, Long> e : cnt.entrySet()) {
            BigDecimal pct = total == 0 ? BigDecimal.ZERO
                    : BigDecimal.valueOf(e.getValue() * 100.0 / total).setScale(1, java.math.RoundingMode.HALF_UP);
            b.rows.add(new Object[] {e.getKey(), e.getValue(), pct});
            labels.add(e.getKey());
            values.add(BigDecimal.valueOf(e.getValue()));
        }
        b.summary.put("totalCards", total);
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT count(*) FILTER (WHERE r.status = 'ACTIVE'), count(*) FILTER (WHERE r.status = 'INACTIVE'), "
                        + "count(*) FILTER (WHERE r.status = 'SUSPENDED'), "
                        + "count(*) FILTER (WHERE r.status = 'ACTIVE' AND NOT EXISTS (SELECT 1 FROM resident_card k "
                        + "WHERE k.resident_id = r.resident_id AND k.status = 'ACTIVE')) FROM resident r");
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            b.summary.put("residentsActive", rs.getLong(1));
            b.summary.put("residentsInactive", rs.getLong(2));
            b.summary.put("residentsSuspended", rs.getLong(3));
            b.summary.put("activeResidentsWithoutActiveCard", rs.getLong(4));
        }
        b.chart = new ChartSeries("Thẻ theo trạng thái", "BAR", labels, values);
        return b;
    }

    private Body facilityBookings(Connection c, ReportFilter f, Timestamp from, Timestamp to) throws SQLException {
        Group g = group(f.groupBy(), "b.start_at", "f.name", "b.status");
        Body b = new Body();
        b.columns = List.of("DAY".equals(f.groupBy()) ? "Ngày" : "Tiện ích", "Tổng booking", "CONFIRMED", "PENDING", "COMPLETED",
                "CANCELLED", "NO_SHOW", "Số người");
        String sel = "count(*), count(*) FILTER (WHERE b.status='CONFIRMED'), count(*) FILTER (WHERE b.status='PENDING'), "
                + "count(*) FILTER (WHERE b.status='COMPLETED'), count(*) FILTER (WHERE b.status='CANCELLED'), "
                + "count(*) FILTER (WHERE b.status='NO_SHOW'), COALESCE(sum(b.people_count), 0)";
        String fromWhere = "FROM facility_booking b JOIN facility f ON f.facility_id = b.facility_id WHERE b.start_at >= ? AND b.start_at < ?"
                + (f.status() != null ? " AND b.status = ?" : "");
        List<Object> args = new ArrayList<>(List.of(from, to));
        if (f.status() != null) args.add(f.status());
        List<String> labels = new ArrayList<>();
        List<BigDecimal> values = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT " + g.key() + ", " + sel + " " + fromWhere + " GROUP BY " + g.key() + " ORDER BY " + g.order())) {
            bind(ps, args);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    b.rows.add(new Object[] {rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5), rs.getLong(6), rs.getLong(7), rs.getLong(8)});
                    labels.add(rs.getString(1));
                    values.add(BigDecimal.valueOf(rs.getLong(2)));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT " + sel + " " + fromWhere)) {
            bind(ps, args);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                b.summary.put("totalBookings", rs.getLong(1));
                b.summary.put("confirmed", rs.getLong(2));
                b.summary.put("pending", rs.getLong(3));
                b.summary.put("completed", rs.getLong(4));
                b.summary.put("cancelled", rs.getLong(5));
                b.summary.put("noShow", rs.getLong(6));
                b.summary.put("totalPeople", rs.getLong(7));
            }
        }
        b.chart = new ChartSeries("Booking", "BAR", labels, values);
        return b;
    }

    private Body facilityUsage(Connection c, ReportFilter f, Timestamp from, Timestamp to) throws SQLException {
        Group g = group(f.groupBy(), "u.check_in_at", "f.name", "'ALL'");
        Body b = new Body();
        b.columns = List.of("DAY".equals(f.groupBy()) ? "Ngày" : "Tiện ích", "Số lượt", "Walk-in", "Override", "Đang sử dụng", "Thời lượng TB (phút)");
        String sel = "count(*), count(*) FILTER (WHERE u.booking_id IS NULL), count(*) FILTER (WHERE u.is_override), "
                + "count(*) FILTER (WHERE u.check_out_at IS NULL), "
                + "round((avg(EXTRACT(EPOCH FROM (u.check_out_at - u.check_in_at)) / 60.0) FILTER (WHERE u.check_out_at IS NOT NULL))::numeric, 1)";
        String fromWhere = "FROM facility_usage u JOIN facility f ON f.facility_id = u.facility_id WHERE u.check_in_at >= ? AND u.check_in_at < ?";
        List<Object> args = List.of(from, to);
        List<String> labels = new ArrayList<>();
        List<BigDecimal> values = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT " + g.key() + ", " + sel + " " + fromWhere + " GROUP BY " + g.key() + " ORDER BY " + g.order())) {
            bind(ps, args);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    b.rows.add(new Object[] {rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5), rs.getBigDecimal(6)});
                    labels.add(rs.getString(1));
                    values.add(BigDecimal.valueOf(rs.getLong(2)));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT " + sel + " " + fromWhere)) {
            bind(ps, args);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                b.summary.put("totalUsages", rs.getLong(1));
                b.summary.put("walkIn", rs.getLong(2));
                b.summary.put("overrides", rs.getLong(3));
                b.summary.put("stillOpen", rs.getLong(4));
                b.summary.put("avgMinutes", rs.getBigDecimal(5));
            }
        }
        b.chart = new ChartSeries("Lượt sử dụng", "BAR", labels, values);
        return b;
    }

    private Body walletTransactions(Connection c, ReportFilter f, Timestamp from, Timestamp to) throws SQLException {
        Group g = group(f.groupBy(), "t.created_at", "t.type", "t.status");
        Body b = new Body();
        b.columns = List.of(switch (f.groupBy()) { case "DAY" -> "Ngày"; case "STATUS" -> "Trạng thái"; default -> "Loại"; },
                "Số GD", "Ghi có (₫)", "Ghi nợ (₫)", "Bị từ chối/không ghi sổ");
        String sel = "count(*), COALESCE(sum(t.ledger_delta) FILTER (WHERE t.ledger_delta > 0), 0), "
                + "COALESCE(-sum(t.ledger_delta) FILTER (WHERE t.ledger_delta < 0), 0), "
                + "count(*) FILTER (WHERE t.status IN ('DECLINED','REJECTED'))";
        String fromWhere = "FROM wallet_transaction t WHERE t.created_at >= ? AND t.created_at < ?"
                + (f.status() != null ? " AND t.status = ?" : "");
        List<Object> args = new ArrayList<>(List.of(from, to));
        if (f.status() != null) args.add(f.status());
        try (PreparedStatement ps = c.prepareStatement("SELECT " + g.key() + ", " + sel + " " + fromWhere + " GROUP BY " + g.key() + " ORDER BY " + g.order())) {
            bind(ps, args);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) b.rows.add(new Object[] {rs.getString(1), rs.getLong(2), rs.getBigDecimal(3), rs.getBigDecimal(4), rs.getLong(5)});
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COALESCE(sum(t.ledger_delta) FILTER (WHERE t.type = 'TOPUP'), 0), "
                        + "COALESCE(-sum(t.ledger_delta) FILTER (WHERE t.type = 'PAYMENT'), 0), "
                        + "COALESCE(sum(abs(t.ledger_delta)) FILTER (WHERE t.type = 'REVERSAL'), 0), "
                        + "count(*), count(*) FILTER (WHERE t.status IN ('DECLINED','REJECTED')), COALESCE(sum(t.ledger_delta), 0) " + fromWhere)) {
            bind(ps, args);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                b.summary.put("totalTopup", rs.getBigDecimal(1));
                b.summary.put("totalPayment", rs.getBigDecimal(2));
                b.summary.put("totalReversal", rs.getBigDecimal(3));
                b.summary.put("transactionCount", rs.getLong(4));
                b.summary.put("declinedCount", rs.getLong(5));
                b.summary.put("ledgerNet", rs.getBigDecimal(6));
            }
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT count(*), count(*) FILTER (WHERE diff <> 0), COALESCE(sum(abs(diff)), 0) FROM v_wallet_reconciliation");
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            b.summary.put("reconciliationWallets", rs.getLong(1));
            b.summary.put("reconciliationMismatched", rs.getLong(2));
            b.summary.put("reconciliationTotalAbsDiff", rs.getBigDecimal(3));
            b.summary.put("reconciliationOk", rs.getLong(2) == 0);
        }
        List<String> labels = new ArrayList<>();
        List<BigDecimal> values = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT to_char(t.created_at, 'YYYY-MM-DD'), count(*) " + fromWhere
                + " GROUP BY 1 ORDER BY 1")) {
            bind(ps, args);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) { labels.add(rs.getString(1)); values.add(BigDecimal.valueOf(rs.getLong(2))); }
            }
        }
        b.chart = new ChartSeries("Giao dịch theo ngày", "BAR", labels, values);
        return b;
    }

    private Body walletReconciliation(Connection c, ReportFilter f) throws SQLException {
        Body b = new Body();
        b.columns = List.of("Mã ví", "Cư dân", "Số dư ví (₫)", "Tổng sổ cái (₫)", "Chênh lệch (₫)", "Trạng thái ví", "Kết quả");
        boolean onlyBad = "MISMATCH".equals(f.status());
        BigDecimal bal = BigDecimal.ZERO, led = BigDecimal.ZERO, diff = BigDecimal.ZERO;
        long bad = 0;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT v.wallet_code, r.full_name, v.balance, v.ledger_sum, v.diff, v.status FROM v_wallet_reconciliation v "
                        + "JOIN resident r ON r.resident_id = v.resident_id" + (onlyBad ? " WHERE v.diff <> 0" : "") + " ORDER BY v.wallet_code");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                BigDecimal d = rs.getBigDecimal(5);
                boolean ok = d.signum() == 0;
                if (!ok) bad++;
                bal = bal.add(rs.getBigDecimal(3));
                led = led.add(rs.getBigDecimal(4));
                diff = diff.add(d);
                b.rows.add(new Object[] {rs.getString(1), rs.getString(2), rs.getBigDecimal(3), rs.getBigDecimal(4), d, rs.getString(6), ok ? "KHỚP" : "LỆCH"});
            }
        }
        b.summary.put("wallets", (long) b.rows.size());
        b.summary.put("mismatched", bad);
        b.summary.put("totalBalance", bal);
        b.summary.put("totalLedger", led);
        b.summary.put("totalDiff", diff);
        b.summary.put("reconciliationOk", bad == 0);
        return b;
    }

    private Body parcels(Connection c, ReportFilter f, Timestamp from, Timestamp to) throws SQLException {
        Group g = group(f.groupBy(), "p.received_at", "COALESCE(p.courier, '(không rõ)')", "p.status");
        Body b = new Body();
        b.columns = List.of(switch (f.groupBy()) { case "DAY" -> "Ngày nhận"; case "COURIER" -> "Đơn vị giao"; default -> "Trạng thái"; },
                "Số lượng", "Đã bàn giao", "Đang chờ", "Giữ TB (giờ)", "Giữ lâu nhất (giờ)");
        String base = "FROM (SELECT p.*, CASE WHEN p.status = 'RETURNED' THEN NULL "
                + "ELSE EXTRACT(EPOCH FROM (COALESCE(p.delivered_at, now()) - p.received_at)) / 3600.0 END AS hold_h "
                + "FROM parcel p WHERE p.received_at >= ? AND p.received_at < ?" + (f.status() != null ? " AND p.status = ?" : "") + ") p";
        List<Object> args = new ArrayList<>(List.of(from, to));
        if (f.status() != null) args.add(f.status());
        List<String> labels = new ArrayList<>();
        List<BigDecimal> values = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + g.key() + ", count(*), count(*) FILTER (WHERE p.status = 'DELIVERED'), "
                        + "count(*) FILTER (WHERE p.status IN ('RECEIVED','NEEDS_REVIEW')), round(avg(p.hold_h)::numeric, 1), "
                        + "round(max(p.hold_h)::numeric, 1) " + base + " GROUP BY " + g.key() + " ORDER BY " + g.order())) {
            bind(ps, args);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    b.rows.add(new Object[] {rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getBigDecimal(5), rs.getBigDecimal(6)});
                    labels.add(rs.getString(1));
                    values.add(BigDecimal.valueOf(rs.getLong(2)));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT count(*), count(*) FILTER (WHERE p.status = 'DELIVERED'), count(*) FILTER (WHERE p.status = 'RECEIVED'), "
                        + "count(*) FILTER (WHERE p.status = 'NEEDS_REVIEW'), count(*) FILTER (WHERE p.status = 'RETURNED'), "
                        + "round((avg(p.hold_h) FILTER (WHERE p.status = 'DELIVERED'))::numeric, 1), "
                        + "count(*) FILTER (WHERE p.status = 'RECEIVED' AND p.hold_h > 72) " + base)) {
            bind(ps, args);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                b.summary.put("total", rs.getLong(1));
                b.summary.put("delivered", rs.getLong(2));
                b.summary.put("received", rs.getLong(3));
                b.summary.put("needsReview", rs.getLong(4));
                b.summary.put("returned", rs.getLong(5));
                b.summary.put("avgHoldHoursDelivered", rs.getBigDecimal(6));
                b.summary.put("waitingOver72h", rs.getLong(7));
            }
        }
        b.chart = new ChartSeries("Bưu phẩm", "BAR", labels, values);
        return b;
    }

    private Body serviceRequests(Connection c, ReportFilter f, Timestamp from, Timestamp to) throws SQLException {
        String entity = "CATEGORY".equals(f.groupBy()) ? "q.category" : "q.priority";
        Group g = group(f.groupBy(), "q.created_at", entity, "q.status");
        Body b = new Body();
        b.columns = List.of(switch (f.groupBy()) { case "DAY" -> "Ngày tạo"; case "CATEGORY" -> "Loại"; case "PRIORITY" -> "Ưu tiên"; default -> "Trạng thái"; },
                "Số lượng", "Đã xử lý (RESOLVED/CLOSED)", "Đang mở", "Xử lý TB (giờ)", "Xử lý lâu nhất (giờ)");
        String base = "FROM (SELECT q.*, EXTRACT(EPOCH FROM (COALESCE(q.resolved_at, q.closed_at) - q.created_at)) / 3600.0 AS res_h "
                + "FROM service_request q WHERE q.created_at >= ? AND q.created_at < ?" + (f.status() != null ? " AND q.status = ?" : "") + ") q";
        List<Object> args = new ArrayList<>(List.of(from, to));
        if (f.status() != null) args.add(f.status());
        List<String> labels = new ArrayList<>();
        List<BigDecimal> values = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + g.key() + ", count(*), count(*) FILTER (WHERE q.status IN ('RESOLVED','CLOSED')), "
                        + "count(*) FILTER (WHERE q.status NOT IN ('RESOLVED','CLOSED')), round(avg(q.res_h)::numeric, 1), "
                        + "round(max(q.res_h)::numeric, 1) " + base + " GROUP BY " + g.key() + " ORDER BY " + g.order())) {
            bind(ps, args);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    b.rows.add(new Object[] {rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getBigDecimal(5), rs.getBigDecimal(6)});
                    labels.add(rs.getString(1));
                    values.add(BigDecimal.valueOf(rs.getLong(2)));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT count(*), count(*) FILTER (WHERE q.status IN ('RESOLVED','CLOSED')), "
                        + "count(*) FILTER (WHERE q.status NOT IN ('RESOLVED','CLOSED')), "
                        + "count(*) FILTER (WHERE q.status NOT IN ('RESOLVED','CLOSED') AND q.priority = 'URGENT'), "
                        + "round(avg(q.res_h)::numeric, 1) " + base)) {
            bind(ps, args);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                b.summary.put("total", rs.getLong(1));
                b.summary.put("resolvedOrClosed", rs.getLong(2));
                b.summary.put("open", rs.getLong(3));
                b.summary.put("urgentOpen", rs.getLong(4));
                b.summary.put("avgResolveHours", rs.getBigDecimal(5));
            }
        }
        b.chart = new ChartSeries("Yêu cầu dịch vụ", "BAR", labels, values);
        return b;
    }

    // ================================================================== xuất

    /** Ghi CSV (UTF-8 có BOM) ra stream; không đóng stream. Cần REPORT_VIEW + đúng phạm vi báo cáo; ghi audit REPORT_EXPORT. */
    public void exportCsv(ReportResult r, OutputStream out) {
        byte[] data = prepareExport(r, "CSV", () -> ReportExport.csvBytes(r));
        if (out == null) throw invalid("Thiếu luồng ghi.");
        try {
            out.write(data);
            out.flush();
        } catch (IOException e) {
            throw new AppException(ErrorCode.INTERNAL_ERROR, "Không ghi được dữ liệu xuất báo cáo.", e);
        }
    }

    /** Ghi CSV ra tệp (tạo thư mục cha nếu cần, ghi đè). */
    public void exportCsv(ReportResult r, Path file) {
        byte[] data = prepareExport(r, "CSV", () -> ReportExport.csvBytes(r));
        write(file, data);
    }

    /**
     * Ghi trang HTML in được ra tệp. Chưa có thư viện PDF: mở tệp bằng trình duyệt rồi chọn In -> Lưu thành PDF
     * (CSS in A4 đã kèm theo).
     */
    public void exportHtml(ReportResult r, Path file) {
        byte[] data = prepareExport(r, "HTML", () -> ReportExport.html(r).getBytes(StandardCharsets.UTF_8));
        write(file, data);
    }

    private byte[] prepareExport(ReportResult r, String format, Supplier<byte[]> build) {
        Session s = Guard.require(Permission.REPORT_VIEW);
        if (r == null) throw invalid("Chưa có báo cáo để xuất.");
        if (!allowed(s, r.type())) {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("report", r.type().name());
            d.put("format", format);
            Audit.log("REPORT_EXPORT", "REPORT", r.type().name(), Audit.DENIED, d);
            throw new AppException(ErrorCode.PERMISSION_DENIED, "Vai trò của bạn không được xuất báo cáo \"" + r.type().title() + "\".");
        }
        byte[] data = build.get();
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("report", r.type().name());
        d.put("format", format);
        d.put("rows", r.rows().size());
        Audit.logCritical("REPORT_EXPORT", "REPORT", r.type().name(), Audit.SUCCESS, d);
        return data;
    }

    private static void write(Path file, byte[] data) {
        if (file == null) throw invalid("Thiếu đường dẫn tệp xuất.");
        try {
            Path parent = file.toAbsolutePath().getParent();
            if (parent != null) Files.createDirectories(parent);
            Files.write(file, data);
        } catch (IOException e) {
            throw new AppException(ErrorCode.INTERNAL_ERROR, "Không ghi được tệp xuất báo cáo. Hãy kiểm tra thư mục đích và quyền ghi.", e);
        }
    }

    // ================================================================== nội bộ

    private static void bind(PreparedStatement ps, List<Object> args) throws SQLException {
        for (int i = 0; i < args.size(); i++) ps.setObject(i + 1, args.get(i));
    }

    private static AppException invalid(String msg) { return new AppException(ErrorCode.VALIDATION_ERROR, msg); }
}
