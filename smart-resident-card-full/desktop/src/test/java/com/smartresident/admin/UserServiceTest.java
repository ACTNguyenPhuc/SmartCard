package com.smartresident.admin;

import com.smartresident.auth.AuthService;
import com.smartresident.db.Page;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Permission;
import com.smartresident.security.Role;
import com.smartresident.security.Session;
import com.smartresident.testsupport.PgTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.UUID;

import static com.smartresident.testsupport.CardFixtures.count;
import static com.smartresident.testsupport.CardFixtures.scalarString;
import static org.junit.jupiter.api.Assertions.*;

@ExtendWith({PgTestSupport.class, PgTestSupport.ResetEach.class})
class UserServiceTest {

    private final UserService users = new UserService();
    private long mark;

    @BeforeEach
    void asAdmin() {
        mark = count("SELECT coalesce(max(audit_id),0) FROM audit_log");
        PgTestSupport.loginAdmin();
        mark = count("SELECT coalesce(max(audit_id),0) FROM audit_log");   // bỏ qua LOGIN_SUCCESS
    }

    private long audits(String where) { return count("SELECT count(*) FROM audit_log WHERE audit_id > " + mark + " AND " + where); }

    private UUID idOf(String username) { return UUID.fromString(scalarString("SELECT user_id FROM app_user WHERE username = ?", username)); }

    @Test
    void requiresUserManagePermission() {
        Session.end();
        assertEquals(ErrorCode.AUTH_REQUIRED, assertThrows(AppException.class, () -> users.list(null, null, null, 1, 10)).code());
        PgTestSupport.loginAs("manager", "Demo@123");
        assertEquals(ErrorCode.PERMISSION_DENIED, assertThrows(AppException.class, () -> users.list(null, null, null, 1, 10)).code());
        assertEquals(ErrorCode.PERMISSION_DENIED, assertThrows(AppException.class,
                () -> users.create("newuser", "Người Mới", null, null, Role.RECEPTION, "Matkhau@1".toCharArray())).code());
        assertEquals(ErrorCode.PERMISSION_DENIED, assertThrows(AppException.class, users::permissionMatrix).code());
        assertEquals(ErrorCode.PERMISSION_DENIED, assertThrows(AppException.class, () -> users.unlock(idOf("security03"))).code());
    }

    @Test
    void listPagesAndFilters() {
        Page<UserRecord> all = users.list(null, null, null, 1, 3);
        assertEquals(8, all.total());   // 7 nhân viên + resident01
        assertEquals(3, all.items().size());
        assertEquals(3, all.totalPages());
        assertEquals(2, users.list(null, null, null, 3, 3).items().size());
        assertEquals(1, users.list("manager", null, null, 1, 10).total());
        assertEquals(1, users.list(null, "LOCKED", null, 1, 10).total());
        assertEquals("security03", users.list(null, "LOCKED", null, 1, 10).items().get(0).username());
        assertEquals(2, users.list(null, null, "SECURITY", 1, 10).total());
        assertEquals(0, users.list("%", null, null, 1, 10).total(), "ký tự % phải được escape");
        UserRecord admin = users.list("admin", null, null, 1, 10).items().get(0);
        assertEquals("ADMIN", admin.roleCode());
        assertEquals("ACTIVE", admin.status());
    }

    @Test
    void createHashesPasswordAndAudits() {
        char[] pw = "Matkhau@1".toCharArray();
        UserRecord u = users.create("nv.moi", "  Nhân Viên Mới ", "nv@example.com", "0901234567", Role.RECEPTION, pw);
        assertEquals("nv.moi", u.username());
        assertEquals("Nhân Viên Mới", u.fullName());
        assertEquals("RECEPTION", u.roleCode());
        assertEquals("ACTIVE", u.status());
        for (char c : pw) assertEquals('\0', c);
        String hash = scalarString("SELECT password_hash FROM app_user WHERE username='nv.moi'");
        assertTrue(hash.startsWith("$2a$"), hash);
        assertFalse(hash.contains("Matkhau"));
        assertEquals(1, audits("action='USER_CREATED' AND entity_type='USER' AND entity_id='nv.moi'"));
        assertEquals(0, audits("details::text ILIKE '%Matkhau%'"));
        assertEquals(1, count("SELECT count(*) FROM user_role_history WHERE user_id = ?::uuid AND action='GRANTED'", u.userId().toString()));

        Session.end();
        Session s = new AuthService().login("nv.moi", "Matkhau@1".toCharArray());
        assertEquals(Role.RECEPTION, s.role());
    }

