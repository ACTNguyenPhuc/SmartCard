package com.smartresident.crypto;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;

import java.math.BigInteger;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.HexFormat;

/**
 * Tiện ích khóa công khai ECDSA P-256: điểm không nén 65 byte (như thẻ trả về) &lt;-&gt; X.509 SubjectPublicKeyInfo DER
 * (dạng lưu DB), fingerprint SHA-256, định dạng hex để hiển thị kỹ thuật.
 */
public final class PublicKeys {
    private PublicKeys() { }

    private static final BigInteger P = new BigInteger("FFFFFFFF00000001000000000000000000000000FFFFFFFFFFFFFFFFFFFFFFFF", 16);
    private static final BigInteger A = P.subtract(BigInteger.valueOf(3));
    private static final BigInteger B = new BigInteger("5AC635D8AA3A93E7B3EBBD55769886BC651D06B0CC53B0F63BCE3C3E27D2604B", 16);

    private static volatile ECParameterSpec p256;

    private static ECParameterSpec p256() {
        ECParameterSpec s = p256;
        if (s == null) {
            try {
                AlgorithmParameters ap = AlgorithmParameters.getInstance("EC");
                ap.init(new ECGenParameterSpec("secp256r1"));
                s = ap.getParameterSpec(ECParameterSpec.class);
                p256 = s;
            } catch (GeneralSecurityException e) {
                throw new AppException(ErrorCode.INTERNAL_ERROR, "Môi trường Java không hỗ trợ đường cong secp256r1.", e);
            }
        }
        return s;
    }

    /** Điểm 65 byte {@code 04||X||Y} (phải nằm trên đường cong P-256) -> X.509 SPKI DER. */
    public static byte[] rawPointToSpki(byte[] raw) {
        return toPublicKey(raw).getEncoded();
    }

    /** Điểm 65 byte -> PublicKey (kiểm tra định dạng và điểm thuộc đường cong). */
    public static PublicKey rawPointToPublicKey(byte[] raw) { return toPublicKey(raw); }

    private static PublicKey toPublicKey(byte[] raw) {
        if (raw == null || raw.length != 65 || raw[0] != 0x04) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Khóa công khai phải là điểm không nén 65 byte (bắt đầu bằng 04).");
        }
        BigInteger x = new BigInteger(1, Arrays.copyOfRange(raw, 1, 33));
        BigInteger y = new BigInteger(1, Arrays.copyOfRange(raw, 33, 65));
        boolean onCurve = x.compareTo(P) < 0 && y.compareTo(P) < 0
                && y.multiply(y).mod(P).equals(x.pow(3).add(A.multiply(x)).add(B).mod(P));
        if (!onCurve) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Khóa công khai không hợp lệ (điểm không nằm trên đường cong P-256).");
        }
        try {
            return KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(new ECPoint(x, y), p256()));
        } catch (GeneralSecurityException e) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Khóa công khai không hợp lệ.", e);
        }
    }

    /** X.509 SPKI DER -> PublicKey (chỉ chấp nhận EC P-256). */
    public static PublicKey fromSpki(byte[] spki) {
        if (spki == null || spki.length == 0) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Khóa công khai rỗng.");
        }
        try {
            PublicKey k = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(spki));
            if (!(k instanceof ECPublicKey ek) || !ek.getParams().getCurve().equals(p256().getCurve())) {
                throw new AppException(ErrorCode.VALIDATION_ERROR, "Khóa công khai không phải ECDSA P-256.");
            }
            return k;
        } catch (GeneralSecurityException e) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Khóa công khai (SPKI) không hợp lệ.", e);
        }
    }

    /** SPKI DER -> điểm không nén 65 byte. */
    public static byte[] spkiToRawPoint(byte[] spki) {
        ECPublicKey k = (ECPublicKey) fromSpki(spki);
        byte[] r = new byte[65];
        r[0] = 0x04;
        copyFixed(k.getW().getAffineX(), r, 1);
        copyFixed(k.getW().getAffineY(), r, 33);
        return r;
    }

    private static void copyFixed(BigInteger v, byte[] dst, int off) {
        byte[] b = v.toByteArray();
        int srcOff = Math.max(0, b.length - 32);
        int len = b.length - srcOff;
        System.arraycopy(b, srcOff, dst, off + 32 - len, len);
    }

    /** SHA-256 của 65 byte khóa công khai (khớp {@code fingerprint} của GET_KEY_INFO). */
    public static byte[] fingerprint(byte[] rawPoint) {
        if (rawPoint == null || rawPoint.length != 65) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Khóa công khai phải dài 65 byte.");
        }
        try {
            return MessageDigest.getInstance("SHA-256").digest(rawPoint);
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
