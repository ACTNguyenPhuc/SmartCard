package com.smartresident.testsupport;

import com.smartresident.card.Apdu;
import com.smartresident.card.CardService;
import com.smartresident.card.ObjectBackup;
import com.smartresident.crypto.PublicKeys;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.MGF1ParameterSpec;
import java.util.Arrays;
import java.util.UUID;

/**
 * Tiện ích test cho APDU v2: tham số cá thể hóa dùng chung và cài đặt ĐỘC LẬP (theo docs/APDU_SPEC.md §1) của PBKDF2, bọc khóa
 * AES-GCM, OAEP và mã hóa khối 192 B — để chứng minh thẻ (ảo) tuân thủ đặc tả chứ không chỉ khớp với chính nó.
 * Cũng đóng vai "backend + Recovery Service" của test: giữ cặp khóa Recovery RSA (thay cho KeyStore).
 */
public final class CardTestSupport {
    private CardTestSupport() {}

    /** Số vòng PBKDF2 CHO TEST (applet chấp nhận 1000–65535). Giá trị tham chiếu cho thẻ thật là 50 000. */
    public static final int KDF_ITER = 1000;

    private static final SecureRandom RNG = new SecureRandom();
    private static KeyPair recovery;

    /** Cặp khóa Recovery của test (sinh một lần cho cả JVM). */
    public static synchronized KeyPair recoveryKeyPair() {
        if (recovery == null) {
            recovery = newRsa();
        }
        return recovery;
    }

