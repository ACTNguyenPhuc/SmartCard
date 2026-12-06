package com.smartresident.report;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.report.model.DashboardKpis;
import com.smartresident.report.model.DashboardSection;
import com.smartresident.report.model.RecentTransaction;
import com.smartresident.report.model.UpcomingBooking;
import com.smartresident.report.service.DashboardService;
import com.smartresident.security.Session;
import com.smartresident.testsupport.PgTestSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.List;
import java.util.Set;

import static com.smartresident.testsupport.CardFixtures.count;
import static org.junit.jupiter.api.Assertions.*;

/** Dashboard FR-25: KPI khớp seed (so sánh với SQL trực tiếp) và phạm vi theo vai trò. */
@ExtendWith({PgTestSupport.class, PgTestSupport.ResetEach.class})
class DashboardServiceTest {

    private final DashboardService svc = new DashboardService();

    @Test
    void adminKpisMatchDirectSql() {
        PgTestSupport.loginAdmin();
        DashboardKpis k = svc.kpis();
        assertEquals(count("SELECT count(*) FROM resident WHERE status='ACTIVE'"), k.residentsActive());
        assertEquals(count("SELECT count(*) FROM resident_card WHERE status='ACTIVE'"), k.cardsActive());
        assertEquals(count("SELECT count(*) FROM resident_card WHERE status='BLOCKED'"), k.cardsBlocked());
        assertEquals(count("SELECT count(*) FROM facility_booking WHERE start_at::date = CURRENT_DATE AND status <> 'CANCELLED'"), k.bookingsToday());
        assertEquals(count("SELECT count(*) FROM wallet_transaction WHERE created_at::date = CURRENT_DATE"), k.transactionsToday());
        assertEquals(count("SELECT count(*) FROM parcel WHERE status='RECEIVED'"), k.parcelsPending());
        assertEquals(k.cardsActive() + " / " + k.cardsBlocked(), k.cardsText());
        assertNotNull(k.queriedAt());
        assertTrue(k.cardsActive() > 0 && k.parcelsPending() > 0 && k.bookingsToday() > 0);
    }

    @Test
    void kpisAreHiddenByRole() {
        PgTestSupport.loginAs("reception", "Demo@123");
        DashboardKpis k = svc.kpis();
        assertNotNull(k.residentsActive());
        assertNotNull(k.parcelsPending());
        assertNull(k.cardsActive());
        assertNull(k.cardsText());
        assertNull(k.bookingsToday());
        assertNull(k.transactionsToday());
        assertNull(svc.recentTransactions(5), "Reception không thấy giao dịch ví");
        assertNull(svc.upcomingBookings(5));
        assertEquals(Set.of(DashboardSection.RESIDENTS, DashboardSection.PARCELS), svc.visibleSections());

        PgTestSupport.loginAs("finance", "Demo@123");
        k = svc.kpis();
        assertNotNull(k.transactionsToday());
        assertNull(k.parcelsPending());
        assertNull(k.cardsBlocked());
        assertNotNull(svc.recentTransactions(5));

        PgTestSupport.loginAs("security", "Demo@123");
        k = svc.kpis();
        assertNotNull(k.cardsActive());
        assertNotNull(k.bookingsToday());
        assertNull(k.transactionsToday());
        assertNotNull(svc.upcomingBookings(3));

        PgTestSupport.loginAs("manager", "Demo@123");
        k = svc.kpis();
        assertNotNull(k.parcelsPending());
        assertNull(k.transactionsToday(), "Manager không có WALLET_VIEW");
    }

    @Test
    void upcomingBookingsAndRecentTransactions() {
        PgTestSupport.loginAdmin();
        List<UpcomingBooking> up = svc.upcomingBookings(4);
        assertEquals(4, up.size());
        for (int i = 1; i < up.size(); i++) assertFalse(up.get(i).startAt().isBefore(up.get(i - 1).startAt()), "sắp theo giờ bắt đầu");
        assertTrue(up.stream().allMatch(b -> b.status().equals("PENDING") || b.status().equals("CONFIRMED")));
        assertTrue(up.get(0).timeLabel().contains("–"));

        List<RecentTransaction> tx = svc.recentTransactions(6);
        assertEquals(6, tx.size());
        for (int i = 1; i < tx.size(); i++) assertFalse(tx.get(i).createdAt().isAfter(tx.get(i - 1).createdAt()), "mới nhất trước");
        RecentTransaction topup = svc.recentTransactions(50).stream().filter(t -> t.txCode().equals("TX-20931")).findFirst().orElseThrow();
        assertEquals("TOPUP", topup.type());
        assertEquals(0, new java.math.BigDecimal("500000").compareTo(topup.signedAmount()));
        RecentTransaction pay = svc.recentTransactions(50).stream().filter(t -> t.txCode().equals("TX-20932")).findFirst().orElseThrow();
        assertEquals(0, new java.math.BigDecimal("-120000").compareTo(pay.signedAmount()));
    }

    @Test
    void queriesAreFast() {
        PgTestSupport.loginAdmin();
        svc.kpis();   // khởi động kết nối
        long t0 = System.nanoTime();
        svc.kpis();
        svc.upcomingBookings(5);
        svc.recentTransactions(5);
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 2000, "NFR-01 < 2 s");
    }

    @Test
    void requiresLogin() {
        Session.end();
        AppException e = assertThrows(AppException.class, svc::kpis);
        assertEquals(ErrorCode.AUTH_REQUIRED, e.code());
    }
}
