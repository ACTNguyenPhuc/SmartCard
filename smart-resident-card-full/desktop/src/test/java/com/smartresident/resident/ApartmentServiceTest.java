package com.smartresident.resident;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.resident.model.ApartmentFilter;
import com.smartresident.resident.model.ApartmentInput;
import com.smartresident.resident.model.ApartmentRow;
import com.smartresident.resident.model.Building;
import com.smartresident.resident.service.ApartmentService;
import com.smartresident.testsupport.PgTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.util.List;

import static com.smartresident.testsupport.CardFixtures.count;
import static org.junit.jupiter.api.Assertions.*;

@ExtendWith({PgTestSupport.class, PgTestSupport.ResetEach.class})
class ApartmentServiceTest {

    private final ApartmentService svc = new ApartmentService();

    @BeforeEach
    void login() { PgTestSupport.loginAs("manager", "Demo@123"); }

    @Test
    void listAndSearch() {
        List<Building> bs = svc.listBuildings();
        assertEquals(3, bs.size());
        var all = svc.search(ApartmentFilter.none(), 1, 100);
        assertEquals(16, all.total());
        ApartmentRow a = svc.search(new ApartmentFilter("A-1205", null, null, null), 1, 10).items().get(0);
        assertTrue(a.residentCount() >= 1);
        assertFalse(a.residentSummary().isBlank());
        assertEquals(a.residentCount(), svc.residentsOf(a.id()).size());
        var byBuilding = svc.search(new ApartmentFilter(null, bs.get(0).id(), null, "ACTIVE"), 1, 100);
        assertTrue(byBuilding.items().stream().allMatch(r -> r.buildingId().equals(bs.get(0).id())));
    }

    @Test
    void uniqueWithinBuildingButNotAcrossBuildings() {
        List<Building> bs = svc.listBuildings();
        ApartmentRow ok = svc.create(new ApartmentInput(bs.get(0).id(), "z-9901", 99, new BigDecimal("55.5"), null));
        assertEquals("Z-9901", ok.code());
        assertEquals("ACTIVE", ok.status());
        AppException e = assertThrows(AppException.class,
                () -> svc.create(new ApartmentInput(bs.get(0).id(), "Z-9901", 99, null, null)));
        assertEquals(ErrorCode.CONFLICT, e.code());
        assertTrue(e.getMessage().contains("Z-9901"));
        assertDoesNotThrow(() -> svc.create(new ApartmentInput(bs.get(1).id(), "Z-9901", 99, null, null)));
        assertTrue(count("SELECT count(*) FROM audit_log WHERE action='APARTMENT_CREATE' AND entity_id='Z-9901'") >= 1);
    }

    @Test
    void updateConflictAndStatusOnly() {
        List<Building> bs = svc.listBuildings();
        ApartmentRow x = svc.create(new ApartmentInput(bs.get(0).id(), "Y-1", 1, null, null));
        ApartmentRow y = svc.create(new ApartmentInput(bs.get(0).id(), "Y-2", 1, null, null));
        assertEquals(ErrorCode.CONFLICT, assertThrows(AppException.class,
                () -> svc.update(y.id(), new ApartmentInput(bs.get(0).id(), "Y-1", 1, null, null))).code());
        assertEquals(new BigDecimal("70.00"), svc.update(x.id(), new ApartmentInput(bs.get(0).id(), "Y-1", 2, new BigDecimal("70"), null)).areaM2());
        assertEquals("INACTIVE", svc.setStatus(x.id(), "INACTIVE").status());
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class, () -> svc.setStatus(x.id(), "DELETED")).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class,
                () -> svc.create(new ApartmentInput(bs.get(0).id(), "Q-1", 1, new BigDecimal("-3"), null))).code());
    }

    @Test
    void noDeleteApiAndPermissions() {
        for (Method m : ApartmentService.class.getDeclaredMethods()) {
            assertFalse(m.getName().toLowerCase().contains("delete") || m.getName().toLowerCase().contains("remove"), m.getName());
        }
        PgTestSupport.loginAs("security", "Demo@123");
        assertEquals(ErrorCode.PERMISSION_DENIED, assertThrows(AppException.class, () -> svc.search(null, 1, 10)).code());
        assertEquals(ErrorCode.PERMISSION_DENIED, assertThrows(AppException.class,
                () -> svc.create(new ApartmentInput(null, "A-1", 1, null, null))).code());
    }
}
