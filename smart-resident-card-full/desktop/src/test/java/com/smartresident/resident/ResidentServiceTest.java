package com.smartresident.resident;

import com.smartresident.db.Page;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.resident.model.ResidentDetail;
import com.smartresident.resident.model.ResidentFilter;
import com.smartresident.resident.model.ResidentInput;
import com.smartresident.resident.model.ResidentLookup;
import com.smartresident.resident.model.ResidentRow;
import com.smartresident.resident.service.ResidentService;
import com.smartresident.security.Role;
import com.smartresident.security.Session;
import com.smartresident.testsupport.PgTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.List;
import java.util.UUID;

import static com.smartresident.testsupport.CardFixtures.count;
import static org.junit.jupiter.api.Assertions.*;

@ExtendWith({PgTestSupport.class, PgTestSupport.ResetEach.class})
class ResidentServiceTest {

    private final ResidentService svc = new ResidentService();

    @BeforeEach
    void login() { PgTestSupport.loginAs("manager", "Demo@123"); }

    private static ResidentInput in(String code, String name) {
        return new ResidentInput(code, name, null, null, "0912345678", "a@mail.com", null, null, "THANH_VIEN");
    }

    private UUID idOf(String code) {
        return svc.search(ResidentFilter.keyword(code), 1, 5).items().get(0).id();
    }

    @Test
    void searchByKeywordStatusAndPaging() {
        Page<ResidentRow> all = svc.search(ResidentFilter.none(), 1, 10);
        assertEquals(22, all.total());
        assertEquals(10, all.items().size());
        assertEquals("CD-0001", all.items().get(0).code());
        ResidentRow r = svc.search(ResidentFilter.keyword("CD-0001"), 1, 10).items().get(0);
        assertNotNull(r.apartmentCode());
        assertEquals("ACTIVE", r.cardStatus());
        assertTrue(svc.search(new ResidentFilter(r.apartmentCode(), null, null, null), 1, 10).items().stream().anyMatch(x -> x.code().equals("CD-0001")));
        assertTrue(svc.search(new ResidentFilter(null, "INACTIVE", null, null), 1, 50).items().stream().allMatch(x -> x.status().equals("INACTIVE")));
        assertEquals(0, svc.search(ResidentFilter.keyword("khong-ton-tai-xyz"), 1, 10).total());
        assertEquals(2, svc.search(ResidentFilter.none(), 3, 10).items().size());
    }

    @Test
    void filterByCardStatus() {
        Page<ResidentRow> active = svc.search(new ResidentFilter(null, null, null, null, "ACTIVE"), 1, 50);
        assertTrue(active.total() > 0);
        assertTrue(active.items().stream().allMatch(x -> "ACTIVE".equals(x.cardStatus())));
        Page<ResidentRow> none = svc.search(new ResidentFilter(null, null, null, null, ResidentFilter.NO_CARD), 1, 50);
        assertTrue(none.total() > 0);
        assertTrue(none.items().stream().allMatch(x -> x.cardStatus() == null));
        // lọc kết hợp với từ khóa; các nhóm thẻ + "chưa có thẻ" phủ đủ mọi cư dân
        assertEquals(0, svc.search(new ResidentFilter("CD-0001", null, null, null, ResidentFilter.NO_CARD), 1, 10).total());
        int sum = 0;
        for (String st : new String[]{"PREPARING", "PENDING", "ACTIVE", "BLOCKED", "REVOKED", "PERSONALIZATION_FAILED", ResidentFilter.NO_CARD})
            sum += svc.search(new ResidentFilter(null, null, null, null, st), 1, 50).total();
        assertEquals(svc.search(ResidentFilter.none(), 1, 10).total(), sum);
        assertThrows(AppException.class, () -> svc.search(new ResidentFilter(null, null, null, null, "HACK'; --"), 1, 10));
    }

    @Test
    void createGeneratesCodeAndAudits() {
        ResidentRow r = svc.create(in(null, "  Nguyễn Thị Lan "));
        assertEquals("CD-0023", r.code());
        assertEquals("Nguyễn Thị Lan", r.fullName());
        assertEquals("ACTIVE", r.status());
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='RESIDENT_CREATE' AND entity_id='CD-0023' AND actor_username='manager'"));
    }

