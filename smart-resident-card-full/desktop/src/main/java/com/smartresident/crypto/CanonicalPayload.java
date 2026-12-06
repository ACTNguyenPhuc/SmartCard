package com.smartresident.crypto;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/**
 * Bộ dựng / phân tích DUY NHẤT của payload ký (docs/APDU_SPEC.md, mục "Payload ký"):
 * {@code payload = version[1]=0x01 || TLV*}, {@code TLV = tag[1] || len[1] || value}, tag tăng dần, mỗi tag tối đa 1 lần.
 *
 * <p>Dùng kiểu fluent: {@code new CanonicalPayload().operation(Operation.PAYMENT).cardId(id)...build()}.
 * Mọi setter có hai tên (vd {@code setCardId(..)} và {@code cardId(..)}) và trả về {@code this}. Getter dạng {@code getX()}
 * trả null khi trường vắng. Mọi vi phạm ràng buộc ném {@code AppException(VALIDATION_ERROR)}.
 *
 * <p>merchant_or_service_id: giá trị đúng 16 byte được hiểu là UUID; chuỗi UTF-8 tối đa 32 byte nhưng KHÔNG được dài đúng
 * 16 byte (để không nhập nhằng với UUID khi phân tích ngược).
 */
public final class CanonicalPayload {

    public static final int VERSION = 0x01;
    public static final int MAX_TOTAL_BYTES = 240;

    public static final int TAG_OPERATION = 0x01;
    public static final int TAG_CARD_ID = 0x02;
    public static final int TAG_KEY_ID = 0x03;
    public static final int TAG_CHALLENGE_ID = 0x04;
    public static final int TAG_NONCE = 0x05;
    public static final int TAG_TIMESTAMP = 0x06;
    public static final int TAG_TRANSACTION_ID = 0x07;
    public static final int TAG_AMOUNT_MINOR = 0x08;
    public static final int TAG_CURRENCY = 0x09;
    public static final int TAG_MERCHANT = 0x0A;
    public static final int TAG_REFERENCE = 0x0B;

    public static final int NONCE_MIN = 16;
    public static final int NONCE_MAX = 32;
    public static final int MERCHANT_MAX = 32;
    public static final int REFERENCE_MAX = 48;

    private Operation operation;
    private UUID cardId;
    private UUID keyId;
    private UUID challengeId;
    private byte[] nonce;
    private Long timestampMillis;
    private UUID transactionId;
    private Long amountMinor;
    private String currency;
    private byte[] merchant;       // 16 byte (UUID) hoặc UTF-8 <= 32 byte
    private String reference;

    public CanonicalPayload() { }

    public static CanonicalPayload builder() { return new CanonicalPayload(); }

    // ------------------------------------------------------------------ setters (fluent)

    public CanonicalPayload setOperation(Operation v) { this.operation = v; return this; }
    public CanonicalPayload operation(Operation v) { return setOperation(v); }

    public CanonicalPayload setCardId(UUID v) { this.cardId = v; return this; }
    public CanonicalPayload cardId(UUID v) { return setCardId(v); }

    public CanonicalPayload setKeyId(UUID v) { this.keyId = v; return this; }
    public CanonicalPayload keyId(UUID v) { return setKeyId(v); }

    public CanonicalPayload setChallengeId(UUID v) { this.challengeId = v; return this; }
    public CanonicalPayload challengeId(UUID v) { return setChallengeId(v); }

    /** Nonce 16–32 byte (được sao chép). */
    public CanonicalPayload setNonce(byte[] v) { this.nonce = v == null ? null : v.clone(); return this; }
    public CanonicalPayload nonce(byte[] v) { return setNonce(v); }

    public CanonicalPayload setTimestampMillis(long v) { this.timestampMillis = v; return this; }
    public CanonicalPayload timestampMillis(long v) { return setTimestampMillis(v); }
    public CanonicalPayload setTimestamp(Instant v) { this.timestampMillis = v == null ? null : v.toEpochMilli(); return this; }

