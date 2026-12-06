package com.smartresident.admin;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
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
class ConfigServiceTest {

    private final ConfigService cfg = new ConfigService();

    @BeforeEach
    void admin() { PgTestSupport.loginAdmin(); }

    private static void invalid(Runnable r) {
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class, r::run).code());
    }

    @Test
    void readersWithDefaultsNeedNoPermission() {
        Session.end();
        assertEquals(5, cfg.getInt("auth.max_failed", 99));
        assertEquals(60L, cfg.getLong("card.challenge_ttl_seconds", 1));
        assertEquals("VND", cfg.getString("wallet.currency", "x"));
        assertFalse(cfg.getBoolean("booking.requires_pin", true));
        assertEquals(7, cfg.getInt("khong.ton.tai", 7));
        assertEquals("def", cfg.getString("khong.ton.tai", "def"));
        assertTrue(cfg.getBoolean("khong.ton.tai", true));
        assertEquals(42, cfg.getInt("wallet.currency", 42), "không phải số -> mặc định");
    }

    @Test
    void listAndGetNeedConfigManage() {
        assertTrue(cfg.list().size() >= 18);
        assertEquals("AUTH", cfg.get("auth.max_failed").category());
        Session.end();
        PgTestSupport.loginAs("manager", "Demo@123");
        assertEquals(ErrorCode.PERMISSION_DENIED, assertThrows(AppException.class, cfg::list).code());
        assertEquals(ErrorCode.PERMISSION_DENIED, assertThrows(AppException.class, () -> cfg.set("auth.max_failed", "3")).code());
    }

    @Test
    void setValidatesByTypeAndRange() {
        invalid(() -> cfg.set("auth.max_failed", "abc"));
        invalid(() -> cfg.set("auth.max_failed", "0"));
        invalid(() -> cfg.set("auth.max_failed", "21"));
        invalid(() -> cfg.set("auth.max_failed", ""));
        invalid(() -> cfg.set("card.challenge_ttl_seconds", "5"));
        invalid(() -> cfg.set("card.challenge_ttl_seconds", "1000"));
        invalid(() -> cfg.set("booking.requires_pin", "maybe"));
        invalid(() -> cfg.set("booking.default_status", "DONE"));
        invalid(() -> cfg.set("wallet.currency", "  "));
        invalid(() -> cfg.set("wallet.max_topup_amount", "1.5"));
        assertEquals("5", cfg.get("auth.max_failed").value());
        assertEquals(0, count("SELECT count(*) FROM audit_log WHERE action='CONFIG_CHANGED'"));
    }

    @Test
    void setUpdatesAuditsAndInvalidatesCache() {
        assertEquals(5, cfg.getInt("auth.max_failed", 0));   // nạp cache
        ConfigService.Setting s = cfg.set("auth.max_failed", " 3 ");
        assertEquals("3", s.value());
        assertEquals("admin", s.updatedBy());
        assertEquals(3, cfg.getInt("auth.max_failed", 0));
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='CONFIG_CHANGED' AND entity_type='CONFIG' "
                + "AND entity_id='auth.max_failed' AND details->>'old'='5' AND details->>'new'='3' AND actor_username='admin'"));
        assertEquals("pending", cfg.set("booking.default_status", "pending").value().toLowerCase());
        assertEquals("true", cfg.set("booking.requires_pin", "TRUE").value());
        assertEquals("VND", cfg.set("wallet.currency", "VND").value());
    }

    @Test
    void unknownKeyNotFoundButKnownMissingKeyCanBeCreated() {
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(AppException.class, () -> cfg.set("khong.co.khoa", "1")).code());
        exec("DELETE FROM app_setting WHERE setting_key = 'card.apdu_timeout_ms'");
        assertEquals("3000", cfg.set("card.apdu_timeout_ms", "3000").value());
        assertEquals("3000", scalarString("SELECT setting_value FROM app_setting WHERE setting_key='card.apdu_timeout_ms'"));
    }
}
