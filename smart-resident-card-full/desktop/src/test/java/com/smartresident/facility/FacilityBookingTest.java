package com.smartresident.facility;

import com.smartresident.crypto.Operation;
import com.smartresident.db.Page;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.facility.model.BookingFilter;
import com.smartresident.facility.model.BookingInput;
import com.smartresident.facility.model.BookingRow;
import com.smartresident.facility.model.DayTime;
import com.smartresident.facility.model.Facility;
import com.smartresident.facility.model.FacilityInput;
import com.smartresident.facility.model.FacilityRow;
import com.smartresident.facility.model.SlotAvailability;
import com.smartresident.facility.model.SlotInput;
import com.smartresident.facility.service.BookingService;
import com.smartresident.facility.service.FacilityService;
import com.smartresident.testsupport.CardFixtures;
import com.smartresident.testsupport.CardFixtures.TestCard;
import com.smartresident.testsupport.PgTestSupport;
import com.smartresident.wallet.D2aTestKit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith({PgTestSupport.class, PgTestSupport.ResetEach.class})
class FacilityBookingTest {

    private final FacilityService facilities = new FacilityService();
    private final BookingService bookings = new BookingService();
    private final LocalDate tomorrow = LocalDate.now().plusDays(1);

    @BeforeEach
    void admin() { PgTestSupport.loginAdmin(); }

    private Facility newFacility(int capacity) {
        return facilities.create(new FacilityInput("T-" + System.nanoTime() % 100000000L, "Tiện ích thử", "Thể thao", "Tầng 1", capacity,
                LocalTime.of(0, 0), LocalTime.of(23, 59), BigDecimal.ZERO, "PER_USE", false, null, null));
    }

    private BookingInput input(TestCard c, Facility f, int h, int people) {
        return new BookingInput(c.residentId(), f.facilityId(), tomorrow.atTime(h, 0), tomorrow.atTime(h + 1, 0), people);
    }

    private AppException denied(Runnable r) { return assertThrows(AppException.class, r::run); }

    // ---- FR-14 ----

    @Test
    void facilityCrudValidationAndNoDelete() {
        FacilityInput ok = new FacilityInput("TI-99", "Phòng yoga", "Thể thao", "Tầng 5", 10, LocalTime.of(6, 0), LocalTime.of(22, 0),
                new BigDecimal("50000"), "PER_HOUR", true, "mô tả", null);
        Facility f = facilities.create(ok);
        assertEquals("ACTIVE", f.status());
        assertEquals("06:00–22:00", f.hours());
        assertEquals("50,000 ₫/h", f.feeText());
        assertEquals(ErrorCode.CONFLICT, denied(() -> facilities.create(ok)).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, denied(() -> facilities.create(new FacilityInput("X1", "a", "b", null, 0,
                LocalTime.of(6, 0), LocalTime.of(7, 0), null, null, false, null, null))).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, denied(() -> facilities.create(new FacilityInput("X2", "a", "b", null, 5,
                LocalTime.of(8, 0), LocalTime.of(8, 0), null, null, false, null, null))).code());
        Facility u = facilities.update(f.facilityId(), new FacilityInput("TI-99", "Phòng yoga mới", "Thể thao", "Tầng 5", 12,
                LocalTime.of(6, 0), LocalTime.of(22, 0), BigDecimal.ZERO, "PER_USE", true, null, null));
        assertEquals(12, u.capacity());
        assertEquals("Miễn phí", u.feeText());
        assertEquals("MAINTENANCE", facilities.setStatus(f.facilityId(), "MAINTENANCE").status());
        Page<FacilityRow> p = facilities.search("yoga", null, "MAINTENANCE", 1, 10);
        assertEquals(1, p.total());
        assertTrue(facilities.search(null, null, null, 1, 100).total() >= 7);
        assertEquals(ErrorCode.VALIDATION_ERROR, denied(() -> facilities.setStatus(f.facilityId(), "DELETED")).code());
        // khung giờ
        var slot = facilities.addSlot(f.facilityId(), new SlotInput(null, LocalTime.of(7, 0), LocalTime.of(8, 0), 3));
        assertEquals("07:00–08:00", slot.label());
        assertEquals(ErrorCode.CONFLICT, denied(() -> facilities.addSlot(f.facilityId(), new SlotInput(null, LocalTime.of(7, 0), LocalTime.of(9, 0), null))).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, denied(() -> facilities.addSlot(f.facilityId(), new SlotInput(null, LocalTime.of(5, 0), LocalTime.of(9, 0), null))).code());
        assertEquals("INACTIVE", facilities.setSlotStatus(slot.slotId(), "INACTIVE").status());
        assertEquals(1, facilities.slots(f.facilityId()).size());
        assertEquals(1, CardFixtures.count("SELECT count(*) FROM audit_log WHERE action='FACILITY_CREATED' AND entity_id='TI-99'"));
    }

