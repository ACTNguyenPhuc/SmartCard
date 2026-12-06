package com.smartresident.audit;

import com.smartresident.admin.AuditEntry;
import com.smartresident.admin.AuditFilter;
import com.smartresident.admin.AuditQueryService;
import com.smartresident.db.Db;
import com.smartresident.db.DbConfig;
import com.smartresident.db.Page;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Session;
import com.smartresident.testsupport.PgTestSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

import static com.smartresident.testsupport.CardFixtures.count;
import static com.smartresident.testsupport.CardFixtures.scalarString;
import static org.junit.jupiter.api.Assertions.*;

@ExtendWith({PgTestSupport.class, PgTestSupport.ResetEach.class})
class AuditServiceTest {

    private final AuditQueryService query = new AuditQueryService();

    private static Map<String, Object> details(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    @Test
    void logWritesActorFromSessionAndFiltersSecrets() {
        PgTestSupport.loginAdmin();
        Audit.log("TEST_ACTION", "TESTENT", "E-1", Audit.SUCCESS,
                details("pin", "123456", "password", "p@ss", "nonce", "00", "privateKey", "k", "note", "dấu \"nháy\"\nxuống dòng", "n", 5));
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='TEST_ACTION' AND actor_username='admin' "
                + "AND actor_id IS NOT NULL AND entity_type='TESTENT' AND entity_id='E-1' AND outcome='SUCCESS' AND correlation_id IS NOT NULL"));
        String json = scalarString("SELECT details::text FROM audit_log WHERE action='TEST_ACTION'");
        for (String bad : new String[]{"123456", "p@ss", "privateKey", "\"pin\"", "\"nonce\""}) assertFalse(json.contains(bad), json);
        assertEquals("dấu \"nháy\"\nxuống dòng", scalarString("SELECT details->>'note' FROM audit_log WHERE action='TEST_ACTION'"));
        assertEquals("5", scalarString("SELECT details->>'n' FROM audit_log WHERE action='TEST_ACTION'"));
    }

    @Test
    void logWithoutSessionHasNullActorAndAcceptsActorUsername() {
        Session.end();
        Audit.log("ANON_ACTION", "AUTH", "x", Audit.DENIED, details("actorUsername", "ai-do"));
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='ANON_ACTION' AND actor_id IS NULL AND actor_username='ai-do' AND outcome='DENIED'"));
    }

    @Test
    void sameTransactionVariantRollsBackWithTransaction() {
        PgTestSupport.loginAdmin();
        assertThrows(IllegalStateException.class, () -> Db.txVoid(c -> {
            Audit.log(c, "TX_ACTION", "T", "1", Audit.SUCCESS, details("a", 1));
            throw new IllegalStateException("rollback");
        }));
        assertEquals(0, count("SELECT count(*) FROM audit_log WHERE action='TX_ACTION'"));
        Db.txVoid(c -> Audit.log(c, "TX_ACTION", "T", "1", Audit.SUCCESS, details("a", 1)));
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='TX_ACTION'"));
    }

    @Test
    void failedBestEffortAuditInsideTransactionDoesNotPoisonTransaction() {
        PgTestSupport.loginAdmin();
        // outcome sai (vi phạm CHECK) -> insert lỗi, nhưng transaction vẫn tiếp tục và commit được
        assertDoesNotThrow(() -> Db.txVoid(c -> {
            Audit.log(c, "BAD_OUTCOME", "T", "1", "NOT_AN_OUTCOME", details());
            Audit.log(c, "AFTER_BAD", "T", "1", Audit.SUCCESS, details());
        }));
        assertEquals(0, count("SELECT count(*) FROM audit_log WHERE action='BAD_OUTCOME'"));
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='AFTER_BAD'"));
    }

    @Test
    void criticalFailsClosedButNormalDoesNot() {
        PgTestSupport.loginAdmin();
        assertDoesNotThrow(() -> Audit.log("X", "T", "1", "NOT_AN_OUTCOME", details()));
        AppException e = assertThrows(AppException.class, () -> Audit.logCritical("X", "T", "1", "NOT_AN_OUTCOME", details()));
        assertEquals(ErrorCode.TRANSACTION_FAILED, e.code());
        assertThrows(AppException.class, () -> Db.txVoid(c -> Audit.logCritical(c, "X", "T", "1", "NOT_AN_OUTCOME", details())));

        DbConfig good = Db.config();
        try {
            Db.configure(DbConfig.of("jdbc:postgresql://127.0.0.1:1/none", "postgres", ""));
            assertDoesNotThrow(() -> Audit.log("DOWN", "T", "1", Audit.SUCCESS, details()));
            assertEquals(ErrorCode.DB_CONNECTION_ERROR, assertThrows(AppException.class,
                    () -> Audit.logCritical("DOWN", "T", "1", Audit.SUCCESS, details())).code());
        } finally {
            Db.configure(good);
        }
    }

    @Test
    void auditLogIsImmutable() {
        PgTestSupport.loginAdmin();
        Audit.log("IMM", "T", "1", Audit.SUCCESS, details());
        assertThrows(AppException.class, () -> Db.txVoid(c -> c.createStatement().executeUpdate("UPDATE audit_log SET action='HACK'")));
        assertThrows(AppException.class, () -> Db.txVoid(c -> c.createStatement().executeUpdate("DELETE FROM audit_log")));
    }

    // ---- AuditQueryService ---------------------------------------------------------------------

    private void seedScopedEntries() {
        PgTestSupport.loginAdmin();
        Audit.log("CARD_BLOCKED", "CARD", "SRC-000101", Audit.SUCCESS, details());
        Audit.log("USER_CREATED", "USER", "abc", Audit.SUCCESS, details());
        Audit.log("CONFIG_CHANGED", "CONFIG", "k", Audit.SUCCESS, details());
        Audit.log("TRANSIENT", null, null, Audit.FAILURE, details());
    }

    @Test
    void adminSeesEverything() {
        seedScopedEntries();
        Page<AuditEntry> p = query.search(AuditFilter.none().withAction("USER_CREATED"), 1, 20);
        assertEquals(1, p.total());
        assertEquals("abc", p.items().get(0).entityId());
        assertNotNull(p.items().get(0).detailsJson());
        assertEquals(1, query.search(AuditFilter.none().withEntityType("CONFIG"), 1, 20).total());
        assertEquals(1, query.search(AuditFilter.none().withOutcome("failure").withAction("transient"), 1, 20).total());
        assertTrue(query.search(AuditFilter.none().withEntityType("AUTH"), 1, 5).total() > 0);   // LOGIN_SUCCESS vừa tạo
    }

    @Test
    void managerSeesOnlyNonAdministrativeEntities() {
        seedScopedEntries();
        Session.end();
        PgTestSupport.loginAs("manager", "Demo@123");
        assertEquals(1, query.search(AuditFilter.none().withAction("CARD_BLOCKED"), 1, 20).total());
        assertEquals(1, query.search(AuditFilter.none().withAction("TRANSIENT"), 1, 20).total(), "entity_type null được xem");
        assertEquals(0, query.search(AuditFilter.none().withAction("USER_CREATED"), 1, 20).total());
        assertEquals(0, query.search(AuditFilter.none().withEntityType("CONFIG"), 1, 20).total());
        Page<AuditEntry> all = query.search(AuditFilter.none(), 1, 200);
        for (AuditEntry e : all.items()) {
            assertNotNull(e.action());
            assertFalse(e.entityType() != null && java.util.List.of("USER", "CONFIG", "AUTH").contains(e.entityType()), e.action() + "/" + e.entityType());
        }
        long userId = Long.parseLong(scalarString("SELECT audit_id FROM audit_log WHERE action='USER_CREATED'"));
        long cardId = Long.parseLong(scalarString("SELECT audit_id FROM audit_log WHERE action='CARD_BLOCKED'"));
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(AppException.class, () -> query.get(userId)).code());
        assertEquals("CARD_BLOCKED", query.get(cardId).action());
        assertFalse(query.entityTypes().contains("USER"));
        assertTrue(query.entityTypes().contains("CARD"));
    }

    @Test
    void otherRolesAndAnonymousDenied() {
        Session.end();
        assertEquals(ErrorCode.AUTH_REQUIRED, assertThrows(AppException.class, () -> query.search(null, 1, 10)).code());
        PgTestSupport.loginAs("reception", "Demo@123");
        assertEquals(ErrorCode.PERMISSION_DENIED, assertThrows(AppException.class, () -> query.search(null, 1, 10)).code());
        assertEquals(ErrorCode.PERMISSION_DENIED, assertThrows(AppException.class, () -> query.get(1)).code());
    }

    @Test
    void filtersByActorTimeAndPaginates() {
        PgTestSupport.loginAdmin();
        for (int i = 0; i < 7; i++) Audit.log("PAGED", "CARD", "C-" + i, Audit.SUCCESS, details("i", i));
        AuditFilter f = AuditFilter.none().withAction("PAGED");
        Page<AuditEntry> p1 = query.search(f, 1, 3);
        Page<AuditEntry> p3 = query.search(f, 3, 3);
        assertEquals(7, p1.total());
        assertEquals(3, p1.items().size());
        assertEquals(1, p3.items().size());
        assertEquals(3, p1.totalPages());
        assertEquals("C-6", p1.items().get(0).entityId(), "mới nhất trước");
        assertEquals(7, query.search(f.withActor("DMI"), 1, 50).total());
        assertEquals(0, query.search(f.withActor("manager"), 1, 50).total());
        LocalDateTime now = LocalDateTime.now();
        assertEquals(7, query.search(f.withRange(now.minusMinutes(5), now.plusMinutes(5)), 1, 50).total());
        assertEquals(0, query.search(f.withRange(now.plusMinutes(5), null), 1, 50).total());
        assertEquals(0, query.search(f.withRange(null, now.minusMinutes(5)), 1, 50).total());
        assertEquals(1, query.search(f.withEntityId("c-3"), 1, 50).total());
        assertEquals(0, query.search(f.withEntityId("%"), 1, 50).total());
        assertTrue(query.actions().contains("PAGED"));
        assertEquals("{\"i\": 6}", query.get(p1.items().get(0).auditId()).detailsJson());
    }
}
