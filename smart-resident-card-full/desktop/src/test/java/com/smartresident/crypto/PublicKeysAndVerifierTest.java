package com.smartresident.crypto;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class PublicKeysAndVerifierTest {

    private static KeyPair kp;
    private static KeyPair other;

    @BeforeAll
    static void gen() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        kp = g.generateKeyPair();
        other = g.generateKeyPair();
    }

    static byte[] raw(KeyPair k) {
        ECPublicKey e = (ECPublicKey) k.getPublic();
        byte[] r = new byte[65];
        r[0] = 4;
        byte[] x = e.getW().getAffineX().toByteArray(), y = e.getW().getAffineY().toByteArray();
        System.arraycopy(x, Math.max(0, x.length - 32), r, 1 + 32 - Math.min(32, x.length), Math.min(32, x.length));
        System.arraycopy(y, Math.max(0, y.length - 32), r, 33 + 32 - Math.min(32, y.length), Math.min(32, y.length));
        return r;
    }

    static byte[] sign(KeyPair k, byte[] data) throws Exception {
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initSign(k.getPrivate());
        s.update(data);
        return s.sign();
    }

    @Test
    void rawToSpkiMatchesJcaEncoding() {
        assertArrayEquals(kp.getPublic().getEncoded(), PublicKeys.rawPointToSpki(raw(kp)));
        assertArrayEquals(raw(kp), PublicKeys.spkiToRawPoint(kp.getPublic().getEncoded()));
        assertEquals(kp.getPublic(), PublicKeys.fromSpki(kp.getPublic().getEncoded()));
    }

    @Test
    void invalidPointsRejected() {
        byte[] r = raw(kp);
        byte[] off = r.clone();
        off[64] ^= 1; // điểm không còn trên đường cong
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class, () -> PublicKeys.rawPointToSpki(off)).code());
        byte[] compressed = Arrays.copyOf(r, 33);
        assertThrows(AppException.class, () -> PublicKeys.rawPointToSpki(compressed));
        byte[] prefix = r.clone(); prefix[0] = 0x02;
        assertThrows(AppException.class, () -> PublicKeys.rawPointToSpki(prefix));
        assertThrows(AppException.class, () -> PublicKeys.rawPointToSpki(null));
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
        byte[] spki = PublicKeys.rawPointToSpki(raw(kp));
        byte[] payload = new CanonicalPayload().setOperation(Operation.PAYMENT).setAmountMinor(100_000).setCurrency("VND").build();
        byte[] sig = sign(kp, payload);
        assertTrue(SignatureVerifier.verify(spki, payload, sig));

        byte[] tampered = payload.clone();
        tampered[tampered.length - 1] ^= 1;
        assertFalse(SignatureVerifier.verify(spki, tampered, sig), "AT-09: sửa payload -> verify thất bại");

        byte[] badSig = sig.clone();
        badSig[badSig.length - 1] ^= 1;
        assertFalse(SignatureVerifier.verify(spki, payload, badSig));
        assertFalse(SignatureVerifier.verify(PublicKeys.rawPointToSpki(raw(other)), payload, sig));
    }

    @Test
    void verifierNeverThrows() {
        byte[] spki = PublicKeys.rawPointToSpki(raw(kp));
        assertFalse(SignatureVerifier.verify(null, new byte[1], new byte[70]));
        assertFalse(SignatureVerifier.verify(spki, null, new byte[70]));
        assertFalse(SignatureVerifier.verify(spki, new byte[1], null));
        assertFalse(SignatureVerifier.verify(new byte[] {1, 2}, new byte[1], new byte[70]));
        assertFalse(SignatureVerifier.verify(spki, new byte[1], new byte[0]));
        assertFalse(SignatureVerifier.verify(spki, new byte[1], new byte[70]));
        byte[] garbage = new byte[70];
        garbage[0] = 0x30; garbage[1] = 0x44;
        assertFalse(SignatureVerifier.verify(spki, new byte[1], garbage));
        assertFalse(SignatureVerifier.verify(spki, new byte[1], new byte[500]));
    }
}
