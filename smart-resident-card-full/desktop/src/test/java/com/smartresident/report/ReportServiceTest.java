package com.smartresident.report;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.report.model.*;
import com.smartresident.report.service.ReportExport;
import com.smartresident.report.service.ReportService;
import com.smartresident.testsupport.PgTestSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static com.smartresident.testsupport.CardFixtures.count;
import static com.smartresident.testsupport.CardFixtures.exec;
import static com.smartresident.testsupport.CardFixtures.scalarString;
import static org.junit.jupiter.api.Assertions.*;

/** FR-25: phạm vi báo cáo theo vai trò, giới hạn khoảng thời gian, đối chiếu sổ cái, xuất CSV/HTML. */
@ExtendWith({PgTestSupport.class, PgTestSupport.ResetEach.class})
class ReportServiceTest {

    private final ReportService svc = new ReportService();

    private Set<ReportType> available(String user) {
        PgTestSupport.loginAs(user, user.equals("admin") ? "Admin@123" : "Demo@123");
        return svc.availableReports().stream().map(ReportInfo::type).collect(Collectors.toCollection(() -> EnumSet.noneOf(ReportType.class)));
    }

    static AppException fails(Runnable r, ErrorCode code) {
        AppException e = assertThrows(AppException.class, r::run);
        assertEquals(code, e.code(), e.getMessage());
        return e;
    }

    // ---------------------------------------------------------------- phạm vi theo role

    @Test
    void catalogScopeByRole() {
        assertEquals(EnumSet.of(ReportType.PARCELS, ReportType.SERVICE_REQUESTS), available("reception"));
        assertEquals(EnumSet.of(ReportType.RESIDENTS_CARDS, ReportType.FACILITY_BOOKINGS, ReportType.FACILITY_USAGE), available("security"));
        assertEquals(EnumSet.of(ReportType.WALLET_TRANSACTIONS, ReportType.WALLET_RECONCILIATION), available("finance"));
        assertEquals(EnumSet.of(ReportType.FACILITY_BOOKINGS, ReportType.FACILITY_USAGE, ReportType.SERVICE_REQUESTS), available("facility"));
        assertEquals(EnumSet.allOf(ReportType.class), available("manager"));
        assertEquals(EnumSet.allOf(ReportType.class), available("admin") );
    }

    @Test
    void outOfScopeReportIsDeniedAndAudited() {
        PgTestSupport.loginAs("reception", "Demo@123");
        long before = count("SELECT count(*) FROM audit_log WHERE action='REPORT_RUN' AND outcome='DENIED'");
        fails(() -> svc.run(ReportType.WALLET_TRANSACTIONS, null), ErrorCode.PERMISSION_DENIED);
        fails(() -> svc.run(ReportType.RESIDENTS_CARDS, null), ErrorCode.PERMISSION_DENIED);
        assertFalse(svc.canRun(ReportType.WALLET_RECONCILIATION));
        assertTrue(svc.canRun(ReportType.PARCELS));
        assertEquals(before + 2, count("SELECT count(*) FROM audit_log WHERE action='REPORT_RUN' AND outcome='DENIED'"));
        PgTestSupport.loginAs("finance", "Demo@123");
        fails(() -> svc.run(ReportType.PARCELS, null), ErrorCode.PERMISSION_DENIED);
        assertNotNull(svc.run(ReportType.WALLET_TRANSACTIONS, null));
    }

    // ---------------------------------------------------------------- khoảng thời gian

