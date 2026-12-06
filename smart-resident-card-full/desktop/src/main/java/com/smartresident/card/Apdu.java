package com.smartresident.card;

import java.util.HexFormat;

/**
 * Hằng số và tiện ích dựng/đọc APDU theo docs/APDU_SPEC.md. Dùng chung cho CardService và thẻ ảo.
 */
public final class Apdu {
    private Apdu() { }

    /** AID applet: F0 53 52 43 41 52 44 01. */
    public static final byte[] AID = {(byte) 0xF0, 0x53, 0x52, 0x43, 0x41, 0x52, 0x44, 0x01};
    public static final int CLA = 0xB0;

    public static final int INS_GET_CARD_INFO = 0x10;
    public static final int INS_GET_CARD_STATE = 0x11;
    public static final int INS_VERIFY_PIN = 0x20;
    public static final int INS_CHANGE_PIN = 0x21;
    public static final int INS_UNBLOCK_PIN = 0x22;
    public static final int INS_GET_PUBLIC_KEY = 0x30;
    public static final int INS_GET_KEY_INFO = 0x31;
    public static final int INS_SIGN_CHALLENGE = 0x40;
    public static final int INS_SIGN_TRANSACTION = 0x41;
    public static final int INS_RESET_SESSION = 0x50;
    public static final int INS_PERSONALIZE = 0x60;
    public static final int INS_SET_CARD_STATE = 0x61;
    /** Ảnh chân dung 64x64 xám JPEG trên thẻ (xem docs/APDU_SPEC.md mục "Ảnh"). */
    public static final int INS_GET_PHOTO_INFO = 0x70;
    public static final int INS_PHOTO_BEGIN = 0x71;
    public static final int INS_PHOTO_WRITE = 0x72;
    public static final int INS_PHOTO_COMMIT = 0x73;
    public static final int INS_PHOTO_READ = 0x74;
    public static final int INS_PHOTO_DELETE = 0x75;

    public static final int STATE_BLANK = 0x00;
    public static final int STATE_INITIALIZED = 0x01;
    public static final int STATE_ACTIVE = 0x02;
    public static final int STATE_BLOCKED = 0x03;

    public static final int FLAG_PIN_MUST_CHANGE = 0x01;

    public static final int ALG_ECDSA_P256_SHA256 = 0x01;

    public static final int PIN_MIN_LEN = 6;
    public static final int PIN_MAX_LEN = 8;
    public static final int PIN_MAX_TRIES = 3;
    public static final int PUK_LEN = 8;
    public static final int PUK_MAX_TRIES = 5;
    public static final int MAX_PAYLOAD = 240;
    public static final int PUBLIC_KEY_LEN = 65;
    /** Ảnh trên thẻ: dung lượng tối đa, kích thước mỗi APDU ghi/đọc, độ dài mã nhận dạng (SHA-256 cắt 8 byte), dự phòng bộ nhớ. */
    public static final int PHOTO_MAX = 3072;
    public static final int PHOTO_CHUNK = 200;
    public static final int PHOTO_TAG_LEN = 8;
    public static final int PHOTO_RESERVE = 256;
    public static final int PHOTO_INFO_LEN = 17;

    public static final int SW_OK = 0x9000;
    public static final int SW_WRONG_LENGTH = 0x6700;
    public static final int SW_SECURITY_NOT_SATISFIED = 0x6982;
    public static final int SW_AUTH_BLOCKED = 0x6983;
    public static final int SW_CONDITIONS_NOT_SATISFIED = 0x6985;
    public static final int SW_WRONG_DATA = 0x6A80;
    public static final int SW_NOT_FOUND = 0x6A82;
    /** 6A84: không đủ bộ nhớ bền để lưu ảnh. */
    public static final int SW_FILE_FULL = 0x6A84;
    public static final int SW_INS_NOT_SUPPORTED = 0x6D00;
    public static final int SW_CLA_NOT_SUPPORTED = 0x6E00;
    public static final int SW_UNKNOWN = 0x6F00;
    /** 63Cx: sai, còn x lần. */
    public static final int SW_VERIFY_FAILED_BASE = 0x63C0;

    public static boolean isStateName(int s) { return s >= STATE_BLANK && s <= STATE_BLOCKED; }

    public static String stateName(int state) {
        return switch (state) {
            case STATE_BLANK -> "BLANK";
            case STATE_INITIALIZED -> "INITIALIZED";
            case STATE_ACTIVE -> "ACTIVE";
            case STATE_BLOCKED -> "BLOCKED";
            default -> "UNKNOWN(" + state + ")";
        };
    }

    /** SELECT theo AID: 00 A4 04 00 08 AID. */
    public static byte[] selectCommand() {
        byte[] c = new byte[5 + AID.length];
        c[0] = 0x00; c[1] = (byte) 0xA4; c[2] = 0x04; c[3] = 0x00; c[4] = (byte) AID.length;
        System.arraycopy(AID, 0, c, 5, AID.length);
        return c;
    }

    /**
     * Dựng short APDU CLA=B0. data == null/rỗng: không có Lc. expectResponse: thêm Le=00 (tối đa 256 byte).
     */
    public static byte[] command(int ins, int p1, int p2, byte[] data, boolean expectResponse) {
        int lc = data == null ? 0 : data.length;
        if (lc > 255) {
            throw new IllegalArgumentException("Lc > 255");
        }
        int len = 4 + (lc > 0 ? 1 + lc : 0) + (expectResponse ? 1 : 0);
        byte[] c = new byte[len];
        c[0] = (byte) CLA; c[1] = (byte) ins; c[2] = (byte) p1; c[3] = (byte) p2;
        int o = 4;
        if (lc > 0) {
            c[o++] = (byte) lc;
            System.arraycopy(data, 0, c, o, lc);
            o += lc;
        }
        if (expectResponse) {
            c[o] = 0x00;
        }
        return c;
    }

    /** SW1SW2 của phản hồi (2 byte cuối); -1 nếu phản hồi quá ngắn. */
    public static int sw(byte[] response) {
        if (response == null || response.length < 2) {
            return -1;
        }
        return ((response[response.length - 2] & 0xFF) << 8) | (response[response.length - 1] & 0xFF);
    }

    /** Dữ liệu phản hồi (bỏ 2 byte SW). */
    public static byte[] data(byte[] response) {
        byte[] d = new byte[Math.max(0, response.length - 2)];
        System.arraycopy(response, 0, d, 0, d.length);
        return d;
    }

    public static String swHex(int sw) { return String.format("%04X", sw & 0xFFFF); }

    public static String hex(byte[] b) { return HexFormat.ofDelimiter(" ").withUpperCase().formatHex(b); }

    /** PIN hợp lệ: 6–8 chữ số ASCII. */
    public static boolean isPinFormat(byte[] pin, int off, int len) {
        if (len < PIN_MIN_LEN || len > PIN_MAX_LEN) {
            return false;
        }
        for (int i = off; i < off + len; i++) {
            if (pin[i] < '0' || pin[i] > '9') {
                return false;
            }
        }
        return true;
    }

    public static boolean isDigits(byte[] b, int off, int len) {
        for (int i = off; i < off + len; i++) {
            if (b[i] < '0' || b[i] > '9') {
                return false;
            }
        }
        return true;
    }
}
