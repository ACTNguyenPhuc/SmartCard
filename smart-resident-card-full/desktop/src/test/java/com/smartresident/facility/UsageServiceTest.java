package com.smartresident.facility;

import com.smartresident.cardauth.CardAuthResult;
import com.smartresident.crypto.Operation;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.facility.model.CheckInDeniedException;
import com.smartresident.facility.model.Facility;
import com.smartresident.facility.model.FacilityInput;
import com.smartresident.facility.model.UsageFilter;
import com.smartresident.facility.model.UsageRow;
import com.smartresident.facility.service.FacilityService;
import com.smartresident.facility.service.UsageService;
import com.smartresident.testsupport.CardFixtures;
import com.smartresident.testsupport.CardFixtures.TestCard;
import com.smartresident.testsupport.PgTestSupport;
import com.smartresident.wallet.D2aTestKit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith({PgTestSupport.class, PgTestSupport.ResetEach.class})
class UsageServiceTest {

    private final FacilityService facilities = new FacilityService();
    private final UsageService usage = new UsageService();

    @BeforeEach
    void staff() { PgTestSupport.loginAs("facility", "Demo@123"); }

    private Facility open24h(boolean walkIn) {
        PgTestSupport.loginAdmin();
        Facility f = facilities.create(new FacilityInput("T-U" + System.nanoTime() % 100000000L, "Phòng thử", "Thể thao", null, 10,
                LocalTime.of(0, 0), LocalTime.of(23, 59), null, null, walkIn, null, null));
        PgTestSupport.loginAs("facility", "Demo@123");
        return f;
    }

    /** Khung giờ đóng cửa tại thời điểm hiện tại. */
    private Facility closedNow() {
        int h = LocalTime.now().getHour() >= 12 ? 1 : 20;
        PgTestSupport.loginAdmin();
        Facility f = facilities.create(new FacilityInput("T-C" + System.nanoTime() % 100000000L, "Phòng đóng cửa", "Thể thao", null, 10,
                LocalTime.of(h, 0), LocalTime.of(h + 1, 0), null, null, true, null, null));
        PgTestSupport.loginAs("facility", "Demo@123");
        return f;
    }

    private CardAuthResult auth(TestCard c) { return D2aTestKit.authenticate(c, Operation.FACILITY_CHECKIN); }

    @Test
    void validCheckInWithBookingThenCheckOutCompletesBooking() {
        Facility f = open24h(false);
        TestCard c = CardFixtures.activeCard();
        LocalDateTime now = LocalDateTime.now();
        UUID booking = D2aTestKit.insertBooking(c.residentId(), f.facilityId(), now.minusMinutes(5), now.plusMinutes(55), "CONFIRMED");
        UsageRow row = usage.checkIn(auth(c), booking, f.facilityId());
        assertTrue(row.open());
        assertFalse(row.override());
        assertEquals(c.cardNumber(), row.cardNumber());
        assertNotNull(CardFixtures.scalarString("SELECT signature_id FROM facility_usage WHERE usage_id=?", row.usageId()));
        assertEquals(1, usage.currentUsage(f.facilityId()).size());
        // check-in lần hai (đã mở) bị từ chối
        assertEquals(ErrorCode.CONFLICT, assertThrows(AppException.class, () -> usage.checkIn(auth(c), booking, f.facilityId())).code());
        UsageRow out = usage.checkOut(row.usageId());
        assertFalse(out.open());
        assertEquals("COMPLETED", CardFixtures.scalarString("SELECT status FROM facility_booking WHERE booking_id=?", booking));
        assertEquals(ErrorCode.INVALID_STATE, assertThrows(AppException.class, () -> usage.checkOut(row.usageId())).code());
        assertEquals(1, usage.history(new UsageFilter(f.facilityId(), null, null, null, false, false), 1, 10).total());
        assertEquals(1, CardFixtures.count("SELECT count(*) FROM audit_log WHERE action='FACILITY_CHECKIN'"));
    }

