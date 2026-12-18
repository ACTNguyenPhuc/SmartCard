package com.smartresident.crypto;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;

import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PSSParameterSpec;
import java.security.spec.RSAPublicKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.HexFormat;

/**
 * Tiện ích khóa công khai RSA-2048: dạng "thô" do thẻ trả về ({@code modulus[256] || exponent[3]}, 259 byte) &lt;-&gt;
 * X.509 SubjectPublicKeyInfo DER (dạng lưu DB), fingerprint SHA-256, định dạng hex để hiển thị kỹ thuật.
 */
public final class PublicKeys {
    private PublicKeys() { }

    public static final int MODULUS_LEN = 256;
    public static final int EXPONENT_LEN = 3;
    public static final int RAW_LEN = MODULUS_LEN + EXPONENT_LEN;

    /** Tên thuật toán lưu trong {@code card_key.algorithm}. */
    public static final String ALGORITHM = "RSA2048-PSS-SHA256";
    /** Tên JCA của chữ ký xác thực thẻ. */
    public static final String SIGNATURE_JCA_NAME = "RSASSA-PSS";
    /** Độ dài salt PSS (byte) = độ dài băm SHA-256. */
    public static final int PSS_SALT_LEN = 32;

    /** Tham số RSASSA-PSS của thẻ: SHA-256, MGF1-SHA-256, salt 32 byte, trailer 0xBC. */
    public static PSSParameterSpec pssParameters() {
        return new PSSParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSS_SALT_LEN, 1);
    }

    /** Dạng thô 259 byte {@code modulus || exponent} -> X.509 SPKI DER. */
    public static byte[] rawToSpki(byte[] raw) {
        return toPublicKey(raw).getEncoded();
    }

    /** Dạng thô -> PublicKey (kiểm tra độ dài, modulus 2048 bit lẻ, exponent hợp lệ). */
    public static PublicKey rawToPublicKey(byte[] raw) { return toPublicKey(raw); }

    private static PublicKey toPublicKey(byte[] raw) {
        if (raw == null || raw.length != RAW_LEN) {
            throw new AppException(ErrorCode.VALIDATION_ERROR,
                    "Khóa công khai RSA phải gồm modulus 256 byte + exponent 3 byte (" + RAW_LEN + " byte).");
        }
        BigInteger n = new BigInteger(1, Arrays.copyOfRange(raw, 0, MODULUS_LEN));
        BigInteger e = new BigInteger(1, Arrays.copyOfRange(raw, MODULUS_LEN, RAW_LEN));
        if (n.bitLength() != 2048 || !n.testBit(0) || e.compareTo(BigInteger.valueOf(3)) < 0 || !e.testBit(0)) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Khóa công khai không hợp lệ (modulus phải là số lẻ 2048 bit).");
        }
        try {
            return KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(n, e));
        } catch (GeneralSecurityException ex) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Khóa công khai không hợp lệ.", ex);
        }
    }

    /** X.509 SPKI DER -> PublicKey (chỉ chấp nhận RSA 2048 bit). */
    public static PublicKey fromSpki(byte[] spki) {
        if (spki == null || spki.length == 0) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Khóa công khai rỗng.");
        }
        try {
            PublicKey k = KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(spki));
            if (!(k instanceof RSAPublicKey rk) || rk.getModulus().bitLength() != 2048) {
                throw new AppException(ErrorCode.VALIDATION_ERROR, "Khóa công khai không phải RSA 2048 bit.");
            }
            return k;
        } catch (GeneralSecurityException e) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Khóa công khai (SPKI) không hợp lệ.", e);
        }
    }

    /** SPKI DER -> dạng thô 259 byte {@code modulus || exponent}. */
    public static byte[] spkiToRaw(byte[] spki) {
        RSAPublicKey k = (RSAPublicKey) fromSpki(spki);
        byte[] r = new byte[RAW_LEN];
        copyFixed(k.getModulus(), r, 0, MODULUS_LEN);
        copyFixed(k.getPublicExponent(), r, MODULUS_LEN, EXPONENT_LEN);
        return r;
    }

    private static void copyFixed(BigInteger v, byte[] dst, int off, int width) {
        byte[] b = v.toByteArray();
        int srcOff = Math.max(0, b.length - width);
        int len = b.length - srcOff;
        System.arraycopy(b, srcOff, dst, off + width - len, len);
    }

    /** SHA-256 của khóa dạng thô 259 byte (khớp {@code fingerprint} của GET_KEY_INFO). */
    public static byte[] fingerprint(byte[] raw) {
        if (raw == null || raw.length != RAW_LEN) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Khóa công khai phải dài " + RAW_LEN + " byte.");
        }
        try {
            return MessageDigest.getInstance("SHA-256").digest(raw);
        } catch (GeneralSecurityException e) {
            throw new AppException(ErrorCode.INTERNAL_ERROR, "Không có SHA-256.", e);
        }
    }

    /** Hex hoa liền nhau, vd "04A39F...". */
    public static String hex(byte[] b) { return HexFormat.of().withUpperCase().formatHex(b); }

    /** Hex hoa cách nhau bởi dấu cách, vd "04 A3 9F …" (hiển thị kỹ thuật). */
    public static String format(byte[] b) { return HexFormat.ofDelimiter(" ").withUpperCase().formatHex(b); }

    /** Parse hex (bỏ qua khoảng trắng/dấu ':'). */
    public static byte[] parseHex(String s) {
        try {
            return HexFormat.of().parseHex(s.replaceAll("[\\s:]", ""));
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Chuỗi hex không hợp lệ.");
        }
    }
}
