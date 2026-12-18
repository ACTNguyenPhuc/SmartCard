package com.smartresident.resident;

import com.smartresident.admin.UserService;
import com.smartresident.auth.AuthService;
import com.smartresident.auth.PasswordHasher;
import com.smartresident.db.Db;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.resident.service.ResidentAccountService;
import com.smartresident.resident.service.ResidentAccountService.AccountResult;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.security.Role;
import com.smartresident.security.Session;
import com.smartresident.testsupport.PgTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.UUID;

import static com.smartresident.testsupport.CardFixtures.count;
import static com.smartresident.testsupport.CardFixtures.exec;
import static com.smartresident.testsupport.CardFixtures.scalarString;
import static org.junit.jupiter.api.Assertions.*;

@ExtendWith({PgTestSupport.class, PgTestSupport.ResetEach.class})
class ResidentAccountServiceTest {

    private final ResidentAccountService svc = new ResidentAccountService();
    private long mark;

    @BeforeEach
    void asManager() {
        PgTestSupport.loginAs("manager", "Demo@123");   // CARD_ISSUE
        mark = count("SELECT coalesce(max(audit_id),0) FROM audit_log");
    }

    private UUID uid(String username) { return UUID.fromString(scalarString("SELECT user_id FROM app_user WHERE username = ?", username)); }

    private UUID newResident(String code, String name) {
        return UUID.fromString(scalarString("INSERT INTO resident(resident_code, full_name, email, phone) VALUES (?,?, 'a@b.vn', '0912345678') RETURNING resident_id::text", code, name));
    }

    private AccountResult ensure(UUID resident) {
        return Db.tx(c -> svc.ensureResidentAccount(c, resident, null));
    }

    private long audits(String where) { return count("SELECT count(*) FROM audit_log WHERE audit_id > " + mark + " AND " + where); }

    @Test
    void createsAccountWithTemporaryPasswordThatMustBeChanged() {
        UUID r = newResident("CD-5001", "Cư dân Mới");
        AccountResult a = ensure(r);
        assertTrue(a.created());
        assertTrue(a.roleAssigned());
        assertEquals("cd-5001", a.username());
        assertNotNull(a.userId());
        char[] pw = a.temporaryPassword();
        assertNotNull(pw);
        assertEquals(12, pw.length);
        assertTrue(PasswordHasher.meetsPolicy(pw));
        String s = new String(pw);
        assertTrue(s.chars().anyMatch(Character::isUpperCase) && s.chars().anyMatch(Character::isLowerCase)
                && s.chars().anyMatch(Character::isDigit) && s.chars().anyMatch(ch -> "@#$%&*!?".indexOf(ch) >= 0));
        assertFalse(a.toString().contains(s), "toString không được lộ mật khẩu");

        assertEquals("t", scalarString("SELECT must_change_password::text FROM app_user WHERE user_id = ?", a.userId()).substring(0, 1));
        assertEquals(r.toString(), scalarString("SELECT resident_id::text FROM app_user WHERE user_id = ?", a.userId()));
        assertEquals("RESIDENT", scalarString("SELECT ro.role_code FROM user_role ur JOIN app_role ro USING (role_id) WHERE ur.user_id = ?", a.userId()));
        assertEquals(1, count("SELECT count(*) FROM user_role_history WHERE user_id = ? AND action = 'GRANTED'", a.userId()));
        assertTrue(scalarString("SELECT password_hash FROM app_user WHERE user_id = ?", a.userId()).startsWith("$2a$10$"));
        assertEquals(1, audits("action='RESIDENT_ACCOUNT_CREATED' AND entity_id='cd-5001' AND actor_username='manager'"));
        assertEquals(0, audits("details::text LIKE '%" + s.replace("%", "") + "%'"), "mật khẩu tạm không vào audit");

        // đăng nhập bằng mật khẩu tạm: phiên bị chặn tới khi đổi mật khẩu
        String temp = new String(pw);
        a.wipe();
        for (char ch : pw) assertEquals('\0', ch);
        Session.end();
        Session sess = new AuthService().login("cd-5001", temp.toCharArray());
        assertEquals(Role.RESIDENT, sess.role());
        assertEquals(r, sess.residentId());
        assertTrue(sess.mustChangePassword());
        assertEquals(ErrorCode.PASSWORD_CHANGE_REQUIRED, assertThrows(AppException.class, () -> Guard.require(Permission.CARD_SELF)).code());
        assertFalse(Guard.can(Permission.CARD_SELF));
        new AuthService().changePassword(temp.toCharArray(), "MatKhauMoi@2026".toCharArray());
        assertFalse(sess.mustChangePassword());
        assertDoesNotThrow(() -> Guard.require(Permission.CARD_SELF));
        assertTrue(Guard.can(Permission.CARD_SELF));
        assertFalse(Guard.can(Permission.CARD_VIEW));   // RESIDENT chỉ có CARD_SELF
    }

    @Test
    void isIdempotentAndNeverCreatesSecondAccount() {
        UUID r = newResident("CD-5002", "Cư dân Hai");
        AccountResult first = ensure(r);
        first.wipe();
        AccountResult second = ensure(r);
        assertFalse(second.created());
        assertFalse(second.roleAssigned());
        assertNull(second.temporaryPassword());
        assertEquals(first.userId(), second.userId());
        assertEquals(1, count("SELECT count(*) FROM app_user WHERE resident_id = ?", r));
        assertEquals(1, audits("action LIKE 'RESIDENT_ACCOUNT_%'"));
    }

