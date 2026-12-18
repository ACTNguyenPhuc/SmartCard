package com.smartresident.wallet.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Yêu cầu nạp tiền (bước 1). Nạp tiền phải được CHỦ THẺ chấp thuận: PIN + chữ ký RSA của thẻ trên payload canonical (operation TOPUP)
 * chứa đúng số tiền/ví/phương thức sẽ ghi sổ. {@code payloadToSign} có challenge/nonce do CardAuthService phát hành, dùng cho đường ký
 * ngoài (test/JCA); với thẻ thật {@code TopupService.confirmTopup(req, pin)} để CardAuthFlow phát challenge mới và ký cùng các trường.
 */
public record TopupRequest(UUID transactionId, String idempotencyKey, UUID walletId, String walletCode, UUID residentId,
                           String residentName, UUID cardId, UUID keyId, String cardNumber, String method, BigDecimal amount,
                           long amountMinor, String currency, UUID challengeId, byte[] payloadToSign, Instant expiresAt) {

    public TopupRequest {
        payloadToSign = payloadToSign == null ? null : payloadToSign.clone();
    }

    @Override public byte[] payloadToSign() { return payloadToSign == null ? null : payloadToSign.clone(); }

    public boolean expired() { return Instant.now().isAfter(expiresAt); }

    @Override public String toString() {
        return "TopupRequest[wallet=" + walletCode + ", amount=" + amount + " " + currency + ", card=" + cardNumber + "]";
    }
}