    @Test
    void rangeLimitAndValidation() {
        PgTestSupport.loginAdmin();
        LocalDate today = LocalDate.now();
        assertEquals(366, svc.maxRangeDays());
        assertNotNull(svc.run(ReportType.PARCELS, ReportFilter.range(today.minusDays(365), today)));   // đúng 366 ngày
        AppException e = fails(() -> svc.run(ReportType.PARCELS, ReportFilter.range(today.minusDays(366), today)), ErrorCode.VALIDATION_ERROR);
        assertTrue(e.getMessage().contains("thu hẹp"));
        fails(() -> svc.run(ReportType.WALLET_TRANSACTIONS, ReportFilter.range(today.minusDays(900), today)), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.run(ReportType.PARCELS, ReportFilter.range(today, today.minusDays(1))), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.run(ReportType.PARCELS, ReportFilter.none().withGroupBy("TYPE")), ErrorCode.VALIDATION_ERROR);
        // cấu hình đổi được
        exec("UPDATE app_setting SET setting_value = '30' WHERE setting_key = 'report.max_range_days'");
        fails(() -> svc.run(ReportType.PARCELS, ReportFilter.range(today.minusDays(30), today)), ErrorCode.VALIDATION_ERROR);
        assertNotNull(svc.run(ReportType.PARCELS, ReportFilter.range(today.minusDays(29), today)));
        // mặc định: 30 ngày gần nhất
        ReportResult r = svc.run(ReportType.PARCELS, null);
        assertEquals(today, r.filter().to());
        assertEquals(today.minusDays(29), r.filter().from());
        assertEquals("STATUS", r.filter().groupBy());
    }

    // ---------------------------------------------------------------- nội dung báo cáo

    @Test
    void walletReportMatchesLedgerAndReconciliation() {
        PgTestSupport.loginAs("finance", "Demo@123");
        ReportResult r = svc.run(ReportType.WALLET_TRANSACTIONS, ReportFilter.range(LocalDate.now().minusDays(60), LocalDate.now()));
        BigDecimal topup = new BigDecimal(scalarString("SELECT COALESCE(sum(ledger_delta),0) FROM wallet_transaction WHERE type='TOPUP' AND created_at >= CURRENT_DATE - 60"));
        BigDecimal pay = new BigDecimal(scalarString("SELECT COALESCE(-sum(ledger_delta),0) FROM wallet_transaction WHERE type='PAYMENT' AND created_at >= CURRENT_DATE - 60"));
        assertEquals(0, topup.compareTo((BigDecimal) r.summary().get("totalTopup")));
        assertEquals(0, pay.compareTo((BigDecimal) r.summary().get("totalPayment")));
        assertEquals(count("SELECT count(*) FROM wallet_transaction WHERE created_at >= CURRENT_DATE - 60"), r.summary().get("transactionCount"));
        assertEquals(count("SELECT count(*) FROM wallet_transaction WHERE created_at >= CURRENT_DATE - 60 AND status IN ('DECLINED','REJECTED')"), r.summary().get("declinedCount"));
        assertEquals(Boolean.TRUE, r.summary().get("reconciliationOk"));
        assertEquals(0L, r.summary().get("reconciliationMismatched"));
        assertEquals(count("SELECT count(*) FROM wallet_account"), r.summary().get("reconciliationWallets"));
        long rowCount = r.rows().stream().mapToLong(row -> (Long) row[1]).sum();
        assertEquals(r.summary().get("transactionCount"), rowCount, "tổng các nhóm = tổng giao dịch");
        assertNotNull(r.chart());
        assertEquals(r.chart().labels().size(), r.chart().values().size());
        assertNotNull(r.generatedAt());
        assertTrue(r.scopeNote().contains("sổ cái"));
        for (String g : List.of("DAY", "STATUS", "TYPE")) {
            ReportResult x = svc.run(ReportType.WALLET_TRANSACTIONS, ReportFilter.range(LocalDate.now().minusDays(60), LocalDate.now()).withGroupBy(g));
            assertEquals(rowCount, x.rows().stream().mapToLong(row -> (Long) row[1]).sum(), g);
        }

        // sổ cái bị lệch (số dư bị sửa tay) -> đối soát báo LỆCH
        exec("UPDATE wallet_account SET balance = balance + 1000 WHERE wallet_code = 'W-000101'");
        ReportResult bad = svc.run(ReportType.WALLET_TRANSACTIONS, null);
        assertEquals(Boolean.FALSE, bad.summary().get("reconciliationOk"));
        assertEquals(1L, bad.summary().get("reconciliationMismatched"));
        ReportResult rec = svc.run(ReportType.WALLET_RECONCILIATION, ReportFilter.none().withStatus("mismatch"));
        assertEquals(1, rec.rows().size());
        assertEquals("W-000101", rec.rows().get(0)[0]);
        assertEquals("LỆCH", rec.rows().get(0)[6]);
        assertEquals(0, new BigDecimal("1000").compareTo((BigDecimal) rec.rows().get(0)[4]));
    }