    @Test
    void existingSeededAccountIsReused() {
        UUID r = UUID.fromString(scalarString("SELECT resident_id::text FROM resident WHERE resident_code = 'CD-0001'"));
        AccountResult a = ensure(r);
        assertFalse(a.created());
        assertEquals("resident01", a.username());
        assertNull(a.temporaryPassword());
    }

    @Test
    void assignsMissingResidentRoleToLinkedUser() {
        exec("DELETE FROM user_role WHERE user_id = ?", uid("resident01"));
        UUID r = UUID.fromString(scalarString("SELECT resident_id::text FROM resident WHERE resident_code = 'CD-0001'"));
        AccountResult a = ensure(r);
        assertFalse(a.created());
        assertTrue(a.roleAssigned());
        assertEquals(1, count("SELECT count(*) FROM user_role WHERE user_id = ?", uid("resident01")));
        assertEquals(1, audits("action='RESIDENT_ACCOUNT_ROLE_ASSIGNED'"));
        assertEquals(1, count("SELECT count(*) FROM user_role_history WHERE user_id = ? AND reason LIKE 'Bổ sung%'", uid("resident01")));
    }

    @Test
    void usernameCollisionGetsSuffix() {
        UUID r = newResident("CD-5003", "Cư dân Ba");
        exec("INSERT INTO app_user(username, password_hash, full_name) VALUES ('cd-5003', 'x', 'Trùng tên')");
        AccountResult a = ensure(r);
        assertEquals("cd-5003-r", a.username());
        a.wipe();
    }

    @Test
    void rollsBackWithCallersTransactionAndUnknownResidentFails() {
        UUID r = newResident("CD-5004", "Cư dân Bốn");
        assertThrows(IllegalStateException.class, () -> Db.txVoid(c -> {
            svc.ensureResidentAccount(c, r, null).wipe();
            throw new IllegalStateException("hủy");
        }));
        assertEquals(0, count("SELECT count(*) FROM app_user WHERE resident_id = ?", r));
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(AppException.class, () -> ensure(UUID.randomUUID())).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class, () -> ensure(null)).code());
    }

    @Test
    void requiresCardIssueOrUserManage() {
        UUID r = newResident("CD-5005", "Cư dân Năm");
        for (String u : new String[]{"reception", "security", "finance", "facility", "resident01"}) {
            PgTestSupport.loginAs(u, "Demo@123");
            assertEquals(ErrorCode.PERMISSION_DENIED, assertThrows(AppException.class, () -> ensure(r)).code(), u);
        }
        Session.end();
        assertEquals(ErrorCode.AUTH_REQUIRED, assertThrows(AppException.class, () -> ensure(r)).code());
        PgTestSupport.loginAdmin();   // ADMIN có cả hai quyền
        ensure(r).wipe();
    }

    // ---- UserService / AuthService liên quan RESIDENT ---------------------------------------------

    @Test
    void staffScreenCannotCreateOrReassignResidentRole() {
        PgTestSupport.loginAdmin();
        UserService users = new UserService();
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class,
                () -> users.create("res.fake", "Giả cư dân", null, null, Role.RESIDENT, "Matkhau@123".toCharArray())).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class,
                () -> users.assignRole(uid("reception"), Role.RESIDENT)).code());
        assertEquals(ErrorCode.INVALID_STATE, assertThrows(AppException.class,
                () -> users.assignRole(uid("resident01"), Role.MANAGER)).code());
        assertEquals("RESIDENT", users.get(uid("resident01")).roleCode());
        assertEquals(8, users.list(null, null, null, 1, 50).total());
        assertEquals(1, users.list(null, null, "RESIDENT", 1, 10).total());
    }

    @Test
    void adminPasswordResetForcesResidentToChangeIt() {
        PgTestSupport.loginAdmin();
        UserService users = new UserService();
        users.resetPassword(uid("resident01"), "TamThoi@12345".toCharArray());
        assertEquals("t", scalarString("SELECT must_change_password::text FROM app_user WHERE username='resident01'").substring(0, 1));
        users.resetPassword(uid("reception"), "TamThoi@12345".toCharArray());
        assertEquals("f", scalarString("SELECT must_change_password::text FROM app_user WHERE username='reception'").substring(0, 1), "nhân viên không bị ép đổi");
    }

    @Test
    void residentRoleHasLowestPriorityWhenUserHasSeveralRoles() {
        exec("INSERT INTO user_role(user_id, role_id) SELECT ?, role_id FROM app_role WHERE role_code = 'MANAGER'", uid("resident01"));
        Session.end();
        assertEquals(Role.MANAGER, new AuthService().login("resident01", "Demo@123".toCharArray()).role());
        exec("DELETE FROM user_role WHERE user_id = ? AND role_id IN (SELECT role_id FROM app_role WHERE role_code = 'MANAGER')", uid("resident01"));
        Session.end();
        Session s = new AuthService().login("resident01", "Demo@123".toCharArray());
        assertEquals(Role.RESIDENT, s.role());
        assertFalse(s.mustChangePassword());
        assertEquals(1, s.permissions().size());
        assertTrue(s.has(Permission.CARD_SELF));
        assertEquals(UUID.fromString(scalarString("SELECT resident_id::text FROM resident WHERE resident_code='CD-0001'")), s.residentId());
    }
}