    @Test
    void facilityManagePermission() {
        PgTestSupport.loginAs("facility", "Demo@123");   // FACILITY_VIEW nhưng không FACILITY_MANAGE
        assertEquals(ErrorCode.PERMISSION_DENIED, denied(() -> facilities.setStatus(UUID.randomUUID(), "ACTIVE")).code());
        assertNotNull(facilities.search(null, null, null, 1, 5));
        PgTestSupport.loginAs("reception", "Demo@123");
        assertEquals(ErrorCode.PERMISSION_DENIED, denied(() -> facilities.search(null, null, null, 1, 5)).code());
        assertEquals(ErrorCode.PERMISSION_DENIED, denied(() -> bookings.confirm(UUID.randomUUID())).code());
    }

    @Test
    void facilityOpen24HoursSlotsAndBookingUntilMidnight() {
        Facility f = facilities.create(new FacilityInput("H24", "Phòng gym 24/24", "Thể thao", null, 3,
                LocalTime.MIDNIGHT, DayTime.END, BigDecimal.ZERO, "PER_USE", false, null, null));
        assertEquals("00:00–24:00", f.hours());
        assertTrue(f.open24h());
        // đọc lại từ DB vẫn là 24:00 (không bị làm tròn về 23:59)
        Facility again = facilities.get(f.facilityId());
        assertEquals("00:00–24:00", again.hours());
        assertTrue(again.open24h());
        // khung giờ cuối ngày 23:00–24:00
        facilities.addSlot(f.facilityId(), new SlotInput(null, LocalTime.of(23, 0), DayTime.END, null));
        // hết ngày không nằm trong giờ mở cửa 22:00 của tiện ích khác
        Facility early = facilities.create(new FacilityInput("H22", "Phòng đọc", "Khác", null, 3, LocalTime.of(6, 0),
                LocalTime.of(22, 0), BigDecimal.ZERO, "PER_USE", false, null, null));
        assertEquals(ErrorCode.VALIDATION_ERROR, denied(() -> facilities.addSlot(early.facilityId(),
                new SlotInput(null, LocalTime.of(21, 0), DayTime.END, null))).code());
        // đặt lịch 23:00–24:00 (kết thúc 00:00 ngày hôm sau)
        TestCard a = CardFixtures.activeCard();
        BookingRow r = bookings.create(new BookingInput(a.residentId(), f.facilityId(), tomorrow.atTime(23, 0),
                tomorrow.plusDays(1).atStartOfDay(), 1));
        assertEquals("23:00–24:00", r.timeRange());
        List<SlotAvailability> av = bookings.availability(f.facilityId(), tomorrow);
        SlotAvailability last = av.get(av.size() - 1);
        assertEquals("23:00–24:00", last.label());
        assertEquals(1, last.booked());
        // kết thúc sau 00:00 nhưng không phải đúng 24:00 thì vẫn bị từ chối (cùng một ngày)
        assertEquals(ErrorCode.VALIDATION_ERROR, denied(() -> bookings.create(new BookingInput(a.residentId(), f.facilityId(),
                tomorrow.atTime(23, 0), tomorrow.plusDays(1).atTime(1, 0), 1))).code());
        // tiện ích đóng 22:00 không nhận đặt đến 24:00
        assertEquals(ErrorCode.INVALID_STATE, denied(() -> bookings.create(new BookingInput(a.residentId(), early.facilityId(),
                tomorrow.atTime(21, 0), tomorrow.plusDays(1).atStartOfDay(), 1))).code());
    }

