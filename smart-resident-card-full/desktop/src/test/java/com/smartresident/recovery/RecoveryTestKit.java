package com.smartresident.recovery;

import com.smartresident.db.Db;
import com.smartresident.security.Session;
import com.smartresident.testsupport.PgTestSupport;

import java.nio.file.Path;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

/** Dữ liệu dựng sẵn cho test khôi phục (tự chứa: không phụ thuộc CardFixtures của module thẻ). */
final class RecoveryTestKit {
    private RecoveryTestKit() {}

    static final String PASS = "Correct-Horse-12";
    private static final SecureRandom RNG = new SecureRandom();

    static char[] pass() { return PASS.toCharArray(); }

    static byte[] random(int n) { byte[] b = new byte[n]; RNG.nextBytes(b); return b; }

    static RecoveryKeyStore store(Path dir) { return new RecoveryKeyStore(dir.resolve("recovery.p12")); }

    /** Một thẻ có ký quỹ: MK thật (để đối chiếu sau khi khôi phục). */
    record CardWithEscrow(UUID residentId, UUID cardId, String cardNumber, byte[] mk, byte[] wDek, UUID escrowId) {}

    static UUID newResident(String name) {
        try (Connection c = PgTestSupport.connection();
             PreparedStatement ps = c.prepareStatement("INSERT INTO resident(full_name) VALUES (?) RETURNING resident_id")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return rs.getObject(1, UUID.class); }
        } catch (SQLException e) { throw new IllegalStateException(e); }
    }

    /** Thẻ cho cư dân; status mặc định ACTIVE. Trả {cardId} (số thẻ lấy bằng {@link #cardNumber}). */
    static UUID newCard(UUID residentId, String status) {
        try (Connection c = PgTestSupport.connection();
             PreparedStatement ps = c.prepareStatement("INSERT INTO resident_card(resident_id, status) VALUES (?, ?) RETURNING card_id")) {
            ps.setObject(1, residentId);
            ps.setString(2, status);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return rs.getObject(1, UUID.class); }
        } catch (SQLException e) { throw new IllegalStateException(e); }
    }

    static String cardNumber(UUID cardId) {
        return com.smartresident.testsupport.CardFixtures.scalarString("SELECT card_number FROM resident_card WHERE card_id = ?", cardId);
    }

    /**
     * Thẻ + ký quỹ dưới khóa Recovery ACTIVE hiện tại: sinh MK ngẫu nhiên, W_recovery = OAEP(RecoveryPub, MK), W_DEK ngẫu nhiên 60 B.
     * Phải đang đăng nhập với quyền CARD_ISSUE (admin).
     */
    static CardWithEscrow cardWithEscrow(RecoveryKeyService keys, String name, String cardStatus) {
        UUID resident = newResident(name);
        UUID card = newCard(resident, cardStatus);
        return escrowFor(keys, resident, card);
    }

    static CardWithEscrow escrowFor(RecoveryKeyService keys, UUID resident, UUID card) {
        RecoveryKeyService.ActiveKey k = keys.activeKey();
        byte[] mk = random(32);
        byte[] wDek = random(60);
        byte[] w = RecoveryCrypto.encryptMk(RecoveryCrypto.fromRaw(k.publicKeyRaw()), mk);
        UUID esc = Db.tx(c -> new EscrowService().saveEscrow(c, card, k.keyId(), w, wDek));
        return new CardWithEscrow(resident, card, cardNumber(card), mk, wDek, esc);
    }

    /** Đăng nhập admin, tạo khóa Recovery đầu tiên trong kho cho sẵn. */
    static RecoveryKeyService adminWithKey(RecoveryKeyStore store) {
        PgTestSupport.loginAdmin();
        RecoveryKeyService keys = new RecoveryKeyService(store);
        keys.generateFirstKey(pass());
        return keys;
    }

    /** Tạo admin thứ hai (để maker-checker giữa hai ADMIN); trả username. */
    static String secondAdmin() {
        new com.smartresident.admin.UserService().create("admin2", "Quản trị viên 2", null, null,
                com.smartresident.security.Role.ADMIN, "Admin2@12345".toCharArray());
        return "admin2";
    }

    static void as(String username, String password) {
        Session.end();
        PgTestSupport.loginAs(username, password);
    }
}