    public CanonicalPayload setTransactionId(UUID v) { this.transactionId = v; return this; }
    public CanonicalPayload transactionId(UUID v) { return setTransactionId(v); }

    /** Số tiền theo đơn vị nhỏ nhất (VND = đồng), có dấu 64-bit. */
    public CanonicalPayload setAmountMinor(long v) { this.amountMinor = v; return this; }
    public CanonicalPayload amountMinor(long v) { return setAmountMinor(v); }

    public CanonicalPayload setCurrency(String v) { this.currency = v; return this; }
    public CanonicalPayload currency(String v) { return setCurrency(v); }

    public CanonicalPayload setMerchantOrServiceId(UUID v) {
        if (v == null) {
            this.merchant = null;
        } else {
            this.merchant = ByteBuffer.allocate(16).putLong(v.getMostSignificantBits()).putLong(v.getLeastSignificantBits()).array();
        }
        return this;
    }

    public CanonicalPayload setMerchantOrServiceId(String v) {
        if (v == null) {
            this.merchant = null;
        } else {
            byte[] b = v.getBytes(StandardCharsets.UTF_8);
            if (b.length == 16) {
                throw invalid("merchant_or_service_id dạng chuỗi không được dài đúng 16 byte (nhập nhằng với UUID); hãy dùng UUID hoặc đổi chuỗi.");
            }
            this.merchant = b;
        }
        return this;
    }

    public CanonicalPayload merchantOrServiceId(UUID v) { return setMerchantOrServiceId(v); }
    public CanonicalPayload merchantOrServiceId(String v) { return setMerchantOrServiceId(v); }

    public CanonicalPayload setReference(String v) { this.reference = v; return this; }
    public CanonicalPayload reference(String v) { return setReference(v); }

    // ------------------------------------------------------------------ getters

    public Operation getOperation() { return operation; }
    public UUID getCardId() { return cardId; }
    public UUID getKeyId() { return keyId; }
    public UUID getChallengeId() { return challengeId; }
    public byte[] getNonce() { return nonce == null ? null : nonce.clone(); }
    public Long getTimestampMillis() { return timestampMillis; }
    public Instant getTimestamp() { return timestampMillis == null ? null : Instant.ofEpochMilli(timestampMillis); }
    public UUID getTransactionId() { return transactionId; }
    public Long getAmountMinor() { return amountMinor; }
    public String getCurrency() { return currency; }
    public String getReference() { return reference; }

    /** Giá trị thô của tag 0A (null nếu vắng). */
    public byte[] getMerchantOrServiceIdRaw() { return merchant == null ? null : merchant.clone(); }

    /** UUID nếu giá trị tag 0A dài đúng 16 byte, ngược lại null. */
    public UUID getMerchantUuid() {
        if (merchant == null || merchant.length != 16) {
            return null;
        }
        ByteBuffer b = ByteBuffer.wrap(merchant);
        return new UUID(b.getLong(), b.getLong());
    }

