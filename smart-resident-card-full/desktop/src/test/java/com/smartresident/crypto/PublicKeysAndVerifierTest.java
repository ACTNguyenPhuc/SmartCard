package com.smartresident.crypto;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class PublicKeysAndVerifierTest {

    private static KeyPair kp;
    private static KeyPair other;

    @BeforeAll
    static void gen() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        kp = g.generateKeyPair();
        other = g.generateKeyPair();
    }

    static byte[] raw(KeyPair k) {
        RSAPublicKey e = (RSAPublicKey) k.getPublic();
        byte[] r = new byte[PublicKeys.RAW_LEN];
        byte[] m = e.getModulus().toByteArray(), x = e.getPublicExponent().toByteArray();
        System.arraycopy(m, Math.max(0, m.length - 256), r, 256 - Math.min(256, m.length), Math.min(256, m.length));
        System.arraycopy(x, Math.max(0, x.length - 3), r, 259 - Math.min(3, x.length), Math.min(3, x.length));
        return r;
    }

    /** Chữ ký RSASSA-PSS như thẻ: SHA-256, MGF1-SHA-256, salt 32. */
    static byte[] sign(KeyPair k, byte[] data) throws Exception {
        Signature s = Signature.getInstance("RSASSA-PSS");
        s.setParameter(PublicKeys.pssParameters());
        s.initSign(k.getPrivate());
        s.update(data);
        return s.sign();
    }

    @Test
    void rawToSpkiMatchesJcaEncoding() {
        assertArrayEquals(kp.getPublic().getEncoded(), PublicKeys.rawToSpki(raw(kp)));
        assertArrayEquals(raw(kp), PublicKeys.spkiToRaw(kp.getPublic().getEncoded()));
        assertEquals(kp.getPublic(), PublicKeys.fromSpki(kp.getPublic().getEncoded()));
    }

    @Test
    void invalidKeysRejected() {
        byte[] r = raw(kp);
        assertThrows(AppException.class, () -> PublicKeys.rawToSpki(Arrays.copyOf(r, 65)));
        assertThrows(AppException.class, () -> PublicKeys.rawToSpki(Arrays.copyOf(r, 258)));
        byte[] zeroMod = r.clone();
        Arrays.fill(zeroMod, 0, 256, (byte) 0);   // modulus 0 không hợp lệ
        assertThrows(AppException.class, () -> PublicKeys.rawToSpki(zeroMod));
        byte[] evenMod = r.clone();
        evenMod[255] &= (byte) 0xFE;              // modulus chẵn không phải RSA
        assertThrows(AppException.class, () -> PublicKeys.rawToSpki(evenMod));
        assertThrows(AppException.class, () -> PublicKeys.rawToSpki(null));
        assertThrows(AppException.class, () -> PublicKeys.fromSpki(new byte[] {1, 2, 3}));
        assertThrows(AppException.class, () -> PublicKeys.fromSpki(null));
    }

    @Test
    void fingerprintAndFormatting() throws Exception {
        byte[] r = raw(kp);
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(r), PublicKeys.fingerprint(r));
        assertEquals("04 A3 9F", PublicKeys.format(new byte[] {0x04, (byte) 0xA3, (byte) 0x9F}));
        assertEquals("04A39F", PublicKeys.hex(new byte[] {0x04, (byte) 0xA3, (byte) 0x9F}));
        assertArrayEquals(new byte[] {0x04, (byte) 0xA3}, PublicKeys.parseHex("04 a3"));
        assertThrows(AppException.class, () -> PublicKeys.parseHex("zz"));
        assertThrows(AppException.class, () -> PublicKeys.fingerprint(new byte[10]));
    }

    @Test
    void verifierAcceptsValidAndRejectsTampering() throws Exception {
        byte[] spki = PublicKeys.rawToSpki(raw(kp));
        byte[] payload = new CanonicalPayload().setOperation(Operation.PAYMENT).setAmountMinor(100_000).setCurrency("VND").build();
        byte[] sig = sign(kp, payload);
        assertTrue(SignatureVerifier.verify(spki, payload, sig));

        byte[] tampered = payload.clone();
        tampered[tampered.length - 1] ^= 1;
        assertFalse(SignatureVerifier.verify(spki, tampered, sig), "AT-09: sửa payload -> verify thất bại");

        byte[] badSig = sig.clone();
        badSig[badSig.length - 1] ^= 1;
        assertFalse(SignatureVerifier.verify(spki, payload, badSig));
        assertFalse(SignatureVerifier.verify(PublicKeys.rawToSpki(raw(other)), payload, sig));
    }

    @Test
    void verifierIsRsaPssNotPkcs1() throws Exception {
        byte[] spki = PublicKeys.rawToSpki(raw(kp));
        byte[] payload = new CanonicalPayload().setOperation(Operation.CARD_AUTH).build();
        // chữ ký PKCS#1 v1.5 (v1) KHÔNG còn được chấp nhận
        Signature p1 = Signature.getInstance("SHA256withRSA");
        p1.initSign(kp.getPrivate());
        p1.update(payload);
        assertFalse(SignatureVerifier.verify(spki, payload, p1.sign()));
        // PSS với salt khác 32 hoặc băm khác bị từ chối
        Signature s20 = Signature.getInstance("RSASSA-PSS");
        s20.setParameter(new java.security.spec.PSSParameterSpec("SHA-256", "MGF1", java.security.spec.MGF1ParameterSpec.SHA256, 20, 1));
        s20.initSign(kp.getPrivate());
        s20.update(payload);
        assertFalse(SignatureVerifier.verify(spki, payload, s20.sign()));
        Signature s1 = Signature.getInstance("RSASSA-PSS");
        s1.setParameter(new java.security.spec.PSSParameterSpec("SHA-1", "MGF1", java.security.spec.MGF1ParameterSpec.SHA1, 32, 1));
        s1.initSign(kp.getPrivate());
        s1.update(payload);
        assertFalse(SignatureVerifier.verify(spki, payload, s1.sign()));
        // đúng tham số: hợp lệ, và hai lần ký (salt ngẫu nhiên) cho hai chữ ký khác nhau đều hợp lệ
        byte[] a = sign(kp, payload);
        byte[] b = sign(kp, payload);
        assertFalse(Arrays.equals(a, b));
        assertTrue(SignatureVerifier.verify(spki, payload, a));
        assertTrue(SignatureVerifier.verify(spki, payload, b));
        assertEquals("RSA2048-PSS-SHA256", PublicKeys.ALGORITHM);
    }

    @Test
    void verifierNeverThrows() {
        byte[] spki = PublicKeys.rawToSpki(raw(kp));
        assertFalse(SignatureVerifier.verify(null, new byte[1], new byte[256]));
        assertFalse(SignatureVerifier.verify(spki, null, new byte[256]));
        assertFalse(SignatureVerifier.verify(spki, new byte[1], null));
        assertFalse(SignatureVerifier.verify(new byte[] {1, 2}, new byte[1], new byte[256]));
        assertFalse(SignatureVerifier.verify(spki, new byte[1], new byte[0]));
        assertFalse(SignatureVerifier.verify(spki, new byte[1], new byte[256]));
        byte[] garbage = new byte[256];
        garbage[0] = 0x30; garbage[1] = 0x44;
        assertFalse(SignatureVerifier.verify(spki, new byte[1], garbage));
        assertFalse(SignatureVerifier.verify(spki, new byte[1], new byte[500]));
    }
}