    @Test
    void autoMatchesConfirmedBookingWhenNoneGiven() {
        Facility f = open24h(false);
        TestCard c = CardFixtures.activeCard();
        LocalDateTime now = LocalDateTime.now();
        UUID booking = D2aTestKit.insertBooking(c.residentId(), f.facilityId(), now.plusMinutes(10), now.plusMinutes(70), "CONFIRMED");
        UsageRow row = usage.checkIn(auth(c), null, f.facilityId());   // trong dung sai 15 phút
        assertEquals(booking, row.bookingId());
    }

    @Test
    void noBookingAndNoWalkInDeniedOverridable_walkInAllowedPasses() {
        Facility strict = open24h(false);
        Facility walk = open24h(true);
        TestCard c = CardFixtures.activeCard();
        CheckInDeniedException e = assertThrows(CheckInDeniedException.class, () -> usage.checkIn(auth(c), null, strict.facilityId()));
        assertTrue(e.overridable());
        assertEquals(0, CardFixtures.count("SELECT count(*) FROM facility_usage WHERE facility_id=?", strict.facilityId()));
        UsageRow w = usage.checkIn(auth(c), null, walk.facilityId());
        assertNull(w.bookingId());
        assertTrue(CardFixtures.count("SELECT count(*) FROM audit_log WHERE action='FACILITY_CHECKIN_DENIED' AND outcome='DENIED'") >= 1);
    }

    @Test
    void outsideHoursDeniedThenOverrideNeedsPermissionAndReason() {
        Facility f = closedNow();
        TestCard c = CardFixtures.activeCard();
        CardAuthResult a = auth(c);
        assertThrows(CheckInDeniedException.class, () -> usage.checkIn(a, null, f.facilityId()));
        // nhân viên không có FACILITY_OVERRIDE
        assertEquals(ErrorCode.PERMISSION_DENIED, assertThrows(AppException.class, () -> usage.checkIn(a, null, f.facilityId(), "Khách VIP")).code());
        PgTestSupport.loginAs("manager", "Demo@123");
        // không có lý do -> vẫn từ chối
        assertThrows(CheckInDeniedException.class, () -> usage.checkIn(a, null, f.facilityId(), "  "));
        UsageRow row = usage.checkIn(a, null, f.facilityId(), "Khách VIP, được ban quản lý duyệt");
        assertTrue(row.override());
        assertEquals("Khách VIP, được ban quản lý duyệt", row.overrideReason());
        assertEquals(1, CardFixtures.count("SELECT count(*) FROM audit_log WHERE action='FACILITY_OVERRIDE' AND outcome='SUCCESS'"));
    }

    @Test
    void authCanBeUsedOnlyOnceAndCardStatusRechecked() {
        Facility f = open24h(true);
        Facility g = open24h(true);
        TestCard c = CardFixtures.activeCard();
        CardAuthResult a = auth(c);
        usage.checkIn(a, null, f.facilityId());
        // cùng xác thực dùng lại ở tiện ích khác: bằng chứng đã tiêu thụ
        assertEquals(ErrorCode.INVALID_STATE, assertThrows(AppException.class, () -> usage.checkIn(a, null, g.facilityId())).code());
        TestCard d = CardFixtures.activeCard();
        CardAuthResult b = auth(d);
        CardFixtures.exec("UPDATE resident_card SET status='BLOCKED' WHERE card_id=?", d.cardId());
        assertEquals(ErrorCode.CARD_BLOCKED, assertThrows(AppException.class, () -> usage.checkIn(b, null, g.facilityId())).code());
    }

    @Test
    void maintenanceFacilityCannotBeOverridden() {
        Facility f = open24h(true);
        PgTestSupport.loginAdmin();
        facilities.setStatus(f.facilityId(), "MAINTENANCE");
        TestCard c = CardFixtures.activeCard();
        assertEquals(ErrorCode.INVALID_STATE, assertThrows(AppException.class, () -> usage.checkIn(auth(c), null, f.facilityId(), "thử")).code());
    }
}
