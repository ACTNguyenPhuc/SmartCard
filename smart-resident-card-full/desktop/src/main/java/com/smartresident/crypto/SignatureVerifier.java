package com.smartresident.crypto;

import java.security.PublicKey;
import java.security.Signature;

/** Thẩm định chữ ký ECDSA P-256 / SHA-256 (DER) của payload canonical. */
public final class SignatureVerifier {
    private SignatureVerifier() { }

    /**
     * @param spki         khóa công khai X.509 SPKI DER
     * @param payload      đúng mảng byte đã ký
     * @param derSignature chữ ký DER do thẻ trả về
     * @return true nếu hợp lệ; false cho mọi trường hợp sai (chữ ký sai, hỏng định dạng, khóa/đầu vào null hoặc lỗi) — không ném.
     */
    public static boolean verify(byte[] spki, byte[] payload, byte[] derSignature) {
        if (spki == null || payload == null || derSignature == null || derSignature.length < 8 || derSignature.length > 72) {
            return false;
        }
        try {
            PublicKey key = PublicKeys.fromSpki(spki);
            Signature s = Signature.getInstance("SHA256withECDSA");
            s.initVerify(key);
            s.update(payload);
            return s.verify(derSignature);
        } catch (Exception e) {
            return false;
        }
    }
}
