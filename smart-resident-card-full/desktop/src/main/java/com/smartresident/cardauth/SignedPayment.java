package com.smartresident.cardauth;

import com.smartresident.crypto.Operation;

import java.time.Instant;
import java.util.UUID;

/**
 * Kết quả {@link CardAuthFlow#signTransaction}: payload canonical đã ký + chữ ký đã được verify và lưu
 * (signature_record {@code signatureId}). Dùng {@code signatureId} làm tham chiếu bằng chứng ở bản ghi nghiệp vụ.
 */
public record SignedPayment(UUID signatureId, UUID cardId, UUID keyId, UUID transactionId, Operation operation,
                            byte[] payload, byte[] payloadHash, byte[] signature, Instant verifiedAt) {

    public SignedPayment {
        payload = payload == null ? null : payload.clone();
        payloadHash = payloadHash == null ? null : payloadHash.clone();
        signature = signature == null ? null : signature.clone();
    }

    @Override public byte[] payload() { return payload == null ? null : payload.clone(); }
    @Override public byte[] payloadHash() { return payloadHash == null ? null : payloadHash.clone(); }
    @Override public byte[] signature() { return signature == null ? null : signature.clone(); }

    @Override public String toString() {
        return "SignedPayment[signatureId=" + signatureId + ", card=" + cardId + ", tx=" + transactionId + ", op=" + operation + "]";
    }
}
