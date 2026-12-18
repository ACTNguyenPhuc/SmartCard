package com.smartresident.recovery;

import com.smartresident.crypto.PublicKeys;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;

import javax.crypto.Cipher;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.MGF1ParameterSpec;
import java.util.Arrays;
import java.util.HexFormat;

/**
 * RSA-OAEP cho khóa Recovery: SHA-256 + MGF1-SHA256, nhãn rỗng, RSA-2048 (khớp applet, docs/APDU_SPEC.md):
 * {@code W_recovery = OAEP(RecoveryPub, MK)} (MK 32 B -> 256 B) và {@code mkT = OAEP(TransportPub, MK)}.
 * Lớp tiện ích không giữ trạng thái; không log dữ liệu.
 */
public final class RecoveryCrypto {
    private RecoveryCrypto() {}

    public static final int MK_LEN = 32;
    public static final int W_RECOVERY_LEN = 256;
    public static final int W_DEK_LEN = 60;

    private static final String TRANSFORMATION = "RSA/ECB/OAEPPadding";

    private static OAEPParameterSpec oaep() {
        return new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT);
    }

    /** OAEP-SHA256 bất kỳ bản rõ (<= 190 B) bằng khóa công khai (Recovery hoặc khóa vận chuyển của thẻ mới). */
    public static byte[] encrypt(PublicKey key, byte[] plain) {
        try {
            Cipher c = Cipher.getInstance(TRANSFORMATION);
            c.init(Cipher.ENCRYPT_MODE, key, oaep());
            return c.doFinal(plain);
        } catch (GeneralSecurityException e) {
            throw new AppException(ErrorCode.INTERNAL_ERROR, "Không mã hóa RSA-OAEP được.", e);
        }
    }

    /** OAEP-SHA256 giải mã; sai khóa / bản mã hỏng -> RECOVERY_KEYSTORE_ERROR (không lộ chi tiết padding). */
    public static byte[] decrypt(PrivateKey key, byte[] cipherText) {
        if (cipherText == null || cipherText.length != W_RECOVERY_LEN) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Bản mã RSA phải dài " + W_RECOVERY_LEN + " byte.");
        }
        try {
            Cipher c = Cipher.getInstance(TRANSFORMATION);
            c.init(Cipher.DECRYPT_MODE, key, oaep());
            return c.doFinal(cipherText);
        } catch (GeneralSecurityException e) {
            throw new AppException(ErrorCode.RECOVERY_KEYSTORE_ERROR,
                    "Không giải mã được bản ký quỹ: khóa Recovery không khớp hoặc dữ liệu bị hỏng.", e);
        }
    }

    /** {@code W_recovery = OAEP(pub, mk)}; mk phải đúng 32 byte. */
    public static byte[] encryptMk(PublicKey pub, byte[] mk) {
        if (mk == null || mk.length != MK_LEN) throw new AppException(ErrorCode.VALIDATION_ERROR, "MK phải dài " + MK_LEN + " byte.");
        return encrypt(pub, mk);
    }

    /** Giải {@code W_recovery} -> MK (32 byte). Người gọi chịu trách nhiệm {@link Arrays#fill} kết quả. */
    public static byte[] decryptMk(PrivateKey priv, byte[] w) {
        byte[] mk = decrypt(priv, w);
        if (mk.length != MK_LEN) {
            Arrays.fill(mk, (byte) 0);
            throw new AppException(ErrorCode.RECOVERY_KEYSTORE_ERROR, "Bản ký quỹ giải ra độ dài MK không hợp lệ.");
        }
        return mk;
    }

    /** Giải bằng khóa cũ, mã hóa lại bằng khóa mới (xoay khóa; MK chỉ tồn tại ngắn trong RAM và được xóa). */
    public static byte[] reEncrypt(PrivateKey oldPriv, PublicKey newPub, byte[] w) {
        byte[] mk = decryptMk(oldPriv, w);
        try {
            return encryptMk(newPub, mk);
        } finally {
            Arrays.fill(mk, (byte) 0);
        }
    }

    // ---- định dạng khóa công khai --------------------------------------------------------------

    /** Dạng thô 259 B {@code modulus[256] || exponent[3]} (định dạng thẻ nhận/trả). */
    public static byte[] rawPublicKey(PublicKey key) {
        return PublicKeys.spkiToRaw(key.getEncoded());
    }

    public static PublicKey fromRaw(byte[] raw259) { return PublicKeys.rawToPublicKey(raw259); }

    public static PublicKey fromSpki(byte[] spki) { return PublicKeys.fromSpki(spki); }

    /** Hex thường 64 ký tự của SHA-256(modulus||exponent) - cùng quy ước {@code card_key.fingerprint}. */
    public static String fingerprint(PublicKey key) {
        return HexFormat.of().formatHex(PublicKeys.fingerprint(rawPublicKey(key)));
    }
}
