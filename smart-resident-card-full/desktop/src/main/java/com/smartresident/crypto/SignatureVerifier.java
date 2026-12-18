package com.smartresident.crypto;

import java.security.PublicKey;
import java.security.Signature;

/**
 * Thẩm định chữ ký RSA-2048 RSASSA-PSS (SHA-256, MGF1-SHA-256, salt 32 byte; chữ ký 256 byte) của payload canonical.
 * Thẻ ký đúng tham số này (docs/APDU_SPEC.md v2); PSS có salt ngẫu nhiên nên cùng payload cho chữ ký khác nhau mỗi lần.
 */
public final class SignatureVerifier {
    private SignatureVerifier() { }

    public static final int SIGNATURE_LEN = 256;

    /**
     * @param spki      khóa công khai X.509 SPKI DER
     * @param payload   đúng mảng byte đã ký
     * @param signature chữ ký RSASSA-PSS do thẻ trả về (256 byte)
     * @return true nếu hợp lệ; false cho mọi trường hợp sai (chữ ký sai, sai độ dài, khóa/đầu vào null hoặc lỗi) — không ném.
     */
    public static boolean verify(byte[] spki, byte[] payload, byte[] signature) {
        if (spki == null || payload == null || signature == null || signature.length != SIGNATURE_LEN) {
            return false;
        }
        try {
            PublicKey key = PublicKeys.fromSpki(spki);
            Signature s = Signature.getInstance(PublicKeys.SIGNATURE_JCA_NAME);
            s.setParameter(PublicKeys.pssParameters());
            s.initVerify(key);
            s.update(payload);
            return s.verify(signature);
        } catch (Exception e) {
            return false;
        }
    }
}