    @Test
    void duplicateCodeRejected() {
        AppException e = assertThrows(AppException.class, () -> svc.create(in("CD-0001", "Người trùng mã")));
        assertEquals(ErrorCode.CONFLICT, e.code());
        assertTrue(e.getMessage().contains("CD-0001"));
    }

    @Test
    void validation() {
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class, () -> svc.create(in(null, "  "))).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class,
                () -> svc.create(new ResidentInput(null, "A", null, null, "abc", null, null, null, null))).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class,
                () -> svc.create(new ResidentInput(null, "A", null, null, null, "khong-phai-email", null, null, null))).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class,
                () -> svc.create(new ResidentInput(null, "A", null, null, null, null, null, UUID.randomUUID(), null))).code());
    }

    @Test
    void updateAndGetDetail() {
        UUID id = idOf("CD-0001");
        UUID apt = svc.row(id).apartmentId();
        ResidentRow u = svc.update(id, new ResidentInput(null, "Trần Minh Anh Updated", null, null, "0912345678", null, null, apt, null));
        assertEquals("Trần Minh Anh Updated", u.fullName());
        ResidentDetail d = svc.get(id);
        assertEquals("CD-0001", d.resident().code());
        assertNotNull(d.apartment());
        assertEquals("ACTIVE", d.currentCard().status());
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='RESIDENT_UPDATE' AND entity_id='CD-0001'"));
        // CD-0004 có thẻ REVOKED cũ + thẻ ACTIVE mới
        ResidentDetail d4 = svc.get(idOf("CD-0004"));
        assertEquals(2, d4.cards().size());
        assertEquals("ACTIVE", d4.currentCard().status());
    }

    @Test
    void changeStatusWithLiveCardNeedsConfirmation() {
        UUID id = idOf("CD-0001");   // có thẻ ACTIVE
        AppException e = assertThrows(AppException.class, () -> svc.changeStatus(id, "INACTIVE", "Chuyển đi", false));
        assertEquals(ErrorCode.INVALID_STATE, e.code());
        assertEquals("ACTIVE", svc.row(id).status());
        ResidentRow r = svc.changeStatus(id, "INACTIVE", "Chuyển đi", true);
        assertEquals("INACTIVE", r.status());
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='RESIDENT_STATUS_CHANGE' AND entity_id='CD-0001'"));
        // không thẻ sống: không cần xác nhận
        UUID noCard = svc.search(new ResidentFilter(null, "ACTIVE", null, null), 1, 50).items().stream()
                .filter(x -> x.cardStatus() == null).findFirst().orElseThrow().id();
        assertEquals("SUSPENDED", svc.changeStatus(noCard, "SUSPENDED", "Nợ phí", false).status());
        // lý do bắt buộc
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class, () -> svc.changeStatus(noCard, "INACTIVE", " ", false)).code());
    }

    @Test
    void lookupAndEligible() {
        List<ResidentLookup> l = svc.lookup("CD-000", 5);
        assertEquals(5, l.size());
        assertTrue(l.get(0).label().startsWith("CD-"));
        List<ResidentLookup> el = svc.eligibleForCard();
        assertFalse(el.isEmpty());
        assertTrue(el.stream().noneMatch(x -> x.code().equals("CD-0001")), "CD-0001 đã có thẻ ACTIVE");
        assertTrue(el.stream().noneMatch(x -> x.code().equals("CD-0003")), "CD-0003 có thẻ BLOCKED (còn sống)");
    }

    @Test
    void at16_receptionCannotCreateOrView() {
        PgTestSupport.loginAs("reception", "Demo@123");
        assertEquals(ErrorCode.PERMISSION_DENIED, assertThrows(AppException.class, () -> svc.create(in(null, "X Y"))).code());
        assertEquals(ErrorCode.PERMISSION_DENIED, assertThrows(AppException.class, () -> svc.search(null, 1, 10)).code());
        assertFalse(svc.lookup("CD", 3).isEmpty(), "RESIDENT_LOOKUP vẫn được phép");
        Session.end();
        assertEquals(ErrorCode.AUTH_REQUIRED, assertThrows(AppException.class, () -> svc.search(null, 1, 10)).code());
        Session.start(UUID.randomUUID(), "x", "X", Role.SECURITY, "ws");
        assertEquals(ErrorCode.PERMISSION_DENIED, assertThrows(AppException.class, () -> svc.update(UUID.randomUUID(), in(null, "A B"))).code());
    }
}
