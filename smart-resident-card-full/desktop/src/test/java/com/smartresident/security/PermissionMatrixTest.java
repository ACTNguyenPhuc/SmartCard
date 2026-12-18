package com.smartresident.security;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

import static com.smartresident.security.Permission.*;
import static com.smartresident.security.Role.*;
import static org.junit.jupiter.api.Assertions.*;

/** Ma trận quyền khớp bảng 3.2 của đặc tả + hành vi Guard. */
class PermissionMatrixTest {

    @AfterEach
    void end() { Session.end(); }

    private static Set<Role> only(Role... r) { return EnumSet.copyOf(java.util.List.of(r)); }

    /** Mọi vai trò nhân viên (không gồm RESIDENT). */
    private static final Set<Role> STAFF = EnumSet.complementOf(EnumSet.of(RESIDENT));

    private static void assertRoles(Permission p, Role... expected) {
        assertEquals(only(expected), p.roles(), "Quyền " + p + " sai vai trò");
    }

    @Test
    void adminHasEveryPermission() {
        for (Permission p : Permission.values()) {
            if (p == CARD_SELF) continue;   // chỉ dành riêng cho cư dân
            assertTrue(p.grantedTo(ADMIN), p + " phải thuộc ADMIN");
        }
    }

    @Test
    void everyPermissionGrantedToAtLeastOneRole() {
        for (Permission p : Permission.values()) assertFalse(p.roles().isEmpty(), p.toString());
    }

    @Test
    void adminOnlyFunctions() {
        assertRoles(USER_MANAGE, ADMIN);
        assertRoles(CONFIG_MANAGE, ADMIN);
        assertRoles(AUDIT_VIEW_ALL, ADMIN);
        assertRoles(CARD_UNBLOCK, ADMIN);
    }

    @Test
    void auditViewIsAdminAndManagerScoped() {
        assertRoles(AUDIT_VIEW, ADMIN, MANAGER);
    }

    @Test
    void residentAndApartmentOnlyAdminManager() {
        for (Permission p : new Permission[]{RESIDENT_VIEW, RESIDENT_CREATE, RESIDENT_UPDATE, APARTMENT_VIEW, APARTMENT_MANAGE}) {
            assertRoles(p, ADMIN, MANAGER);
        }
    }

    @Test
    void cardIssuingAndBlocking() {
        assertRoles(CARD_ISSUE, ADMIN, MANAGER);
        assertRoles(CARD_BLOCK, ADMIN, MANAGER, SECURITY);
        assertRoles(CARD_REVOKE, ADMIN, MANAGER, SECURITY);
        for (Permission p : new Permission[]{CARD_ISSUE, CARD_BLOCK, CARD_REVOKE, CARD_UNBLOCK, CARD_VIEW}) {
            assertFalse(p.grantedTo(RECEPTION), "RECEPTION không có " + p);
            assertFalse(p.grantedTo(FINANCE), "FINANCE không có " + p);
            assertFalse(p.grantedTo(FACILITY), "FACILITY không có " + p);
        }
    }

    @Test
    void cardVerificationForAllRoles() {
        assertEquals(STAFF, CARD_VERIFY.roles());
        assertEquals(STAFF, CARD_READ.roles());
    }

    @Test
    void residentOnlyHasCardSelf() {
        assertRoles(CARD_SELF, RESIDENT);
        for (Permission p : Permission.values()) {
            assertEquals(p == CARD_SELF, p.grantedTo(RESIDENT), "RESIDENT / " + p);
        }
        assertFalse(CARD_SELF.grantedTo(ADMIN));
        assertTrue(Role.RESIDENT.ordinal() == Role.values().length - 1, "RESIDENT phải là vai trò cuối (ưu tiên thấp nhất)");
    }

    @Test
    void recoveryPermissions() {
        assertRoles(RECOVERY_REQUEST, ADMIN, MANAGER, RECEPTION);
        assertRoles(RECOVERY_APPROVE, ADMIN);
        assertRoles(RECOVERY_EXECUTE, ADMIN);
        assertRoles(RECOVERY_KEY_MANAGE, ADMIN);
    }

    @Test
    void facilityBooking() {
        assertRoles(FACILITY_VIEW, ADMIN, MANAGER, SECURITY, FACILITY);
        assertRoles(BOOKING_MANAGE, ADMIN, MANAGER, SECURITY, FACILITY);
        assertRoles(FACILITY_CHECKIN, ADMIN, MANAGER, SECURITY, FACILITY);
        assertFalse(FACILITY_VIEW.grantedTo(RECEPTION));
        assertFalse(FACILITY_VIEW.grantedTo(FINANCE));
    }

    @Test
    void walletOnlyAdminFinance() {
        for (Permission p : new Permission[]{WALLET_VIEW, WALLET_MANAGE, WALLET_TOPUP, WALLET_PAY, WALLET_REVERSE, FINANCE_REPORT}) {
            assertRoles(p, ADMIN, FINANCE);
        }
    }

    @Test
    void parcelAdminManagerReception() {
        for (Permission p : new Permission[]{PARCEL_VIEW, PARCEL_CREATE, PARCEL_HANDOVER}) assertRoles(p, ADMIN, MANAGER, RECEPTION);
        assertFalse(PARCEL_VIEW.grantedTo(SECURITY));
        assertFalse(PARCEL_VIEW.grantedTo(FINANCE));
        assertFalse(PARCEL_VIEW.grantedTo(FACILITY));
    }

    @Test
    void serviceRequests() {
        assertRoles(SERVICE_REQUEST_VIEW, ADMIN, MANAGER, RECEPTION, FACILITY);
        assertRoles(SERVICE_REQUEST_UPDATE, ADMIN, MANAGER, RECEPTION, FACILITY);
        assertFalse(SERVICE_REQUEST_VIEW.grantedTo(SECURITY));
        assertFalse(SERVICE_REQUEST_VIEW.grantedTo(FINANCE));
    }

    @Test
    void reportsScopedForNonManagers() {
        assertEquals(STAFF, REPORT_VIEW.roles());
        assertRoles(REPORT_ALL, ADMIN, MANAGER);
    }

    // ---- Guard / Session -----------------------------------------------------------------------

    @Test
    void guardWithoutSessionIsAuthRequired() {
        Session.end();
        assertEquals(ErrorCode.AUTH_REQUIRED, assertThrows(AppException.class, () -> Guard.require(USER_MANAGE)).code());
        assertFalse(Guard.can(USER_MANAGE));
    }

    @Test
    void guardChecksSessionRole() {
        Session.start(UUID.randomUUID(), "rec", "Lễ tân", RECEPTION, "ws");
        assertEquals(ErrorCode.PERMISSION_DENIED, assertThrows(AppException.class, () -> Guard.require(CARD_ISSUE)).code());
        assertDoesNotThrow(() -> Guard.require(PARCEL_HANDOVER));
        assertDoesNotThrow(() -> Guard.requireAny(CARD_ISSUE, PARCEL_VIEW));
        assertThrows(AppException.class, () -> Guard.requireAny(CARD_ISSUE, WALLET_PAY));
        assertTrue(Guard.can(CARD_VERIFY));
        Session.end();
        assertThrows(AppException.class, () -> Guard.require(CARD_VERIFY));
    }

    @Test
    void sessionPermissionsFollowEnum() {
        for (Role r : Role.values()) {
            Session s = Session.start(UUID.randomUUID(), "u", "U", r, "ws");
            for (Permission p : Permission.values()) assertEquals(p.grantedTo(r), s.has(p), r + "/" + p);
        }
    }
}
