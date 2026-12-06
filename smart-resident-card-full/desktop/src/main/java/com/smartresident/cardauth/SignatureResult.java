package com.smartresident.cardauth;

import com.smartresident.crypto.Operation;

import java.time.Instant;
import java.util.UUID;

/**
 * Kết quả thẩm định chữ ký giao dịch đã được LƯU (signature_record). {@link CardAuthService#verifyTransactionSignature}
 * chỉ trả về khi {@code VERIFIED}; mọi từ chối (REJECTED) được lưu rồi ném AppException.
 */
public record SignatureResult(UUID signatureId, UUID cardId, UUID keyId, UUID challengeId, UUID transactionId,
                              Operation operation, String status, byte[] payloadHash, Instant verifiedAt) {

    public static final String VERIFIED = "VERIFIED";
    public static final String REJECTED = "REJECTED";

    public SignatureResult {
        payloadHash = payloadHash == null ? null : payloadHash.clone();
    }

    @Override public byte[] payloadHash() { return payloadHash == null ? null : payloadHash.clone(); }

    public boolean verified() { return VERIFIED.equals(status); }

    @Override public String toString() {
        return "SignatureResult[id=" + signatureId + ", card=" + cardId + ", tx=" + transactionId + ", status=" + status + "]";
    }
}
