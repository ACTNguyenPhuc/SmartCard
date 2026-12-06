package com.smartresident.wallet.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Yêu cầu thanh toán (bước 1 của FR-19). Mọi trường là CHÍNH dữ liệu sẽ ghi sổ và sẽ nằm trong payload ký.
 * {@code payloadToSign} là payload canonical (TLV, docs/APDU_SPEC.md) đã có challenge/nonce do CardAuthService phát hành:
 * dùng cho đường ký ngoài (test/JCA). Với thẻ thật, {@code PaymentService.confirmPayment(req, pin)} để CardAuthFlow phát
 * challenge mới và ký lại cùng các trường nghiệp vụ.
 */
public final class PaymentRequest {
    private final UUID transactionId;
    private final String txCode;
    private final String idempotencyKey;
    private final UUID walletId;
    private final String walletCode;
    private final UUID residentId;
    private final String residentName;
    private final UUID cardId;
    private final UUID keyId;
    private final String cardNumber;
    private final String merchantRef;
    private final String merchantName;
    private final String description;
    private final String reference;
    private final BigDecimal amount;
    private final long amountMinor;
    private final String currency;
    private final UUID challengeId;
    private final byte[] payloadToSign;
    private final Instant createdAt;
    private final Instant expiresAt;

    public PaymentRequest(UUID transactionId, String txCode, String idempotencyKey, UUID walletId, String walletCode,
                          UUID residentId, String residentName, UUID cardId, UUID keyId, String cardNumber,
                          String merchantRef, String merchantName, String description, String reference,
                          BigDecimal amount, long amountMinor, String currency, UUID challengeId, byte[] payloadToSign,
                          Instant createdAt, Instant expiresAt) {
        this.transactionId = transactionId;
        this.txCode = txCode;
        this.idempotencyKey = idempotencyKey;
        this.walletId = walletId;
        this.walletCode = walletCode;
        this.residentId = residentId;
        this.residentName = residentName;
        this.cardId = cardId;
        this.keyId = keyId;
        this.cardNumber = cardNumber;
        this.merchantRef = merchantRef;
        this.merchantName = merchantName;
        this.description = description;
        this.reference = reference;
        this.amount = amount;
        this.amountMinor = amountMinor;
        this.currency = currency;
        this.challengeId = challengeId;
        this.payloadToSign = payloadToSign == null ? null : payloadToSign.clone();
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    public UUID transactionId() { return transactionId; }
    /** Mã GD hiển thị (TX-20936) đã cấp trước để hiện trong hộp thoại xác nhận. */
    public String txCode() { return txCode; }
    public String idempotencyKey() { return idempotencyKey; }
    public UUID walletId() { return walletId; }
    public String walletCode() { return walletCode; }
    public UUID residentId() { return residentId; }
    public String residentName() { return residentName; }
    public UUID cardId() { return cardId; }
    public UUID keyId() { return keyId; }
    public String cardNumber() { return cardNumber; }
    /** Mã merchant/dịch vụ (tag 0A trong payload). */
    public String merchantRef() { return merchantRef; }
    public String merchantName() { return merchantName; }
    /** Nội dung đầy đủ (lưu ở ledger.note). */
    public String description() { return description; }
    /** Phần nội dung đưa vào payload (tag 0B, tối đa 48 byte UTF-8) và ledger.reference_id. */
    public String reference() { return reference; }
    public BigDecimal amount() { return amount; }
    public long amountMinor() { return amountMinor; }
    public String currency() { return currency; }
    public UUID challengeId() { return challengeId; }
    public byte[] payloadToSign() { return payloadToSign == null ? null : payloadToSign.clone(); }
    public Instant createdAt() { return createdAt; }
    public Instant expiresAt() { return expiresAt; }

    public boolean expired() { return Instant.now().isAfter(expiresAt); }

    @Override public String toString() {
        return "PaymentRequest[tx=" + txCode + ", wallet=" + walletCode + ", amount=" + amount + " " + currency + "]";
    }
}