    // ---- FR-15 ----

    @Test
    void createConfirmCancelFreesCapacity() {
        Facility f = newFacility(2);
        TestCard a = CardFixtures.activeCard(), b = CardFixtures.activeCard();
        BookingRow r1 = bookings.create(input(a, f, 10, 2));
        assertEquals("PENDING", r1.status());
        assertTrue(r1.code().startsWith("BK-"));
        assertEquals("10:00–11:00", r1.timeRange());
        assertEquals(ErrorCode.CONFLICT, denied(() -> bookings.create(input(b, f, 10, 1))).code());   // hết chỗ
        assertEquals("CONFIRMED", bookings.confirm(r1.bookingId()).status());
        assertEquals(ErrorCode.INVALID_STATE, denied(() -> bookings.confirm(r1.bookingId())).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, denied(() -> bookings.cancel(r1.bookingId(), " ")).code());
        assertEquals("CANCELLED", bookings.cancel(r1.bookingId(), "Cư dân đổi lịch").status());
        BookingRow r2 = bookings.create(input(b, f, 10, 2));   // chỗ đã được giải phóng
        assertEquals("PENDING", r2.status());
        assertEquals(1, CardFixtures.count("SELECT count(*) FROM audit_log WHERE action='BOOKING_CANCELLED' AND entity_id=?", r1.code()));
        assertEquals(1, bookings.search(new BookingFilter(tomorrow, f.facilityId(), "PENDING", null, null), 1, 10).total());
        var d = bookings.detail(r1.bookingId());
        assertEquals("Cư dân đổi lịch", d.cancelReason());
        assertEquals(a.cardNumber(), d.cardNumber());
    }

    @Test
    void defaultStatusFollowsSetting() {
        Facility f = newFacility(5);
        D2aTestKit.setting("booking.default_status", "CONFIRMED");
        assertEquals("CONFIRMED", bookings.create(input(CardFixtures.activeCard(), f, 9, 1)).status());
    }

    @Test
    void blockedOrRevokedCardOrInactiveResidentRejected() {
        Facility f = newFacility(5);
        TestCard blocked = CardFixtures.createCard("BLOCKED", "ACTIVE");
        TestCard revoked = CardFixtures.createCard("REVOKED", "REVOKED");
        assertEquals(ErrorCode.CARD_BLOCKED, denied(() -> bookings.create(input(blocked, f, 9, 1))).code());
        assertEquals(ErrorCode.CARD_REVOKED, denied(() -> bookings.create(input(revoked, f, 9, 1))).code());
        TestCard inactive = CardFixtures.activeCard();
        CardFixtures.exec("UPDATE resident SET status='SUSPENDED' WHERE resident_id=?", inactive.residentId());
        assertEquals(ErrorCode.INVALID_STATE, denied(() -> bookings.create(input(inactive, f, 9, 1))).code());
        assertEquals(0, CardFixtures.count("SELECT count(*) FROM facility_booking WHERE facility_id=?", f.facilityId()));
        assertTrue(CardFixtures.count("SELECT count(*) FROM audit_log WHERE action='BOOKING_REJECTED' AND outcome='DENIED'") >= 2);
    }

