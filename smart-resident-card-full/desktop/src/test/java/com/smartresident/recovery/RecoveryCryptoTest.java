package com.smartresident.recovery;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import org.junit.jupiter.api.Test;

import javax.crypto.Cipher;
import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

/**
 * OAEP SHA-256 + MGF1-SHA256 nhãn rỗng: kiểm tra liên thông với bộ giải/mã OAEP viết tay (RSA thô + EME-OAEP theo RFC 8017),
 * tức cùng định dạng mà applet Java Card phải tạo/giải (RSA NOPAD + tự dựng OAEP).
 */
class RecoveryCryptoTest {

    private static KeyPair kp() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        return g.generateKeyPair();
    }

    @Test
    void javaEncryptedIsDecodableByRawRsaPlusHandWrittenOaep() throws Exception {
        KeyPair kp = kp();
        byte[] mk = RecoveryTestKit.random(32);
        byte[] w = RecoveryCrypto.encryptMk(kp.getPublic(), mk);
        assertEquals(256, w.length);

        Cipher raw = Cipher.getInstance("RSA/ECB/NoPadding");
        raw.init(Cipher.DECRYPT_MODE, kp.getPrivate());
        byte[] em = raw.doFinal(w);
        if (em.length < 256) { byte[] p = new byte[256]; System.arraycopy(em, 0, p, 256 - em.length, em.length); em = p; }
        assertArrayEquals(mk, oaepDecode(em));
    }

    @Test
    void handWrittenOaepIsDecryptedByJava() throws Exception {
        KeyPair kp = kp();
        byte[] mk = RecoveryTestKit.random(32);
        byte[] em = oaepEncode(mk, RecoveryTestKit.random(32));
        RSAPublicKey pub = (RSAPublicKey) kp.getPublic();
        byte[] c = new BigInteger(1, em).modPow(pub.getPublicExponent(), pub.getModulus()).toByteArray();
        byte[] w = new byte[256];
        if (c.length > 256) System.arraycopy(c, c.length - 256, w, 0, 256); else System.arraycopy(c, 0, w, 256 - c.length, c.length);
        assertArrayEquals(mk, RecoveryCrypto.decryptMk(kp.getPrivate(), w));
    }

    @Test
    void oaepIsRandomizedAndSha1VariantIsRejected() throws Exception {
        KeyPair kp = kp();
        byte[] mk = RecoveryTestKit.random(32);
        assertFalse(Arrays.equals(RecoveryCrypto.encryptMk(kp.getPublic(), mk), RecoveryCrypto.encryptMk(kp.getPublic(), mk)));

        Cipher sha1 = Cipher.getInstance("RSA/ECB/OAEPWithSHA-1AndMGF1Padding");
        sha1.init(Cipher.ENCRYPT_MODE, kp.getPublic());
        byte[] w1 = sha1.doFinal(mk);
        assertEquals(ErrorCode.RECOVERY_KEYSTORE_ERROR, assertThrows(AppException.class, () -> RecoveryCrypto.decryptMk(kp.getPrivate(), w1)).code());
    }

    @Test
    void wrongKeyTamperedAndWrongLengthFail() throws Exception {
        KeyPair a = kp(), b = kp();
        byte[] w = RecoveryCrypto.encryptMk(a.getPublic(), RecoveryTestKit.random(32));
        assertThrows(AppException.class, () -> RecoveryCrypto.decryptMk(b.getPrivate(), w));
        byte[] t = w.clone();
        t[100] ^= 1;
        assertThrows(AppException.class, () -> RecoveryCrypto.decryptMk(a.getPrivate(), t));
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class, () -> RecoveryCrypto.decryptMk(a.getPrivate(), new byte[255])).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class, () -> RecoveryCrypto.encryptMk(a.getPublic(), new byte[31])).code());
    }

    @Test
    void reEncryptMovesBetweenKeysAndRawFormatRoundTrips() throws Exception {
        KeyPair a = kp(), b = kp();
        byte[] mk = RecoveryTestKit.random(32);
        byte[] wa = RecoveryCrypto.encryptMk(a.getPublic(), mk);
        byte[] wb = RecoveryCrypto.reEncrypt(a.getPrivate(), b.getPublic(), wa);
        assertArrayEquals(mk, RecoveryCrypto.decryptMk(b.getPrivate(), wb));
        assertThrows(AppException.class, () -> RecoveryCrypto.decryptMk(a.getPrivate(), wb));

        byte[] raw = RecoveryCrypto.rawPublicKey(a.getPublic());
        assertEquals(259, raw.length);
        assertArrayEquals(a.getPublic().getEncoded(), RecoveryCrypto.fromRaw(raw).getEncoded());
        assertEquals(64, RecoveryCrypto.fingerprint(a.getPublic()).length());
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(raw),
                java.util.HexFormat.of().parseHex(RecoveryCrypto.fingerprint(a.getPublic())));
    }

    // ---- EME-OAEP (RFC 8017 7.1) viết tay, SHA-256 / MGF1-SHA-256, nhãn rỗng, k = 256 -------------

    private static byte[] mgf1(byte[] seed, int len) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] out = new byte[len];
        for (int c = 0, o = 0; o < len; c++) {
            md.update(seed);
            md.update(new byte[]{(byte) (c >> 24), (byte) (c >> 16), (byte) (c >> 8), (byte) c});
            byte[] h = md.digest();
            System.arraycopy(h, 0, out, o, Math.min(32, len - o));
            o += 32;
        }
        return out;
    }

    private static byte[] oaepDecode(byte[] em) throws Exception {
        assertEquals(256, em.length);
        assertEquals(0, em[0]);
        byte[] maskedSeed = Arrays.copyOfRange(em, 1, 33), maskedDb = Arrays.copyOfRange(em, 33, 256);
        byte[] seed = xor(maskedSeed, mgf1(maskedDb, 32));
        byte[] db = xor(maskedDb, mgf1(seed, 223));
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(new byte[0]), Arrays.copyOfRange(db, 0, 32), "lHash");
        int i = 32;
        while (db[i] == 0) i++;
        assertEquals(1, db[i], "ký tự phân cách 0x01");
        return Arrays.copyOfRange(db, i + 1, db.length);
    }

    private static byte[] oaepEncode(byte[] m, byte[] seed) throws Exception {
        byte[] db = new byte[223];
        System.arraycopy(MessageDigest.getInstance("SHA-256").digest(new byte[0]), 0, db, 0, 32);
        db[223 - m.length - 1] = 1;
        System.arraycopy(m, 0, db, 223 - m.length, m.length);
        byte[] maskedDb = xor(db, mgf1(seed, 223));
        byte[] maskedSeed = xor(seed, mgf1(maskedDb, 32));
        byte[] em = new byte[256];
        System.arraycopy(maskedSeed, 0, em, 1, 32);
        System.arraycopy(maskedDb, 0, em, 33, 223);
        return em;
    }

    private static byte[] xor(byte[] a, byte[] b) {
        byte[] r = new byte[a.length];
        for (int i = 0; i < a.length; i++) r[i] = (byte) (a[i] ^ b[i]);
        return r;
    }
}
