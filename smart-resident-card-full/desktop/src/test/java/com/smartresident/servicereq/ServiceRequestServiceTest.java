package com.smartresident.servicereq;

import com.smartresident.db.Page;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Session;
import com.smartresident.servicereq.model.*;
import com.smartresident.servicereq.service.ServiceRequestService;
import com.smartresident.testsupport.PgTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.List;
import java.util.UUID;

import static com.smartresident.testsupport.CardFixtures.count;
import static com.smartresident.testsupport.CardFixtures.exec;
import static com.smartresident.testsupport.CardFixtures.scalarString;
import static org.junit.jupiter.api.Assertions.*;

/** FR-23: máy trạng thái, lịch sử bất biến, phân quyền (AT-16). */
@ExtendWith({PgTestSupport.class, PgTestSupport.ResetEach.class})
class ServiceRequestServiceTest {

    private final ServiceRequestService svc = new ServiceRequestService();

    @BeforeEach
    void login() { PgTestSupport.loginAs("reception", "Demo@123"); }

    static AppException fails(Runnable r, ErrorCode code) {
        AppException e = assertThrows(AppException.class, r::run);
        assertEquals(code, e.code(), e.getMessage());
        return e;
    }

    private static UUID resident(String code) {
        return UUID.fromString(scalarString("SELECT resident_id FROM resident WHERE resident_code = ?", code));
    }

    private static UUID user(String name) {
        return UUID.fromString(scalarString("SELECT user_id FROM app_user WHERE username = ?", name));
    }

    private RequestRow newRequest() {
        return svc.create(new RequestInput(resident("CD-0001"), null, "repair", "Hỏng vòi nước", "Vòi bếp rò", null));
    }

    @Test
    void createSetsCodeStatusDefaultsAndHistory() {
        RequestRow r = newRequest();
        assertEquals("SR-0304", r.requestCode());
        assertEquals("NEW", r.status());
        assertEquals("NORMAL", r.priority());
        assertEquals("REPAIR", r.category());
        assertEquals("A-1205", r.apartmentCode(), "căn hộ của cư dân");
        RequestDetail d = svc.detail(r.requestId());
        assertEquals("Vòi bếp rò", d.description());
        assertEquals("Phạm Thị Mai", d.createdByName());
        assertEquals(1, d.history().size());
        assertNull(d.history().get(0).fromStatus());
        assertEquals("NEW", d.history().get(0).toStatus());
        fails(() -> svc.create(new RequestInput(null, null, "REPAIR", "x", null, null)), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.create(new RequestInput(resident("CD-0001"), null, "REPAIR", " ", null, null)), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.create(new RequestInput(resident("CD-0001"), null, "REPAIR", "x", null, "SUPER")), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.create(new RequestInput(UUID.randomUUID(), null, "REPAIR", "x", null, null)), ErrorCode.NOT_FOUND);
    }