    @Test
    void facilityStatusHoursAndOverlap() {
        Facility f = newFacility(5);
        TestCard a = CardFixtures.activeCard();
        bookings.create(input(a, f, 9, 1));
        assertEquals(ErrorCode.CONFLICT, denied(() -> bookings.create(input(a, f, 9, 1))).code());   // trùng lịch cùng cư dân
        facilities.setStatus(f.facilityId(), "MAINTENANCE");
        assertEquals(ErrorCode.INVALID_STATE, denied(() -> bookings.create(input(CardFixtures.activeCard(), f, 12, 1))).code());
        Facility g = facilities.create(new FacilityInput("T-H" + System.nanoTime() % 1000000, "Giờ hẹp", "Thể thao", null, 5,
                LocalTime.of(8, 0), LocalTime.of(10, 0), null, null, false, null, null));
        assertEquals(ErrorCode.INVALID_STATE, denied(() -> bookings.create(input(CardFixtures.activeCard(), g, 7, 1))).code());   // 7–8 ngoài giờ 8–10
    }

    @Test
    void availabilityShowsRemaining() {
        Facility f = facilities.create(new FacilityInput("T-AV", "Sân thử", "Thể thao", null, 4, LocalTime.of(8, 0), LocalTime.of(11, 0),
                null, null, false, null, null));
        bookings.create(new BookingInput(CardFixtures.activeCard().residentId(), f.facilityId(), tomorrow.atTime(9, 0), tomorrow.atTime(10, 0), 3));
        List<SlotAvailability> av = bookings.availability(f.facilityId(), tomorrow);
        assertEquals(3, av.size());   // sinh khung 1 giờ vì chưa cấu hình
        SlotAvailability nine = av.get(1);
        assertEquals("09:00–10:00", nine.label());
        assertEquals(1, nine.remaining());
        assertEquals(4, av.get(0).remaining());
        facilities.setStatus(f.facilityId(), "INACTIVE");
        assertFalse(bookings.availability(f.facilityId(), tomorrow).get(0).bookable());
    }

    @Test
    void requiresPinNeedsMatchingCardAuth() {
        Facility f = newFacility(5);
        D2aTestKit.setting("booking.requires_pin", "true");
        assertTrue(bookings.requiresCardAuth());
        TestCard a = CardFixtures.activeCard(), other = CardFixtures.activeCard();
        assertEquals(ErrorCode.VALIDATION_ERROR, denied(() -> bookings.create(input(a, f, 9, 1))).code());
        var wrong = D2aTestKit.authenticate(other, Operation.CARD_AUTH);
        assertEquals(ErrorCode.CARD_MISMATCH, denied(() -> bookings.create(input(a, f, 9, 1), wrong)).code());
        var good = D2aTestKit.authenticate(a, Operation.CARD_AUTH);
        assertEquals("PENDING", bookings.create(input(a, f, 9, 1), good).status());
    }

    /** AT-11: nhiều luồng đặt đồng thời vượt sức chứa -> tổng số người được nhận không vượt capacity. */
    @Test
    void at11_concurrentBookingsNeverExceedCapacity() throws Exception {
        Facility f = newFacility(5);
        int threads = 6;
        List<TestCard> cards = new ArrayList<>();
        for (int i = 0; i < threads; i++) cards.add(CardFixtures.activeCard());
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads), go = new CountDownLatch(1);
        AtomicInteger ok = new AtomicInteger(), rejected = new AtomicInteger();
        List<Future<?>> fs = new ArrayList<>();
        for (TestCard c : cards) {
            fs.add(pool.submit(() -> {
                ready.countDown();
                try {
                    go.await();
                    bookings.create(input(c, f, 15, 2));
                    ok.incrementAndGet();
                } catch (AppException e) {
                    if (e.code() == ErrorCode.CONFLICT) rejected.incrementAndGet(); else throw e;
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
                return null;
            }));
        }
        ready.await();
        go.countDown();
        for (Future<?> x : fs) x.get();
        pool.shutdown();
        assertEquals(2, ok.get(), "capacity 5, mỗi booking 2 người -> tối đa 2 booking");
        assertEquals(threads - 2, rejected.get());
        assertEquals(4, CardFixtures.count("SELECT COALESCE(sum(people_count),0) FROM facility_booking WHERE facility_id=? AND status IN ('PENDING','CONFIRMED')", f.facilityId()));
    }
}