    /** Chuỗi UTF-8 nếu giá trị tag 0A không phải UUID (khác 16 byte), ngược lại null. */
    public String getMerchantString() {
        if (merchant == null || merchant.length == 16) {
            return null;
        }
        return new String(merchant, StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ build

    /** Dựng mảng byte canonical (kiểm tra mọi ràng buộc). */
    public byte[] build() {
        validate();
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(64);
        out.write(VERSION);
        if (operation != null) {
            tlv(out, TAG_OPERATION, operation.bytes());
        }
        if (cardId != null) {
            tlv(out, TAG_CARD_ID, uuid(cardId));
        }
        if (keyId != null) {
            tlv(out, TAG_KEY_ID, uuid(keyId));
        }
        if (challengeId != null) {
            tlv(out, TAG_CHALLENGE_ID, uuid(challengeId));
        }
        if (nonce != null) {
            tlv(out, TAG_NONCE, nonce);
        }
        if (timestampMillis != null) {
            tlv(out, TAG_TIMESTAMP, ByteBuffer.allocate(8).putLong(timestampMillis).array());
        }
        if (transactionId != null) {
            tlv(out, TAG_TRANSACTION_ID, uuid(transactionId));
        }
        if (amountMinor != null) {
            tlv(out, TAG_AMOUNT_MINOR, ByteBuffer.allocate(8).putLong(amountMinor).array());
        }
        if (currency != null) {
            tlv(out, TAG_CURRENCY, currency.getBytes(StandardCharsets.US_ASCII));
        }
        if (merchant != null) {
            tlv(out, TAG_MERCHANT, merchant);
        }
        if (reference != null) {
            tlv(out, TAG_REFERENCE, reference.getBytes(StandardCharsets.UTF_8));
        }
        byte[] r = out.toByteArray();
        if (r.length > MAX_TOTAL_BYTES) {
            throw invalid("Payload vượt quá " + MAX_TOTAL_BYTES + " byte (" + r.length + ").");
        }
        return r;
    }

    private void validate() {
        if (operation == null) {
            throw invalid("Thiếu mã thao tác (operation).");
        }
        if (nonce != null && (nonce.length < NONCE_MIN || nonce.length > NONCE_MAX)) {
            throw invalid("Nonce phải dài " + NONCE_MIN + "–" + NONCE_MAX + " byte.");
        }
        if (currency != null) {
            if (currency.length() != 3 || !currency.chars().allMatch(c -> c >= 0x21 && c < 0x7F)) {
                throw invalid("Mã tiền tệ phải gồm đúng 3 ký tự ASCII.");
            }
        }
        if ((amountMinor == null) != (currency == null)) {
            throw invalid("Số tiền (amount_minor) và mã tiền tệ (currency) phải đi cùng nhau.");
        }
        if (merchant != null) {
            if (merchant.length == 0 || merchant.length > MERCHANT_MAX) {
                throw invalid("merchant_or_service_id phải là UUID hoặc chuỗi UTF-8 dài 1–" + MERCHANT_MAX + " byte.");
            }
        }
        if (reference != null) {
            int n = reference.getBytes(StandardCharsets.UTF_8).length;
            if (n == 0 || n > REFERENCE_MAX) {
                throw invalid("reference phải dài 1–" + REFERENCE_MAX + " byte UTF-8.");
            }
        }
    }

    private static void tlv(java.io.ByteArrayOutputStream out, int tag, byte[] v) {
        out.write(tag);
        out.write(v.length);
        out.writeBytes(v);
    }

    private static byte[] uuid(UUID u) {
        return ByteBuffer.allocate(16).putLong(u.getMostSignificantBits()).putLong(u.getLeastSignificantBits()).array();
    }

    private static AppException invalid(String msg) { return new AppException(ErrorCode.VALIDATION_ERROR, msg); }

    // ------------------------------------------------------------------ parse

    /** Phân tích payload canonical (chặt chẽ: version 01, tag tăng dần, độ dài đúng, không dư byte, không tag lạ). */
    public static CanonicalPayload parse(byte[] payload) {
        if (payload == null || payload.length < 1 || payload.length > MAX_TOTAL_BYTES) {
            throw invalid("Payload phải dài 1–" + MAX_TOTAL_BYTES + " byte.");
        }
        if ((payload[0] & 0xFF) != VERSION) {
            throw invalid("Phiên bản payload không được hỗ trợ.");
        }
        CanonicalPayload p = new CanonicalPayload();
        int i = 1;
        int lastTag = 0;
        while (i < payload.length) {
            if (i + 2 > payload.length) {
                throw invalid("Payload bị cắt cụt (thiếu độ dài TLV).");
            }
            int tag = payload[i] & 0xFF;
            int len = payload[i + 1] & 0xFF;
            i += 2;
            if (i + len > payload.length) {
                throw invalid("Payload bị cắt cụt (TLV vượt quá độ dài).");
            }
            if (tag <= lastTag) {
                throw invalid("Thứ tự tag không hợp lệ (phải tăng dần, không lặp).");
            }
            lastTag = tag;
            byte[] v = Arrays.copyOfRange(payload, i, i + len);
            i += len;
            switch (tag) {
                case TAG_OPERATION -> p.operation = Operation.fromBytes(v);
                case TAG_CARD_ID -> p.cardId = uuidOf(v);
                case TAG_KEY_ID -> p.keyId = uuidOf(v);
                case TAG_CHALLENGE_ID -> p.challengeId = uuidOf(v);
                case TAG_NONCE -> p.nonce = v;
                case TAG_TIMESTAMP -> p.timestampMillis = longOf(v);
                case TAG_TRANSACTION_ID -> p.transactionId = uuidOf(v);
                case TAG_AMOUNT_MINOR -> p.amountMinor = longOf(v);
                case TAG_CURRENCY -> p.currency = new String(v, StandardCharsets.US_ASCII);
                case TAG_MERCHANT -> p.merchant = v;
                case TAG_REFERENCE -> p.reference = new String(v, StandardCharsets.UTF_8);
                default -> throw invalid("Tag không xác định: " + String.format("%02X", tag));
            }
        }
        p.validate(); // cùng ràng buộc như khi dựng (độ dài nonce, currency...)
        return p;
    }

    private static UUID uuidOf(byte[] v) {
        if (v.length != 16) {
            throw invalid("Trường UUID phải dài 16 byte.");
        }
        ByteBuffer b = ByteBuffer.wrap(v);
        return new UUID(b.getLong(), b.getLong());
    }

    private static long longOf(byte[] v) {
        if (v.length != 8) {
            throw invalid("Trường số nguyên phải dài 8 byte.");
        }
        return ByteBuffer.wrap(v).getLong();
    }

    // ------------------------------------------------------------------ ngữ cảnh

    /**
     * Payload này có đúng ngữ cảnh mong đợi không (operation, card_id, key_id, challenge_id, nonce)?
     * So sánh chặt: tham số null nghĩa là "trường phải vắng trong payload". Nonce so sánh thời gian hằng.
     */
    public boolean equalsContext(Operation op, UUID expectedCardId, UUID expectedKeyId, UUID expectedChallengeId, byte[] expectedNonce) {
        return operation == op
                && Objects.equals(cardId, expectedCardId)
                && Objects.equals(keyId, expectedKeyId)
                && Objects.equals(challengeId, expectedChallengeId)
                && (nonce == null ? expectedNonce == null : expectedNonce != null && MessageDigest.isEqual(nonce, expectedNonce));
    }

    /** So sánh ngữ cảnh (operation, card_id, key_id, challenge_id, nonce) với payload khác. */
    public boolean equalsContext(CanonicalPayload other) {
        return other != null && equalsContext(other.operation, other.cardId, other.keyId, other.challengeId, other.nonce);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof CanonicalPayload other)) {
            return false;
        }
        try {
            return Arrays.equals(build(), other.build());
        } catch (AppException e) {
            return false;
        }
    }

    @Override
    public int hashCode() {
        try {
            return Arrays.hashCode(build());
        } catch (AppException e) {
            return 0;
        }
    }

    @Override
    public String toString() {
        // Không in nonce thô.
        return "CanonicalPayload[op=" + operation + ", cardId=" + cardId + ", keyId=" + keyId
                + ", challengeId=" + challengeId + ", nonce=" + (nonce == null ? "-" : nonce.length + "B")
                + ", ts=" + timestampMillis + ", txId=" + transactionId + ", amountMinor=" + amountMinor
                + ", currency=" + currency + ", reference=" + reference + "]";
    }
}