    @Test
    void fullLifecycleWritesHistoryEachStep() {
        RequestRow r = newRequest();
        UUID id = r.requestId();
        // Reception không có quyền phân công
        fails(() -> svc.assign(id, user("facility"), "Kỹ thuật"), ErrorCode.PERMISSION_DENIED);
        PgTestSupport.loginAs("manager", "Demo@123");
        RequestRow a = svc.assign(id, user("facility"), "Kỹ thuật");
        assertEquals("ASSIGNED", a.status());
        assertEquals("Kỹ thuật", a.assignedDept());
        assertEquals("Trần Quốc Việt", a.assignedToName());

        PgTestSupport.loginAs("facility", "Demo@123");
        assertEquals("IN_PROGRESS", svc.changeStatus(id, RequestStatus.IN_PROGRESS, "Đã đến kiểm tra").status());
        RequestRow res = svc.changeStatus(id, "RESOLVED", "Đã thay ron");
        assertEquals("RESOLVED", res.status());
        assertNotNull(res.resolvedAt());
        // mở lại cần ghi chú
        fails(() -> svc.changeStatus(id, RequestStatus.IN_PROGRESS, " "), ErrorCode.VALIDATION_ERROR);
        RequestRow reopened = svc.changeStatus(id, RequestStatus.IN_PROGRESS, "Cư dân báo vẫn rò");
        assertEquals("IN_PROGRESS", reopened.status());
        assertNull(reopened.resolvedAt());
        svc.changeStatus(id, RequestStatus.RESOLVED, "Xong");
        RequestRow closed = svc.changeStatus(id, RequestStatus.CLOSED, null);
        assertEquals("CLOSED", closed.status());
        assertNotNull(closed.closedAt());

        List<RequestHistoryEntry> h = svc.detail(id).history();
        assertEquals(List.of("NEW", "ASSIGNED", "IN_PROGRESS", "RESOLVED", "IN_PROGRESS", "RESOLVED", "CLOSED"),
                h.stream().map(RequestHistoryEntry::toStatus).toList());
        assertNull(h.get(0).fromStatus());
        assertEquals("NEW", h.get(1).fromStatus());
        assertEquals("Đã đến kiểm tra", h.get(2).note());
        assertEquals("Trần Quốc Việt", h.get(2).changedByName());
        assertEquals("Phạm Thị Mai", h.get(0).changedByName());
        assertTrue(h.stream().allMatch(x -> x.changedAt() != null));
        assertEquals(2, count("SELECT count(*) FROM audit_log WHERE action='SERVICE_REQUEST_STATUS' AND entity_id = ? AND details->>'after' IN ('RESOLVED')", "SR-0304"));
    }

    @Test
    void invalidTransitionsAreRejected() {
        RequestRow r = newRequest();
        UUID id = r.requestId();
        for (RequestStatus bad : new RequestStatus[] {RequestStatus.RESOLVED, RequestStatus.CLOSED, RequestStatus.IN_PROGRESS, RequestStatus.NEW}) {
            fails(() -> svc.changeStatus(id, bad, "x"), ErrorCode.INVALID_STATE);
        }
        // NEW -> ASSIGNED chỉ qua phân công
        fails(() -> svc.changeStatus(id, RequestStatus.ASSIGNED, "x"), ErrorCode.INVALID_STATE);
        fails(() -> svc.changeStatus(id, "NONSENSE", "x"), ErrorCode.VALIDATION_ERROR);
        assertEquals("NEW", svc.detail(id).request().status());
        assertEquals(1, svc.detail(id).history().size(), "chuyển sai không ghi lịch sử");

        // CLOSED là cuối: seed SR-0281
        UUID closed = svc.search(RequestFilter.none().withKeyword("SR-0281"), 1, 5).items().get(0).requestId();
        fails(() -> svc.changeStatus(closed, RequestStatus.IN_PROGRESS, "mở lại"), ErrorCode.INVALID_STATE);
        PgTestSupport.loginAs("manager", "Demo@123");
        fails(() -> svc.assign(closed, user("facility"), null), ErrorCode.INVALID_STATE);
        fails(() -> svc.assign(id, null, null), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.assign(id, UUID.randomUUID(), null), ErrorCode.NOT_FOUND);
        exec("UPDATE app_user SET status='DISABLED' WHERE username='security'");
        fails(() -> svc.assign(id, user("security"), null), ErrorCode.VALIDATION_ERROR);
        fails(() -> svc.changeStatus(UUID.randomUUID(), RequestStatus.ASSIGNED, "x"), ErrorCode.NOT_FOUND);
    }

    @Test
    void reassignKeepsStatusAndLogsHistory() {
        RequestRow r = newRequest();
        PgTestSupport.loginAs("manager", "Demo@123");
        svc.assign(r.requestId(), null, "Vệ sinh");
        RequestRow again = svc.assign(r.requestId(), user("facility"), "Kỹ thuật", "Chuyển bộ phận");
        assertEquals("ASSIGNED", again.status());
        List<RequestHistoryEntry> h = svc.detail(r.requestId()).history();
        assertEquals(3, h.size());
        assertEquals("ASSIGNED", h.get(2).fromStatus());
        assertEquals("ASSIGNED", h.get(2).toStatus());
        assertTrue(h.get(2).note().contains("Chuyển bộ phận"));
    }

