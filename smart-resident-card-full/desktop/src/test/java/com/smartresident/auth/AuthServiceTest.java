package com.smartresident.auth;

import com.smartresident.db.Db;
import com.smartresident.db.DbConfig;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Role;
import com.smartresident.security.Session;
import com.smartresident.testsupport.PgTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static com.smartresident.testsupport.CardFixtures.count;
import static com.smartresident.testsupport.CardFixtures.exec;
import static com.smartresident.testsupport.CardFixtures.scalarString;
import static org.junit.jupiter.api.Assertions.*;

@ExtendWith({PgTestSupport.class, PgTestSupport.ResetEach.class})
class AuthServiceTest {

    private final AuthService auth = new AuthService();
    private long mark;   // audit_id lớn nhất trước test (seed đã có sẵn audit)

    @BeforeEach
    void mark() { mark = count("SELECT coalesce(max(audit_id),0) FROM audit_log"); }

    private long audits(String where) { return count("SELECT count(*) FROM audit_log WHERE audit_id > " + mark + " AND " + where); }

    private static AppException loginFails(String user, String pw) {
        return assertThrows(AppException.class, () -> new AuthService().login(user, pw.toCharArray()));
    }

    @Test
    void at01_loginSuccessCreatesSessionRoleAndAudit() {
        char[] pw = "Admin@123".toCharArray();
        Session s = auth.login("admin", pw);
        assertSame(s, Session.current());
        assertEquals("admin", s.username());
        assertEquals(Role.ADMIN, s.role());
        assertNotNull(s.sessionRecordId());
        assertTrue(s.has(com.smartresident.security.Permission.USER_MANAGE));
        assertEquals(1, audits("action='LOGIN_SUCCESS' AND actor_username='admin'"));
        assertEquals(1, count("SELECT count(*) FROM user_session WHERE session_id = ?::uuid AND logout_at IS NULL", s.sessionRecordId().toString()));
        assertNotNull(scalarString("SELECT last_login_at FROM app_user WHERE username='admin'"));
        for (char ch : pw) assertEquals('\0', ch, "mật khẩu phải bị xóa");
    }

    @Test
    void loginAllRoles() {
        for (String u : new String[]{"manager", "reception", "security", "finance", "facility"}) {
            Session s = auth.login(u, "Demo@123".toCharArray());
            assertEquals(Role.valueOf(u.toUpperCase()), s.role());
            auth.logout();
        }
    }

    @Test
    void wrongPasswordAndUnknownUserGiveSameError() {
        AppException a = loginFails("admin", "Sai-mat-khau");
        AppException b = loginFails("khong-ton-tai", "Sai-mat-khau");
        assertEquals(ErrorCode.AUTH_FAILED, a.code());
        assertEquals(ErrorCode.AUTH_FAILED, b.code());
        assertEquals(a.getMessage(), b.getMessage());
        assertNull(Session.current());
        assertEquals("1", scalarString("SELECT failed_login_count FROM app_user WHERE username='admin'"));
        assertEquals(2, audits("action='LOGIN_FAILED'"));
    }

    @Test
    void at02_lockedAfterThresholdThenRejectedEvenWithCorrectPassword() {
        for (int i = 1; i <= 5; i++) {
            assertEquals(ErrorCode.AUTH_FAILED, loginFails("manager", "sai-" + i + "-xxxx").code());
        }
        assertEquals("LOCKED", scalarString("SELECT status FROM app_user WHERE username='manager'"));
        assertNotNull(scalarString("SELECT locked_at FROM app_user WHERE username='manager'"));
        assertEquals(1, audits("action='ACCOUNT_LOCKED'"));
        assertEquals(ErrorCode.ACCOUNT_LOCKED, loginFails("manager", "Demo@123").code());
        assertNull(Session.current());
    }

    @Test
    void thresholdComesFromAppSetting() {
        exec("UPDATE app_setting SET setting_value = '2' WHERE setting_key = 'auth.max_failed'");
        loginFails("finance", "xxxxxxxx1");
        assertEquals("ACTIVE", scalarString("SELECT status FROM app_user WHERE username='finance'"));
        loginFails("finance", "xxxxxxxx2");
        assertEquals("LOCKED", scalarString("SELECT status FROM app_user WHERE username='finance'"));
    }

    @Test
    void successResetsFailedCounter() {
        loginFails("reception", "bad-password-1");
        loginFails("reception", "bad-password-2");
        assertEquals("2", scalarString("SELECT failed_login_count FROM app_user WHERE username='reception'"));
        auth.login("reception", "Demo@123".toCharArray());
        assertEquals("0", scalarString("SELECT failed_login_count FROM app_user WHERE username='reception'"));
    }

    @Test
    void disabledAndSeedLockedAccountsAreRejected() {
        exec("UPDATE app_user SET status='DISABLED' WHERE username='security'");
        assertEquals(ErrorCode.ACCOUNT_DISABLED, loginFails("security", "Demo@123").code());
        assertEquals(ErrorCode.ACCOUNT_LOCKED, loginFails("security03", "Demo@123").code());
        assertEquals(0, audits("action='LOGIN_SUCCESS'"));
    }

    @Test
    void emptyInputIsValidationError() {
        assertEquals(ErrorCode.VALIDATION_ERROR, loginFails("", "x").code());
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class, () -> auth.login("admin", new char[0])).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class, () -> auth.login(null, null)).code());
    }

    @Test
    void logoutEndsSessionWritesLogoutAndAudit() {
        Session s = auth.login("admin", "Admin@123".toCharArray());
        String sid = s.sessionRecordId().toString();
        auth.logout();
        assertNull(Session.current());
        assertEquals(1, count("SELECT count(*) FROM user_session WHERE session_id = ?::uuid AND logout_at IS NOT NULL", sid));
        assertEquals(1, audits("action='LOGOUT' AND actor_username='admin'"));
        auth.logout();   // không có phiên: không lỗi
    }

    @Test
    void logoutAlwaysEndsSessionEvenWhenDatabaseIsDown() {
        auth.login("admin", "Admin@123".toCharArray());
        DbConfig good = Db.config();
        try {
            Db.configure(DbConfig.of("jdbc:postgresql://127.0.0.1:1/none", "postgres", ""));
            assertDoesNotThrow(auth::logout);
            assertNull(Session.current());
        } finally {
            Db.configure(good);
        }
    }

    @Test
    void databaseDownOnLoginIsConnectionError() {
        DbConfig good = Db.config();
        try {
            Db.configure(DbConfig.of("jdbc:postgresql://127.0.0.1:1/none", "postgres", ""));
            AppException e = assertThrows(AppException.class, () -> auth.login("admin", "Admin@123".toCharArray()));
            assertEquals(ErrorCode.DB_CONNECTION_ERROR, e.code());
            assertFalse(e.getMessage().toLowerCase().contains("select"));
            assertNull(Session.current());
        } finally {
            Db.configure(good);
        }
    }

    @Test
    void passwordNeverAppearsInAudit() {
        loginFails("admin", "TopSecret-Wrong1");
        assertEquals(0, count("SELECT count(*) FROM audit_log WHERE details::text ILIKE '%TopSecret%'"));
    }
}