    @Test
    void createValidation() {
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class,
                () -> users.create("ab", "Tên", null, null, Role.ADMIN, "Matkhau@1".toCharArray())).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class,
                () -> users.create("hop.le", "", null, null, Role.ADMIN, "Matkhau@1".toCharArray())).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class,
                () -> users.create("hop.le", "Tên", "khong-phai-email", null, Role.ADMIN, "Matkhau@1".toCharArray())).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class,
                () -> users.create("hop.le", "Tên", null, null, Role.ADMIN, "ngan".toCharArray())).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class,
                () -> users.create("hop.le", "Tên", null, null, (Role) null, "Matkhau@1".toCharArray())).code());
        AppException dup = assertThrows(AppException.class,
                () -> users.create("admin", "Trùng", null, null, Role.ADMIN, "Matkhau@1".toCharArray()));
        assertEquals(ErrorCode.CONFLICT, dup.code());
        assertEquals(0, count("SELECT count(*) FROM app_user WHERE username='hop.le'"));
    }

    @Test
    void updateProfile() {
        UUID id = idOf("reception");
        UserRecord u = users.update(id, "Phạm Mai", "mai@x.vn", "0912345678");
        assertEquals("Phạm Mai", u.fullName());
        assertEquals("mai@x.vn", u.email());
        assertEquals(1, audits("action='USER_UPDATED' AND entity_id='reception'"));
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(AppException.class, () -> users.update(UUID.randomUUID(), "A", null, null)).code());
    }

    @Test
    void assignRoleAuditsBeforeAndAfter() {
        UUID id = idOf("reception");
        UserRecord u = users.assignRole(id, Role.FINANCE);
        assertEquals("FINANCE", u.roleCode());
        assertEquals(1, count("SELECT count(*) FROM user_role WHERE user_id = ?::uuid", id.toString()));
        assertEquals(1, audits("action='USER_ROLE_CHANGED' AND entity_id='reception' AND details->>'from'='RECEPTION' AND details->>'to'='FINANCE'"));
        assertEquals(1, count("SELECT count(*) FROM user_role_history WHERE user_id = ?::uuid AND action='REVOKED' AND actor_id IS NOT NULL "
                + "AND event_time > now() - interval '1 minute'", id.toString()));
        // gán lại cùng vai trò: không đổi, không audit thêm
        users.assignRole(id, "FINANCE");
        assertEquals(1, audits("action='USER_ROLE_CHANGED'"));
        // đăng nhập lại -> quyền mới
        Session.end();
        assertEquals(Role.FINANCE, new AuthService().login("reception", "Demo@123".toCharArray()).role());
    }

    @Test
    void cannotDemoteOrDisableLastActiveAdmin() {
        UUID admin = idOf("admin");
        AppException e1 = assertThrows(AppException.class, () -> users.assignRole(admin, Role.MANAGER));
        assertEquals(ErrorCode.INVALID_STATE, e1.code());
        AppException e2 = assertThrows(AppException.class, () -> users.setStatus(admin, "DISABLED"));
        assertEquals(ErrorCode.INVALID_STATE, e2.code());
        assertEquals("ADMIN", users.get(admin).roleCode());
        assertEquals("ACTIVE", users.get(admin).status());
        assertEquals(0, audits("action IN ('USER_ROLE_CHANGED','USER_STATUS_CHANGED')"));

        // có thêm một admin: giờ admin2 vô hiệu hóa/đổi vai trò được, nhưng admin cuối cùng thì không
        UserRecord admin2 = users.create("admin2", "Quản trị 2", null, null, Role.ADMIN, "Matkhau@1".toCharArray());
        assertEquals("DISABLED", users.setStatus(admin2.userId(), "DISABLED").status());
        assertEquals("ACTIVE", users.setStatus(admin2.userId(), "ACTIVE").status());
        assertEquals("MANAGER", users.assignRole(admin2.userId(), Role.MANAGER).roleCode());
        // admin1 chỉ còn là admin ACTIVE duy nhất -> vẫn chặn
        assertEquals(ErrorCode.INVALID_STATE, assertThrows(AppException.class, () -> users.assignRole(admin, Role.MANAGER)).code());
        // admin2 (MANAGER) đang DISABLED không tính là admin ACTIVE
        UserRecord admin3 = users.create("admin3", "Quản trị 3", null, null, Role.ADMIN, "Matkhau@1".toCharArray());
        users.setStatus(admin3.userId(), "DISABLED");
        assertEquals(ErrorCode.INVALID_STATE, assertThrows(AppException.class, () -> users.assignRole(admin, Role.RECEPTION)).code());
    }

    @Test
    void cannotDisableSelfEvenWithOtherAdmins() {
        users.create("admin2", "Quản trị 2", null, null, Role.ADMIN, "Matkhau@1".toCharArray());
        assertEquals(ErrorCode.INVALID_STATE, assertThrows(AppException.class, () -> users.setStatus(idOf("admin"), "DISABLED")).code());
    }

    @Test
    void disableBlocksLoginAndEnableRestores() {
        UUID id = idOf("finance");
        assertEquals("DISABLED", users.setStatus(id, "disabled").status());
        assertEquals(1, audits("action='USER_STATUS_CHANGED' AND entity_id='finance' AND details->>'to'='DISABLED'"));
        Session admin = Session.current();
        assertEquals(ErrorCode.ACCOUNT_DISABLED, assertThrows(AppException.class,
                () -> new AuthService().login("finance", "Demo@123".toCharArray())).code());
        assertEquals("ACTIVE", users.setStatus(id, "ACTIVE").status());
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class, () -> users.setStatus(id, "LOCKED")).code());
        assertNotNull(admin);
    }

    @Test
    void unlockResetsCounter() {
        UUID id = idOf("security03");
        assertEquals("LOCKED", users.get(id).status());
        UserRecord u = users.unlock(id);
        assertEquals("ACTIVE", u.status());
        assertEquals(0, u.failedLoginCount());
        assertNull(u.lockedAt());
        assertEquals(1, audits("action='USER_UNLOCKED' AND entity_id='security03'"));
        assertEquals(ErrorCode.INVALID_STATE, assertThrows(AppException.class, () -> users.unlock(id)).code());
    }

    @Test
    void resetPassword() {
        UUID id = idOf("facility");
        char[] np = "MatKhauMoi#9".toCharArray();
        users.resetPassword(id, np);
        for (char c : np) assertEquals('\0', c);
        assertEquals(1, audits("action='USER_PASSWORD_RESET' AND entity_id='facility'"));
        assertEquals(0, audits("details::text ILIKE '%MatKhauMoi%'"));
        Session.end();
        assertThrows(AppException.class, () -> new AuthService().login("facility", "Demo@123".toCharArray()));
        assertEquals(Role.FACILITY, new AuthService().login("facility", "MatKhauMoi#9".toCharArray()).role());
        PgTestSupport.loginAdmin();
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class, () -> users.resetPassword(id, "ngan".toCharArray())).code());
    }

    @Test
    void permissionMatrixFromDbMatchesEnum() {
        PermissionMatrix m = users.permissionMatrix();
        assertEquals(7, m.roles().size());
        assertEquals(Permission.values().length, m.permissions().size());
        assertEquals("ADMIN", m.roles().get(0).roleCode());
        for (Role r : Role.values()) {
            for (Permission p : Permission.values()) {
                assertEquals(p.grantedTo(r), m.has(r.name(), p.code()), r + " / " + p);
            }
        }
        assertEquals(7, users.roles().size());
    }

    @Test
    void historyListsUserEntries() {
        UUID id = idOf("reception");
        users.update(id, "Tên Mới", null, null);
        users.assignRole(id, Role.MANAGER);
        Page<AuditEntry> h = users.history(id, 1, 10);
        assertEquals(2, h.total());
        assertEquals("USER_ROLE_CHANGED", h.items().get(0).action());
        assertEquals("admin", h.items().get(0).actorUsername());
        assertNotNull(h.items().get(0).detailsJson());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(AppException.class, () -> users.history(UUID.randomUUID(), 1, 10)).code());
    }

    @Test
    void noPhysicalDeleteApi() {
        for (var m : UserService.class.getDeclaredMethods()) {
            assertFalse(m.getName().toLowerCase().contains("delete"), m.getName());
        }
    }
}