    @Test
    void historyIsImmutableInDb() {
        UUID id = svc.search(RequestFilter.none().withKeyword("SR-0281"), 1, 5).items().get(0).requestId();
        assertEquals(5, svc.detail(id).history().size());
        assertThrows(IllegalStateException.class, () -> exec("DELETE FROM service_request_history WHERE request_id = ?", id));
        assertThrows(IllegalStateException.class, () -> exec("UPDATE service_request_history SET note = 'x' WHERE request_id = ?", id));
        assertEquals(5, svc.detail(id).history().size());
    }

    @Test
    void searchFiltersAndPaging() {
        Page<RequestRow> all = svc.search(null, 1, 3);
        assertEquals(7, all.total());
        assertEquals(3, all.items().size());
        assertEquals(1, svc.search(RequestFilter.none().withStatus("new"), 1, 10).total());
        assertEquals(2, svc.search(RequestFilter.none().withPriority("HIGH"), 1, 10).total());
        assertEquals(3, svc.search(RequestFilter.none().withCategory("repair"), 1, 10).total());
        assertEquals(1, svc.search(RequestFilter.none().withKeyword("B-0402"), 1, 10).total());
        assertEquals(1, svc.search(RequestFilter.none().withKeyword("rò nước"), 1, 10).total());
        assertEquals(4, svc.search(RequestFilter.none().withAssignee(user("facility")), 1, 10).total());
        fails(() -> svc.search(RequestFilter.none().withStatus("BOGUS"), 1, 10), ErrorCode.VALIDATION_ERROR);
        RequestRow sr0301 = svc.search(RequestFilter.none().withKeyword("SR-0301"), 1, 10).items().get(0);
        assertEquals("Kỹ thuật (Trần Quốc Việt)", sr0301.assigneeLabel());
        assertEquals("Trần Minh Anh", sr0301.residentName());
    }

    @Test
    void staffForAssignmentListsActiveWorkers() {
        fails(svc::staffForAssignment, ErrorCode.PERMISSION_DENIED);
        PgTestSupport.loginAs("manager", "Demo@123");
        List<StaffOption> staff = svc.staffForAssignment();
        List<String> names = staff.stream().map(StaffOption::username).toList();
        assertTrue(names.contains("facility"));
        assertTrue(names.contains("reception"));
        assertFalse(names.contains("security"), "Security không có SERVICE_REQUEST_UPDATE");
        exec("UPDATE app_user SET status='DISABLED' WHERE username='facility'");
        assertFalse(svc.staffForAssignment().stream().anyMatch(s -> s.username().equals("facility")));
    }

    @Test
    void at16_permissionDenied() {
        UUID id = svc.search(null, 1, 1).items().get(0).requestId();
        for (String u : new String[] {"security", "finance"}) {
            PgTestSupport.loginAs(u, "Demo@123");
            fails(() -> svc.search(null, 1, 5), ErrorCode.PERMISSION_DENIED);
            fails(() -> svc.detail(id), ErrorCode.PERMISSION_DENIED);
            fails(() -> svc.create(new RequestInput(resident("CD-0001"), null, "REPAIR", "x", null, null)), ErrorCode.PERMISSION_DENIED);
            fails(() -> svc.changeStatus(id, RequestStatus.IN_PROGRESS, "x"), ErrorCode.PERMISSION_DENIED);
            fails(() -> svc.assign(id, null, "Kỹ thuật"), ErrorCode.PERMISSION_DENIED);
        }
        PgTestSupport.loginAs("facility", "Demo@123");
        fails(() -> svc.assign(id, null, "Kỹ thuật"), ErrorCode.PERMISSION_DENIED);
        Session.end();
        fails(() -> svc.search(null, 1, 5), ErrorCode.AUTH_REQUIRED);
        assertEquals(7, count("SELECT count(*) FROM service_request"));
    }

    @Test
    void stateMachineDefinition() {
        assertTrue(RequestStatus.NEW.canMoveTo(RequestStatus.ASSIGNED));
        assertTrue(RequestStatus.RESOLVED.canMoveTo(RequestStatus.IN_PROGRESS));
        assertFalse(RequestStatus.IN_PROGRESS.canMoveTo(RequestStatus.ASSIGNED));
        assertTrue(RequestStatus.CLOSED.next().isEmpty());
    }
}
