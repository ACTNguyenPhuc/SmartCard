package com.smartresident.auth;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.security.Session;
import com.smartresident.testsupport.PgTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static com.smartresident.testsupport.CardFixtures.count;
import static com.smartresident.testsupport.CardFixtures.exec;
import static com.smartresident.testsupport.CardFixtures.scalarString;
import static org.junit.jupiter.api.Assertions.*;

/** Đổi mật khẩu của người đang đăng nhập + cờ must_change_password trên phiên. */
@ExtendWith({PgTestSupport.class, PgTestSupport.ResetEach.class})
class AuthServicePasswordTest {

    private final AuthService auth = new AuthService();
    private long mark;

    @BeforeEach
    void mark() { mark = count("SELECT coalesce(max(audit_id),0) FROM audit_log"); }

    private long audits(String where) { return count("SELECT count(*) FROM audit_log WHERE audit_id > " + mark + " AND " + where); }

    private static AppException fails(Runnable r) { return assertThrows(AppException.class, r::run); }

    @Test
    void changePasswordHappyPathClearsFlagAndAudits() {
        exec("UPDATE app_user SET must_change_password = true WHERE username = 'reception'");
        Session s = auth.login("reception", "Demo@123".toCharArray());
        assertTrue(s.mustChangePassword());
        assertEquals(ErrorCode.PASSWORD_CHANGE_REQUIRED, fails(() -> Guard.require(Permission.PARCEL_VIEW)).code());
        assertEquals(1, audits("action='LOGIN_SUCCESS' AND (details->>'mustChange') = 'true'"));

        char[] oldPw = "Demo@123".toCharArray(), newPw = "MatKhauMoi#2026".toCharArray();
        auth.changePassword(oldPw, newPw);
        for (char c : oldPw) assertEquals('\0', c);
        for (char c : newPw) assertEquals('\0', c);
        assertFalse(s.mustChangePassword());
        assertDoesNotThrow(() -> Guard.require(Permission.PARCEL_VIEW));
        assertEquals("f", scalarString("SELECT must_change_password::text FROM app_user WHERE username='reception'").substring(0, 1));
        assertEquals(1, audits("action='PASSWORD_CHANGED' AND entity_id='reception' AND outcome='SUCCESS'"));
        assertEquals(0, audits("details::text ILIKE '%MatKhauMoi%' OR details::text ILIKE '%Demo@123%'"));

        Session.end();
        assertEquals(ErrorCode.AUTH_FAILED, fails(() -> auth.login("reception", "Demo@123".toCharArray())).code());
        assertFalse(auth.login("reception", "MatKhauMoi#2026".toCharArray()).mustChangePassword());
    }

    @Test
    void policyAndInputChecks() {
        auth.login("reception", "Demo@123".toCharArray());
        assertEquals(ErrorCode.VALIDATION_ERROR, fails(() -> auth.changePassword("Demo@123".toCharArray(), "ngan".toCharArray())).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, fails(() -> auth.changePassword("Demo@123".toCharArray(), "Demo@123".toCharArray())).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, fails(() -> auth.changePassword(new char[0], "MatKhauMoi#2026".toCharArray())).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, fails(() -> auth.changePassword(null, "MatKhauMoi#2026".toCharArray())).code());
        assertEquals(0, count("SELECT count(*) FROM audit_log WHERE audit_id > " + mark + " AND action IN ('PASSWORD_CHANGED','PASSWORD_CHANGE_FAILED')"));
        // vẫn đăng nhập được bằng mật khẩu cũ
        Session.end();
        assertNotNull(auth.login("reception", "Demo@123".toCharArray()));
    }

    @Test
    void requiresSession() {
        Session.end();
        assertEquals(ErrorCode.AUTH_REQUIRED, fails(() -> auth.changePassword("Demo@123".toCharArray(), "MatKhauMoi#2026".toCharArray())).code());
    }

    @Test
    void wrongOldPasswordCountsTowardsLockoutAndEndsSession() {
        exec("UPDATE app_setting SET setting_value='3' WHERE setting_key='auth.max_failed'");
        com.smartresident.admin.ConfigService.clearCache();
        auth.login("reception", "Demo@123".toCharArray());
        for (int i = 1; i <= 2; i++) {
            AppException e = fails(() -> auth.changePassword("SaiMatKhau@1".toCharArray(), "MatKhauMoi#2026".toCharArray()));
            assertEquals(ErrorCode.AUTH_FAILED, e.code());
            assertNotNull(Session.current());
        }
        assertEquals("2", scalarString("SELECT failed_login_count FROM app_user WHERE username='reception'"));
        assertEquals(2, audits("action='PASSWORD_CHANGE_FAILED' AND outcome='FAILURE'"));
        assertEquals(ErrorCode.ACCOUNT_LOCKED, fails(() -> auth.changePassword("SaiMatKhau@1".toCharArray(), "MatKhauMoi#2026".toCharArray())).code());
        assertNull(Session.current(), "bị khóa thì phiên phải kết thúc");
        assertEquals("LOCKED", scalarString("SELECT status FROM app_user WHERE username='reception'"));
        assertEquals(1, audits("action='ACCOUNT_LOCKED'"));
    }

    @Test
    void successResetsFailedCounter() {
        auth.login("reception", "Demo@123".toCharArray());
        fails(() -> auth.changePassword("SaiMatKhau@1".toCharArray(), "MatKhauMoi#2026".toCharArray()));
        assertEquals("1", scalarString("SELECT failed_login_count FROM app_user WHERE username='reception'"));
        auth.changePassword("Demo@123".toCharArray(), "MatKhauMoi#2026".toCharArray());
        assertEquals("0", scalarString("SELECT failed_login_count FROM app_user WHERE username='reception'"));
    }

    @Test
    void sessionStartOverloadsKeepOldSignatureWorking() {
        Session s = Session.start(java.util.UUID.randomUUID(), "u", "U", com.smartresident.security.Role.RECEPTION, "ws");
        assertFalse(s.mustChangePassword());
        assertNull(s.residentId());
        Session.end();
    }
}