    @Test
    void otherReportsMatchSql() {
        PgTestSupport.loginAdmin();
        ReportFilter wide = ReportFilter.range(LocalDate.now().minusDays(60), LocalDate.now().plusDays(10));

        ReportResult cards = svc.run(ReportType.RESIDENTS_CARDS, null);
        assertNull(cards.filter().from(), "ảnh chụp hiện tại không theo khoảng ngày");
        assertEquals(count("SELECT count(*) FROM resident_card"), cards.summary().get("totalCards"));
        assertEquals(6, cards.rows().size());
        assertEquals(count("SELECT count(*) FROM resident_card WHERE status='BLOCKED'"),
                cards.rows().stream().filter(x -> x[0].equals("BLOCKED")).findFirst().orElseThrow()[1]);

        ReportResult parcels = svc.run(ReportType.PARCELS, wide);
        assertEquals(count("SELECT count(*) FROM parcel WHERE received_at >= CURRENT_DATE - 60 AND received_at < CURRENT_DATE + 11"), parcels.summary().get("total"));
        assertEquals(count("SELECT count(*) FROM parcel WHERE status='DELIVERED'"), parcels.summary().get("delivered"));
        assertEquals(parcels.summary().get("total"), parcels.rows().stream().mapToLong(row -> (Long) row[1]).sum());

        ReportResult sr = svc.run(ReportType.SERVICE_REQUESTS, wide.withGroupBy("category"));
        assertEquals(7L, sr.summary().get("total"));
        assertEquals(count("SELECT count(*) FROM service_request WHERE status NOT IN ('RESOLVED','CLOSED')"), sr.summary().get("open"));
        assertEquals("Loại", sr.columns().get(0));

        ReportResult bk = svc.run(ReportType.FACILITY_BOOKINGS, wide);
        assertEquals(count("SELECT count(*) FROM facility_booking WHERE start_at >= CURRENT_DATE - 60 AND start_at < CURRENT_DATE + 11"), bk.summary().get("totalBookings"));
        ReportResult bkDay = svc.run(ReportType.FACILITY_BOOKINGS, wide.withGroupBy("DAY"));
        assertEquals(bk.summary().get("totalBookings"), bkDay.rows().stream().mapToLong(row -> (Long) row[1]).sum());

        ReportResult us = svc.run(ReportType.FACILITY_USAGE, wide);
        assertEquals(count("SELECT count(*) FROM facility_usage WHERE check_in_at >= CURRENT_DATE - 60 AND check_in_at < CURRENT_DATE + 11"), us.summary().get("totalUsages"));

        ReportResult onlyCancelled = svc.run(ReportType.FACILITY_BOOKINGS, wide.withStatus("cancelled"));
        assertEquals(count("SELECT count(*) FROM facility_booking WHERE status='CANCELLED' AND start_at >= CURRENT_DATE - 60 AND start_at < CURRENT_DATE + 11"),
                onlyCancelled.summary().get("totalBookings"));
    }

    // ---------------------------------------------------------------- xuất

