package com.smartresident.testsupport;

import com.smartresident.crypto.PublicKeys;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

/**
 * Dữ liệu thẻ cho test: tạo cư dân + thẻ + khóa công khai (cặp khóa EC P-256 sinh bằng JCA, thay cho thẻ thật) trực tiếp
 * trong DB test hiện tại (xem {@link PgTestSupport}).
 */
public final class CardFixtures {
    private CardFixtures() {}

    /** keyPair: private key để TEST tự ký thay cho chip. */
    public record TestCard(UUID residentId, UUID cardId, UUID keyId, String cardNumber, KeyPair keyPair,
                           byte[] rawPoint, byte[] spki) {}

    public static KeyPair newKeyPair() {
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
            g.initialize(new ECGenParameterSpec("secp256r1"));
            return g.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Điểm không nén 65 byte của khóa công khai. */
    public static byte[] rawPoint(KeyPair kp) {
        ECPublicKey e = (ECPublicKey) kp.getPublic();
        byte[] r = new byte[65];
        r[0] = 4;
        copy(e.getW().getAffineX().toByteArray(), r, 1);
        copy(e.getW().getAffineY().toByteArray(), r, 33);
        return r;
    }

    private static void copy(byte[] b, byte[] dst, int off) {
        int src = Math.max(0, b.length - 32);
        int len = b.length - src;
        System.arraycopy(b, src, dst, off + 32 - len, len);
    }

    /** Chữ ký DER SHA256withECDSA như thẻ trả về. */
    public static byte[] sign(KeyPair kp, byte[] payload) {
        try {
            Signature s = Signature.getInstance("SHA256withECDSA");
            s.initSign(kp.getPrivate());
            s.update(payload);
            return s.sign();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Thẻ ACTIVE với key ACTIVE. */
    public static TestCard activeCard() { return createCard("ACTIVE", "ACTIVE"); }

    public static TestCard createCard(String cardStatus, String keyStatus) {
        KeyPair kp = newKeyPair();
        byte[] raw = rawPoint(kp);
        byte[] spki = PublicKeys.rawPointToSpki(raw);
        String fp = PublicKeys.hex(PublicKeys.fingerprint(raw)).toLowerCase();
        try (Connection c = PgTestSupport.connection()) {
            UUID resident = one(c, "INSERT INTO resident(full_name) VALUES ('Cư dân kiểm thử') RETURNING resident_id");
            UUID card;
            String number;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO resident_card(resident_id, status) VALUES (?, ?) RETURNING card_id, card_number")) {
                ps.setObject(1, resident);
                ps.setString(2, cardStatus);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    card = rs.getObject(1, UUID.class);
                    number = rs.getString(2);
                }
            }
            UUID key;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO card_key(card_id, public_key, fingerprint, status) VALUES (?,?,?,?) RETURNING key_id")) {
                ps.setObject(1, card);
                ps.setBytes(2, spki);
                ps.setString(3, fp);
                ps.setString(4, keyStatus);
                try (ResultSet rs = ps.executeQuery()) { rs.next(); key = rs.getObject(1, UUID.class); }
            }
            return new TestCard(resident, card, key, number, kp, raw, spki);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Đăng ký thẻ thật/ảo (public key 65 byte từ thẻ) vào DB: resident + resident_card ACTIVE + card_key ACTIVE. */
    public static TestCard registerCard(UUID cardId, UUID keyId, byte[] rawPoint) {
        byte[] spki = PublicKeys.rawPointToSpki(rawPoint);
        String fp = PublicKeys.hex(PublicKeys.fingerprint(rawPoint)).toLowerCase();
        try (Connection c = PgTestSupport.connection()) {
            UUID resident = one(c, "INSERT INTO resident(full_name) VALUES ('Cư dân thẻ ảo') RETURNING resident_id");
            String number;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO resident_card(card_id, resident_id, status) VALUES (?,?,'ACTIVE') RETURNING card_number")) {
                ps.setObject(1, cardId);
                ps.setObject(2, resident);
                try (ResultSet rs = ps.executeQuery()) { rs.next(); number = rs.getString(1); }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO card_key(key_id, card_id, public_key, fingerprint, status) VALUES (?,?,?,?,'ACTIVE')")) {
                ps.setObject(1, keyId);
                ps.setObject(2, cardId);
                ps.setBytes(3, spki);
                ps.setString(4, fp);
                ps.executeUpdate();
            }
            return new TestCard(resident, cardId, keyId, number, null, rawPoint, spki);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public static void exec(String sql, Object... args) {
        try (Connection c = PgTestSupport.connection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String scalarString(String sql, Object... args) {
        try (Connection c = PgTestSupport.connection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getString(1) : null; }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public static long count(String sql, Object... args) {
        String s = scalarString(sql, args);
        return s == null ? 0 : Long.parseLong(s);
    }

    private static UUID one(Connection c, String sql) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getObject(1, UUID.class);
        }
    }
}
