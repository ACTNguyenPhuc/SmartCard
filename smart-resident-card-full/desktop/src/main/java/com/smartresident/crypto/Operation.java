package com.smartresident.crypto;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;

/** Mã thao tác 2 byte trong payload ký (tag 01) — docs/APDU_SPEC.md. */
public enum Operation {
    CARD_AUTH(0x0001),
    CARD_PRESENCE(0x0002),
    PAYMENT(0x0003),
    PARCEL_HANDOVER(0x0004),
    FACILITY_CHECKIN(0x0005),
    FACILITY_CHECKOUT(0x0006),
    TOPUP(0x0007);

    private final int code;

    Operation(int code) { this.code = code; }

    /** Mã số (0x0001..0x0007). */
    public int code() { return code; }

    /** 2 byte big-endian. */
    public byte[] bytes() { return new byte[] {(byte) (code >> 8), (byte) code}; }

    public static Operation fromCode(int code) {
        for (Operation o : values()) {
            if (o.code == code) {
                return o;
            }
        }
        throw new AppException(ErrorCode.VALIDATION_ERROR, "Mã thao tác không hợp lệ: " + String.format("%04X", code & 0xFFFF));
    }

    public static Operation fromBytes(byte[] b) {
        if (b == null || b.length != 2) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Mã thao tác phải gồm 2 byte.");
        }
        return fromCode(((b[0] & 0xFF) << 8) | (b[1] & 0xFF));
    }
}