    private static ReportResult sample(String... cells) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("total", 3L);
        return new ReportResult(ReportType.PARCELS, "Bưu phẩm <test>", List.of("Cột A", "Cột, B"), List.<Object[]>of(cells, new Object[] {new BigDecimal("-1200.50"), 7L}),
                summary, new ChartSeries("c", "BAR", List.of("x<y"), List.of(BigDecimal.TEN)), LocalDateTime.of(2026, 12, 6, 9, 35, 0), "Phạm vi: <b>", ReportFilter.none());
    }

    @Test
    void csvEscaping() {
        assertEquals("", ReportExport.escapeCsv(null));
        assertEquals("abc", ReportExport.escapeCsv("abc"));
        assertEquals("\"a,b\"", ReportExport.escapeCsv("a,b"));
        assertEquals("\"say \"\"hi\"\"\"", ReportExport.escapeCsv("say \"hi\""));
        assertEquals("\"line1\nline2\"", ReportExport.escapeCsv("line1\nline2"));
        assertEquals("\" pad\"", ReportExport.escapeCsv(" pad"));
        assertEquals("'=SUM(A1)", ReportExport.escapeCsv("=SUM(A1)"));
        assertEquals("'@cmd", ReportExport.escapeCsv("@cmd"));
        assertEquals("-120.50", ReportExport.escapeCsv(new BigDecimal("-120.50")), "số âm không bị coi là công thức");
        assertEquals("Tiếng Việt có dấu", ReportExport.escapeCsv("Tiếng Việt có dấu"));
        assertEquals("2026-12-06 09:35:00", ReportExport.escapeCsv(LocalDateTime.of(2026, 12, 6, 9, 35)));
    }

    @Test
    void exportCsvIsUtf8WithBomAndAudited() throws Exception {
        PgTestSupport.loginAs("reception", "Demo@123");
        ReportResult r = sample("Hà Nội, \"VN\"", "=cmd|calc");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        svc.exportCsv(r, out);
        byte[] b = out.toByteArray();
        assertEquals((byte) 0xEF, b[0]);
        assertEquals((byte) 0xBB, b[1]);
        assertEquals((byte) 0xBF, b[2]);
        String text = new String(b, 3, b.length - 3, StandardCharsets.UTF_8);
        String[] lines = text.split("\r\n");
        assertEquals("Cột A,\"Cột, B\"", lines[0]);
        assertEquals("\"Hà Nội, \"\"VN\"\"\",'=cmd|calc", lines[1]);
        assertEquals("-1200.50,7", lines[2]);
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='REPORT_EXPORT' AND outcome='SUCCESS' AND details->>'format'='CSV'"));
    }

    @Test
    void exportHtmlEscapesAndWritesFile(@TempDir Path dir) throws Exception {
        PgTestSupport.loginAs("reception", "Demo@123");
        Path f = dir.resolve("sub").resolve("bao-cao.html");
        svc.exportHtml(sample("<script>alert(1)</script>", "x"), f);
        String html = Files.readString(f, StandardCharsets.UTF_8);
        assertTrue(html.startsWith("<!DOCTYPE html>"));
        assertTrue(html.contains("&lt;script&gt;alert(1)&lt;/script&gt;"));
        assertFalse(html.contains("<script>alert"));
        assertTrue(html.contains("Bưu phẩm &lt;test&gt;"));
        assertTrue(html.contains("@media print"));
        Path csv = dir.resolve("a.csv");
        svc.exportCsv(sample("a", "b"), csv);
        assertTrue(Files.size(csv) > 10);
        assertEquals(2, count("SELECT count(*) FROM audit_log WHERE action='REPORT_EXPORT' AND outcome='SUCCESS'"));
    }

    @Test
    void exportOutsideScopeIsDenied() {
        PgTestSupport.loginAs("finance", "Demo@123");
        ReportResult parcels = sample("a", "b");   // PARCELS: Finance không có PARCEL_VIEW
        fails(() -> svc.exportCsv(parcels, new ByteArrayOutputStream()), ErrorCode.PERMISSION_DENIED);
        fails(() -> svc.exportHtml(parcels, Path.of("x.html")), ErrorCode.PERMISSION_DENIED);
        assertEquals(2, count("SELECT count(*) FROM audit_log WHERE action='REPORT_EXPORT' AND outcome='DENIED'"));
        com.smartresident.security.Session.end();
        fails(() -> svc.availableReports(), ErrorCode.AUTH_REQUIRED);
    }
}
