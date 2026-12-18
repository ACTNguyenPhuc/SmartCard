package com.smartresident.card;

import java.util.Arrays;
import java.util.HexFormat;
import java.util.UUID;

/** Kết quả GET_KEY_INFO: key_id, thuật toán (03 = RSA2048-PSS-SHA256), kích thước khóa (bit), fingerprint SHA-256 của khóa công khai. */
public record KeyInfo(UUID keyId, int algorithm, int keySizeBits, byte[] fingerprint) {

    public String fingerprintHex() { return HexFormat.of().withUpperCase().formatHex(fingerprint); }

    @Override
    public boolean equals(Object o) {
        return o instanceof KeyInfo k && keyId.equals(k.keyId) && algorithm == k.algorithm
                && keySizeBits == k.keySizeBits && Arrays.equals(fingerprint, k.fingerprint);
    }

    @Override
    public int hashCode() { return 31 * keyId.hashCode() + Arrays.hashCode(fingerprint); }

    @Override
    public String toString() { return "KeyInfo[keyId=" + keyId + ", algorithm=" + algorithm + ", bits=" + keySizeBits + "]"; }
}
