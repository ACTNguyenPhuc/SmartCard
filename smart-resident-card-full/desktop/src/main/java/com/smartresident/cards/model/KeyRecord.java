package com.smartresident.cards.model;

import java.util.UUID;

/** Bản ghi card_key. publicKey = X.509 SPKI DER; fingerprint = hex thường (64 ký tự). */
public record KeyRecord(UUID keyId, UUID cardId, String keyLabel, byte[] publicKey, String algorithm, int keySize,
                        String fingerprint, String status) {}
