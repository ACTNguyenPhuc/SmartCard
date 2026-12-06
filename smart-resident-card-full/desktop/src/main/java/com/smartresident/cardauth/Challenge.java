package com.smartresident.cardauth;

import com.smartresident.crypto.Operation;

import java.time.Instant;
import java.util.UUID;

/**
 * Challenge một lần dùng do server phát hành. {@code nonce} là bí mật ngắn hạn: chỉ nằm trong bộ nhớ để dựng payload
 * ký; DB chỉ lưu SHA-256(nonce). Không in nonce trong toString.
 */
public record Challenge(UUID challengeId, UUID cardId, UUID keyId, Operation operation, byte[] nonce,
                        Instant createdAt, Instant expiresAt) {

    public Challenge {
        nonce = nonce == null ? null : nonce.clone();
    }

    @Override public byte[] nonce() { return nonce == null ? null : nonce.clone(); }

    @Override public String toString() {
        return "Challenge[id=" + challengeId + ", card=" + cardId + ", key=" + keyId + ", op=" + operation
                + ", expiresAt=" + expiresAt + "]";
    }
}
