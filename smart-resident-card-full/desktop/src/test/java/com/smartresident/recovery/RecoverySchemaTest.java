package com.smartresident.recovery;

import com.smartresident.db.Migrator;
import com.smartresident.security.Permission;
import com.smartresident.security.Role;
import com.smartresident.testsupport.PgTestSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;

import static com.smartresident.testsupport.CardFixtures.count;
import static com.smartresident.testsupport.CardFixtures.exec;
import static com.smartresident.testsupport.CardFixtures.scalarString;
import static org.junit.jupiter.api.Assertions.*;

/** Cấu trúc DB v2: role RESIDENT, cột mới, bảng khôi phục, ràng buộc, seed, tính idempotent của schema.sql. */
@ExtendWith({PgTestSupport.class, PgTestSupport.ResetEach.class})
class RecoverySchemaTest {

    @Test
    void roleAndPermissionRowsMatchEnums() {
        assertEquals(Role.values().length, count("SELECT count(*) FROM app_role"));
        assertEquals(1, count("SELECT count(*) FROM app_role WHERE role_code = 'RESIDENT'"));
        assertEquals(Permission.values().length, count("SELECT count(*) FROM permission"));
        long pairs = 0;
        for (Permission p : Permission.values()) pairs += p.roles().size();
        assertEquals(pairs, count("SELECT count(*) FROM role_permission"));
        assertEquals(1, count("SELECT count(*) FROM role_permission rp JOIN app_role r USING (role_id) WHERE r.role_code = 'RESIDENT'"));
        assertEquals(1, count("SELECT count(*) FROM role_permission rp JOIN app_role r USING (role_id) JOIN permission p USING (permission_id) "
                + "WHERE r.role_code = 'RESIDENT' AND p.permission_code = 'CARD_SELF'"));
    }

    @Test
    void v2SettingsAreSeeded() {
        String[][] expected = {
                {"card.algorithm_profile", "RSA2048-PSS-SHA256"}, {"card.default_pin", "123456"},
                {"card.kdf_iterations", "50000"}, {"card.kdf_iterations_min", "20000"},
                {"card.puk_min_len", "8"}, {"card.puk_max_len", "16"},
                {"card.recovery.store_path", ""}, {"recovery.request_ttl_days", "7"}};
        for (String[] e : expected) assertEquals(e[1], scalarString("SELECT setting_value FROM app_setting WHERE setting_key = ?", e[0]), e[0]);
    }

    @Test
    void demoResidentAccountIsLinked() {
        assertEquals("CD-0001", scalarString("SELECT r.resident_code FROM app_user u JOIN resident r USING (resident_id) WHERE u.username = 'resident01'"));
        assertEquals("f", scalarString("SELECT must_change_password::text FROM app_user WHERE username = 'resident01'").substring(0, 1));
        assertEquals("RESIDENT", scalarString("SELECT r.role_code FROM user_role ur JOIN app_user u USING (user_id) JOIN app_role r USING (role_id) WHERE u.username = 'resident01'"));
        assertEquals(1, count("SELECT count(*) FROM user_role_history h JOIN app_user u USING (user_id) WHERE u.username='resident01' AND h.action='GRANTED'"));
        assertEquals("RSA2048-PSS-SHA256", scalarString("SELECT column_default FROM information_schema.columns WHERE table_name='card_key' AND column_name='algorithm'")
                .replace("'", "").replace("::character varying", ""));
        assertNotNull(scalarString("SELECT 1 FROM information_schema.columns WHERE table_name='resident_card' AND column_name='pin_changed_at'"));
        assertEquals(0, count("SELECT count(*) FROM resident_card WHERE pin_changed_at IS NOT NULL"));
    }

    @Test
    void residentLinkIsUniqueAndRoleCheckAllowsOnlyKnownRoles() {
        UUID r = UUID.fromString(scalarString("SELECT resident_id FROM resident WHERE resident_code='CD-0001'"));
        assertSqlState("23505", "INSERT INTO app_user(username, password_hash, full_name, resident_id) VALUES ('dup-link','x','Dup',?)", r);
        assertSqlState("23514", "INSERT INTO app_role(role_code, role_name) VALUES ('HACKER','x')");
    }