    public static KeyPair newRsa() {
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
            g.initialize(2048);
            return g.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Public key Recovery dạng thô 259 byte. */
    public static byte[] recoveryPublicRaw() { return rawOf(recoveryKeyPair().getPublic()); }

    public static byte[] rawOf(PublicKey k) { return PublicKeys.spkiToRaw(k.getEncoded()); }

    public static PublicKey publicOf(byte[] raw259) {
        return PublicKeys.rawToPublicKey(raw259);
    }

    /** PERSONALIZE với kdfIter của test và khóa Recovery của test. Thẻ ở INITIALIZED, còn PIN_MUST_CHANGE. */
    public static void personalize(CardService svc, UUID cardId, UUID keyId, char[] defaultPin, byte[] puk) {
        svc.personalize(cardId, keyId, KDF_ITER, defaultPin.clone(), puk.clone(), recoveryPublicRaw());
    }

    /**
     * {@link #personalize} rồi cư dân "đã đổi PIN" (đặt lại đúng PIN đó) để xóa PIN_MUST_CHANGE; kết thúc phiên PIN.
     * Dùng cho test nghiệp vụ không quan tâm luồng đổi PIN lần đầu.
     */
    public static void personalizeWithPinChanged(CardService svc, UUID cardId, UUID keyId, char[] pin, byte[] puk) {
        personalize(svc, cardId, keyId, pin, puk);
        svc.verifyPin(pin.clone());
        svc.changePin(pin.clone());
        svc.resetSession();
    }

    // ------------------------------------------------------------------ cài đặt độc lập theo đặc tả

    /** T = PBKDF2-HMAC-SHA256(ASCII secret, salt, iter, 32 B). */
    public static byte[] pbkdf2(String secret, byte[] salt, int iter) {
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(new PBEKeySpec(secret.toCharArray(), salt, iter, 256)).getEncoded();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** V = SHA-256(0x56 ‖ T). */
    public static byte[] verifierOf(byte[] t) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update((byte) 0x56);
            return md.digest(t);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** MK = RSA-OAEP(SHA-256, MGF1-SHA-256, nhãn rỗng) giải bằng private key Recovery. */
    public static byte[] oaepDecrypt(PrivateKey priv, byte[] ct) {
        try {
            Cipher c = Cipher.getInstance("RSA/ECB/OAEPPadding");
            c.init(Cipher.DECRYPT_MODE, priv, oaep());
            return c.doFinal(ct);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static byte[] oaepEncrypt(PublicKey pub, byte[] plain) {
        try {
            Cipher c = Cipher.getInstance("RSA/ECB/OAEPPadding");
            c.init(Cipher.ENCRYPT_MODE, pub, oaep(), RNG);
            return c.doFinal(plain);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static OAEPParameterSpec oaep() {
        return new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT);
    }

    /** Giải bọc W (60 B = iv[12] ‖ ct[32] ‖ tag[16]) với AAD là chuỗi ASCII; ném nếu sai tag. */
    public static byte[] unwrap(byte[] key, byte[] w, String aad) {
        if (w.length != 60) {
            throw new IllegalArgumentException("W phải dài 60 byte");
        }
        return gcm(Cipher.DECRYPT_MODE, key, Arrays.copyOfRange(w, 0, 12), aad.getBytes(StandardCharsets.US_ASCII), w, 12, 48);
    }

    public static byte[] wrap(byte[] key, byte[] plain32, String aad) {
        byte[] iv = new byte[12];
        RNG.nextBytes(iv);
        byte[] ct = gcm(Cipher.ENCRYPT_MODE, key, iv, aad.getBytes(StandardCharsets.US_ASCII), plain32, 0, plain32.length);
        byte[] w = new byte[60];
        System.arraycopy(iv, 0, w, 0, 12);
        System.arraycopy(ct, 0, w, 12, ct.length);
        return w;
    }

    private static byte[] gcm(int mode, byte[] key, byte[] iv, byte[] aad, byte[] in, int off, int len) {
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            c.updateAAD(aad);
            return c.doFinal(in, off, len);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] objAad(int type, int len, int block, byte[] tag8) {
        byte[] head = "SRC.OBJ".getBytes(StandardCharsets.US_ASCII);
        byte[] a = new byte[head.length + 1 + 2 + 2 + 8];
        System.arraycopy(head, 0, a, 0, head.length);
        int o = head.length;
        a[o++] = (byte) type;
        a[o++] = (byte) (len >> 8);
        a[o++] = (byte) len;
        a[o++] = (byte) (block >> 8);
        a[o++] = (byte) block;
        System.arraycopy(tag8, 0, a, o, 8);
        return a;
    }

    private static byte[] ivOf(byte[] prefix, int block) {
        byte[] iv = new byte[12];
        System.arraycopy(prefix, 0, iv, 0, 8);
        iv[8] = (byte) (block >>> 24);
        iv[9] = (byte) (block >>> 16);
        iv[10] = (byte) (block >>> 8);
        iv[11] = (byte) block;
        return iv;
    }

    /** Giải mã bản sao lưu bằng DEK theo §1 của spec (khối 192 B, IV = prefix ‖ i, AAD = SRC.OBJ ‖ type ‖ len ‖ i ‖ tag8). */
    public static byte[] decryptObject(byte[] dek, ObjectBackup b) {
        byte[] raw = b.raw();
        byte[] prefix = Arrays.copyOfRange(raw, 0, 8);
        byte[] out = new byte[b.len()];
        int blocks = (b.len() + 191) / 192;
        for (int i = 0; i < blocks; i++) {
            int n = Math.min(192, b.len() - 192 * i);
            int off = 8 + 208 * i;
            byte[] p = gcm(Cipher.DECRYPT_MODE, dek, ivOf(prefix, i), objAad(b.type(), b.len(), i, b.tag8()), raw, off, n + 16);
            System.arraycopy(p, 0, out, 192 * i, n);
        }
        return out;
    }

    /** Mã hóa một đối tượng ở phía "backend" theo spec; tag8 = 8 byte đầu SHA-256 (ảnh) hoặc 00×8 (thông tin). */
    public static ObjectBackup encryptObject(byte[] dek, int type, byte[] plain) {
        try {
            byte[] tag8 = new byte[8];
            if (type == Apdu.OBJ_PHOTO) {
                tag8 = Arrays.copyOf(MessageDigest.getInstance("SHA-256").digest(plain), 8);
            }
            byte[] raw = new byte[Apdu.objectStorageSize(plain.length)];
            byte[] prefix = new byte[8];
            RNG.nextBytes(prefix);
            System.arraycopy(prefix, 0, raw, 0, 8);
            for (int i = 0; i * 192 < plain.length; i++) {
                int n = Math.min(192, plain.length - 192 * i);
                byte[] ct = gcm(Cipher.ENCRYPT_MODE, dek, ivOf(prefix, i), objAad(type, plain.length, i, tag8), plain, 192 * i, n);
                System.arraycopy(ct, 0, raw, 8 + 208 * i, ct.length);
            }
            return new ObjectBackup(type, plain.length, tag8, raw);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** modulus/exponent -> RSAPublicKey cho kiểm tra khóa độc lập. */
    public static RSAPublicKey rsaPublic(byte[] raw259) { return (RSAPublicKey) publicOf(raw259); }

    /** Xác minh chữ ký RSASSA-PSS (SHA-256, MGF1-SHA-256, salt 32) trực tiếp bằng JCA, không qua SignatureVerifier. */
    public static boolean pssVerify(byte[] raw259, byte[] payload, byte[] sig) {
        try {
            java.security.Signature s = java.security.Signature.getInstance("RSASSA-PSS");
            s.setParameter(new java.security.spec.PSSParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, 32, 1));
            s.initVerify(publicOf(raw259));
            s.update(payload);
            return s.verify(sig);
        } catch (Exception e) {
            return false;
        }
    }
}
