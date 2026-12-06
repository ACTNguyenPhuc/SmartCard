package com.smartresident.db;

import com.smartresident.auth.AuthService;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Session;
import com.smartresident.testsupport.PgTestSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;

import static com.smartresident.testsupport.CardFixtures.count;
import static com.smartresident.testsupport.CardFixtures.scalarString;
import static org.junit.jupiter.api.Assertions.*;

@ExtendWith({PgTestSupport.class, PgTestSupport.ResetEach.class})
class DbTest {

    private static AppException code(ErrorCode c, Db.TxVoid w) {
        AppException e = assertThrows(AppException.class, () -> Db.txVoid(w));
        assertEquals(c, e.code(), e.getMessage());
        assertNotNull(e.correlationId());
        String m = e.getMessage().toLowerCase();
        for (String leak : new String[]{"select ", "insert ", "update ", "constraint", "violates", "relation", "postgres", "sqlstate", "ck_", "uq_"}) {
            assertFalse(m.contains(leak), "message lộ chi tiết kỹ thuật: " + e.getMessage());
        }
        return e;
    }

    @Test
    void txCommitsAndReturnsValue() {
        int n = Db.tx(c -> {
            try (var st = c.createStatement()) {
                st.executeUpdate("UPDATE app_setting SET setting_value='9' WHERE setting_key='auth.max_failed'");
            }
            return 42;
        });
        assertEquals(42, n);
        assertEquals("9", scalarString("SELECT setting_value FROM app_setting WHERE setting_key='auth.max_failed'"));
    }

    @Test
    void txRollsBackOnSqlError() {
        code(ErrorCode.VALIDATION_ERROR, c -> {
            try (var st = c.createStatement()) {
                st.executeUpdate("UPDATE app_setting SET setting_value='9' WHERE setting_key='auth.max_failed'");
                st.executeUpdate("UPDATE app_user SET status='XYZ' WHERE username='admin'");   // vi phạm CHECK
            }
        });
        assertEquals("5", scalarString("SELECT setting_value FROM app_setting WHERE setting_key='auth.max_failed'"));
    }

    @Test
    void txRollsBackOnRuntimeException() {
        assertThrows(IllegalStateException.class, () -> Db.txVoid(c -> {
            try (var st = c.createStatement()) {
                st.executeUpdate("UPDATE app_setting SET setting_value='9' WHERE setting_key='auth.max_failed'");
            }
            throw new IllegalStateException("boom");
        }));
        assertEquals("5", scalarString("SELECT setting_value FROM app_setting WHERE setting_key='auth.max_failed'"));
    }

    @Test
    void sqlStatesAreTranslated() {
        code(ErrorCode.CONFLICT, c -> c.createStatement().executeUpdate(
                "INSERT INTO app_user(username,password_hash,full_name) VALUES ('admin','x','y')"));               // 23505
        code(ErrorCode.VALIDATION_ERROR, c -> c.createStatement().executeUpdate(
                "INSERT INTO app_user(username,password_hash,full_name) VALUES ('u1',NULL,'y')"));                 // 23502
        code(ErrorCode.VALIDATION_ERROR, c -> c.createStatement().executeUpdate(
                "INSERT INTO app_user(username,password_hash,full_name,status) VALUES ('u2','x','y','NOPE')"));    // 23514
        code(ErrorCode.CONFLICT, c -> c.createStatement().executeUpdate(
                "INSERT INTO user_role(user_id, role_id) VALUES (gen_random_uuid(), gen_random_uuid())"));         // 23503
        code(ErrorCode.VALIDATION_ERROR, c -> c.createStatement().executeUpdate(
                "INSERT INTO app_user(username,password_hash,full_name) VALUES (repeat('a',80),'x','y')"));        // 22001
        code(ErrorCode.TRANSACTION_FAILED, c -> c.createStatement().executeQuery("SELECT * FROM bang_khong_ton_tai"));   // 42P01
    }

    @Test
    void connectionFailureIsConnectionError() {
        DbConfig good = Db.config();
        try {
            Db.configure(DbConfig.of("jdbc:postgresql://127.0.0.1:1/none", "postgres", ""));
            assertEquals(ErrorCode.DB_CONNECTION_ERROR, assertThrows(AppException.class, Db::open).code());
            assertEquals(ErrorCode.DB_CONNECTION_ERROR, assertThrows(AppException.class, () -> Db.tx(c -> 1)).code());
            assertFalse(Db.isOnline());
        } finally {
            Db.configure(good);
        }
        assertTrue(Db.isOnline());
    }

    @Test
    void isOnlineIsCachedBriefly() throws Exception {
        assertTrue(Db.isOnline());
        DbConfig good = Db.config();
        Db.configure(DbConfig.of("jdbc:postgresql://127.0.0.1:1/none", "postgres", ""));
        try {
            assertFalse(Db.isOnline());           // configure xóa cache
            Db.configure(good);
            assertTrue(Db.isOnline());
        } finally {
            Db.configure(good);
        }
    }

    @Test
    void dbConfigMergesSourcesAndMasksPassword(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("custom.properties");
        Files.writeString(f, "db.url=jdbc:postgresql://example:5433/abc\ndb.user=nguoi_dung\ndb.password=BiMat123\n", StandardCharsets.UTF_8);
        String old = System.getProperty("src.db");
        System.setProperty("src.db", f.toString());
        try {
            DbConfig c = DbConfig.load();
            assertEquals("jdbc:postgresql://example:5433/abc", c.url());
            assertEquals("nguoi_dung", c.user());
            assertEquals("BiMat123", c.password());
            assertFalse(c.toString().contains("BiMat123"));
        } finally {
            if (old == null) System.clearProperty("src.db"); else System.setProperty("src.db", old);
        }
        DbConfig def = DbConfig.load();
        assertEquals("jdbc:postgresql://localhost:5432/smart_resident", def.url());   // từ classpath /db.properties
        assertEquals("postgres", def.user());
    }

    @Test
    void migratorBuildsEmptyDatabase() throws SQLException {
        DbConfig good = Db.config();
        try {
            Db.configure(PgTestSupport.emptyDatabase());
            assertTrue(Migrator.isEmpty());
            Migrator.migrate();
            assertFalse(Migrator.isEmpty());
            assertEquals(ErrorCode.INVALID_STATE, assertThrows(AppException.class, Migrator::migrate).code());
            assertEquals(com.smartresident.security.Role.ADMIN,
                    new AuthService().login("admin", "Admin@123".toCharArray()).role());
            Session.end();
        } finally {
            Db.configure(good);
        }
    }

    @Test
    void pageHelpers() {
        Page<Integer> p = new Page<>(List.of(1, 2, 3), 25, 2, 10);
        assertEquals(3, p.totalPages());
        assertEquals(List.of("1", "2", "3"), p.map(String::valueOf).items());
        assertEquals(10, Page.offset(2, 10));
        assertEquals(0, Page.offset(0, 10));
        assertEquals(20, Page.clampSize(0));
        assertEquals(200, Page.clampSize(5000));
        assertTrue(Page.<String>empty(1, 10).isEmpty());
        assertEquals(1, Page.empty(1, 10).totalPages());
        assertEquals(0, count("SELECT 0"));
    }
}