    @Test
    void recoveryTableConstraints() {
        // khóa ACTIVE duy nhất
        exec("INSERT INTO recovery_key(alias, public_key, fingerprint) VALUES ('k1', '\\x01', 'f1')");
        assertSqlState("23505", "INSERT INTO recovery_key(alias, public_key, fingerprint) VALUES ('k2', '\\x01', 'f2')");
        assertSqlState("23514", "INSERT INTO recovery_key(alias, public_key, fingerprint, status) VALUES ('k3', '\\x01', 'f3', 'WEIRD')");
        exec("UPDATE recovery_key SET status = 'RETIRED' WHERE alias = 'k1'");
        exec("INSERT INTO recovery_key(alias, public_key, fingerprint) VALUES ('k2', '\\x01', 'f2')");

        UUID card = UUID.fromString(scalarString("SELECT card_id FROM resident_card WHERE card_number = 'SRC-000101'"));
        UUID key = UUID.fromString(scalarString("SELECT recovery_key_id FROM recovery_key WHERE alias = 'k2'"));
        // độ dài bản mã
        assertSqlState("23514", "INSERT INTO card_key_escrow(card_id, recovery_key_id, w_recovery, w_dek) VALUES (?,?,decode(repeat('00',255),'hex'),decode(repeat('00',60),'hex'))", card, key);
        assertSqlState("23514", "INSERT INTO card_key_escrow(card_id, recovery_key_id, w_recovery, w_dek) VALUES (?,?,decode(repeat('00',256),'hex'),decode(repeat('00',59),'hex'))", card, key);
        exec("INSERT INTO card_key_escrow(card_id, recovery_key_id, w_recovery, w_dek) VALUES (?,?,decode(repeat('00',256),'hex'),decode(repeat('00',60),'hex'))", card, key);
        assertSqlState("23505", "INSERT INTO card_key_escrow(card_id, recovery_key_id, w_recovery, w_dek) VALUES (?,?,decode(repeat('01',256),'hex'),decode(repeat('01',60),'hex'))", card, key);
        // sao lưu: tag 8 B, loại 1/2
        assertSqlState("23514", "INSERT INTO card_data_backup(card_id, obj_type, len, tag8, raw) VALUES (?,1,10,decode('0011','hex'),decode('00','hex'))", card);
        assertSqlState("23514", "INSERT INTO card_data_backup(card_id, obj_type, len, tag8, raw) VALUES (?,3,10,decode(repeat('00',8),'hex'),decode('00','hex'))", card);
        exec("INSERT INTO card_data_backup(card_id, obj_type, len, tag8, raw) VALUES (?,1,10,decode(repeat('00',8),'hex'),decode('00','hex'))", card);
        assertSqlState("23505", "INSERT INTO card_data_backup(card_id, obj_type, len, tag8, raw) VALUES (?,1,10,decode(repeat('00',8),'hex'),decode('00','hex'))", card);
        // yêu cầu: bắt buộc xác minh danh tính, TTL hợp lệ, một yêu cầu mở / thẻ
        UUID res = UUID.fromString(scalarString("SELECT resident_id FROM resident_card WHERE card_id = ?", card));
        UUID admin = UUID.fromString(scalarString("SELECT user_id FROM app_user WHERE username='admin'"));
        String ins = "INSERT INTO recovery_request(card_id, resident_id, reason, identity_verified, identity_note, requested_by, expires_at) VALUES (?,?,?,?,?,?, now() + interval '1 day')";
        assertSqlState("23514", ins, card, res, "lý do", false, "ghi chú", admin);
        assertSqlState("23514", ins, card, res, "lý do", true, " ", admin);
        exec(ins, card, res, "lý do", true, "ghi chú", admin);
        assertSqlState("23505", ins, card, res, "lý do 2", true, "ghi chú", admin);
        assertTrue(scalarString("SELECT request_code FROM recovery_request").matches("RR-\\d{4,}"));
    }

    @Test
    void schemaAndResetAreIdempotentOnPopulatedDatabase() throws Exception {
        String sql = Files.readString(Path.of("../database/schema.sql"), StandardCharsets.UTF_8);
        try (Connection c = PgTestSupport.connection()) {
            c.setAutoCommit(false);
            Migrator.runScript(c, sql);   // lần 2 trên DB đã có dữ liệu: không lỗi
            Migrator.runScript(c, sql);
            c.commit();
        }
        assertEquals(1, count("SELECT count(*) FROM app_role WHERE role_code = 'RESIDENT'"));
    }

    @Test
    void upgradesLegacyDatabaseWithoutV2Columns() throws Exception {
        // mô phỏng DB tạo trước v2: bỏ cột/ràng buộc mới rồi chạy lại schema.sql
        try (Connection c = PgTestSupport.connection(); var st = c.createStatement()) {
            st.execute("DROP INDEX IF EXISTS uq_app_user_resident");
            st.execute("ALTER TABLE app_user DROP CONSTRAINT fk_app_user_resident");
            st.execute("ALTER TABLE app_user DROP COLUMN resident_id, DROP COLUMN must_change_password");
            st.execute("ALTER TABLE resident_card DROP COLUMN pin_changed_at");
        }
        String sql = Files.readString(Path.of("../database/schema.sql"), StandardCharsets.UTF_8);
        try (Connection c = PgTestSupport.connection()) { Migrator.runScript(c, sql); }
        assertNotNull(scalarString("SELECT 1 FROM information_schema.columns WHERE table_name='app_user' AND column_name='resident_id'"));
        assertNotNull(scalarString("SELECT 1 FROM information_schema.columns WHERE table_name='app_user' AND column_name='must_change_password'"));
        assertNotNull(scalarString("SELECT 1 FROM information_schema.columns WHERE table_name='resident_card' AND column_name='pin_changed_at'"));
        assertEquals(1, count("SELECT count(*) FROM pg_indexes WHERE indexname = 'uq_app_user_resident'"));
    }

    private static void assertSqlState(String state, String sql, Object... args) {
        SQLException e = assertThrows(SQLException.class, () -> {
            try (Connection c = PgTestSupport.connection(); PreparedStatement ps = c.prepareStatement(sql)) {
                for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
                ps.executeUpdate();
            }
        }, sql);
        assertEquals(state, e.getSQLState(), e.getMessage());
    }
}
