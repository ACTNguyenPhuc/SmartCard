package com.smartresident.cards.model;

import java.util.UUID;

/** Kết quả bước 7: khóa công khai đã đăng ký. publicKeyHex dạng "04 A3 9F …"; fingerprint hex hoa cách nhau bằng dấu cách. */
public record PublicKeyInfo(UUID keyId, String keyLabel, String publicKeyHex, String fingerprint) {}
