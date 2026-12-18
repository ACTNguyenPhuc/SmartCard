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
    /** Đệm RAM (stage) cho PERSONALIZE/PERSONALIZE_RESTORE: khóa Recovery 259 B, mkT, W_DEK. */
    public static final int INS_STAGE_WRITE = 0x62;
    /** Xuất bản mã khóa để backend lưu: P1=0 W_recovery[256], P1=1 W_DEK[60]. */
    public static final int INS_EXPORT_ESCROW = 0x63;
    /** Khôi phục sang thẻ mới BLANK: sinh khóa vận chuyển -> lấy public -> PERSONALIZE_RESTORE. */
    public static final int INS_RESTORE_BEGIN = 0x64;
    public static final int INS_GET_TRANSPORT_KEY = 0x65;
    public static final int INS_PERSONALIZE_RESTORE = 0x66;
    /** Ảnh chân dung 64x64 xám JPEG trên thẻ, mã hóa AES-256-GCM theo khối 192 B (docs/APDU_SPEC.md v2). */
    public static final int INS_GET_PHOTO_INFO = 0x70;
    public static final int INS_PHOTO_BEGIN = 0x71;
    public static final int INS_PHOTO_WRITE = 0x72;
    public static final int INS_PHOTO_COMMIT = 0x73;
    public static final int INS_PHOTO_READ = 0x74;
    public static final int INS_PHOTO_DELETE = 0x75;
    /** Thông tin cư dân trên thẻ, mã hóa AES-256-GCM theo khối 192 B (docs/APDU_SPEC.md v2). */
    public static final int INS_INFO_WRITE = 0x80;
    public static final int INS_INFO_COMMIT = 0x81;
    public static final int INS_INFO_READ = 0x82;
    public static final int INS_INFO_STATUS = 0x83;
    public static final int INS_INFO_DELETE = 0x85;
    /** Đối tượng mã hóa nguyên văn (bản mã): đọc để sao lưu, nhập lại khi khôi phục sang thẻ mới. */
    public static final int INS_OBJ_RAW_READ = 0x90;
    public static final int INS_OBJ_RAW_BEGIN = 0x91;
    public static final int INS_OBJ_RAW_WRITE = 0x92;
    public static final int INS_OBJ_RAW_COMMIT = 0x93;

    public static final int STATE_BLANK = 0x00;
    public static final int STATE_INITIALIZED = 0x01;
    public static final int STATE_ACTIVE = 0x02;
    public static final int STATE_BLOCKED = 0x03;

    /** bit0: cư dân phải đổi PIN (PIN mặc định công khai) — thẻ chặn đọc dữ liệu và ký giao dịch cho tới khi đổi. */
    public static final int FLAG_PIN_MUST_CHANGE = 0x01;
    /** bit1: thẻ đã có W_recovery (khóa MK đã được bọc cho khóa Recovery). */
    public static final int FLAG_ESCROW_PRESENT = 0x02;

    /** Thuật toán khóa trên thẻ (GET_KEY_INFO): RSA-2048, RSASSA-PSS (SHA-256, MGF1-SHA-256, salt 32 B). */
    public static final int ALG_RSA2048_PSS_SHA256 = 0x03;

    public static final int APPLET_VER_MAJOR = 2;
    public static final int APPLET_VER_MINOR = 0;
    public static final int CARD_INFO_LEN = 24;

    public static final int PIN_MIN_LEN = 6;
    public static final int PIN_MAX_LEN = 8;
    public static final int PIN_MAX_TRIES = 3;
    /** PUK: 8–16 chữ số. {@code PUK_LEN} giữ lại làm độ dài tối thiểu cho mã cũ. */
    public static final int PUK_MIN_LEN = 8;
    public static final int PUK_MAX_LEN = 16;
    public static final int PUK_LEN = PUK_MIN_LEN;
    public static final int PUK_MAX_TRIES = 5;
    /** Số vòng PBKDF2 hợp lệ trong PERSONALIZE (u16). */
    public static final int KDF_ITER_MIN = 1000;
    public static final int KDF_ITER_MAX = 65535;
    /** Đệm RAM stage trên thẻ và kích thước mỗi STAGE_WRITE. */
    public static final int STAGE_SIZE = 608;
    public static final int STAGE_CHUNK = 200;
    /** Bọc khóa: iv[12] || ciphertext[32] || tag[16]. */
    public static final int GCM_IV_LEN = 12;
    public static final int GCM_TAG_LEN = 16;
    public static final int KEY_LEN = 32;
    public static final int WRAP_LEN = GCM_IV_LEN + KEY_LEN + GCM_TAG_LEN;
    /** Một thành phần CRT của khóa riêng RSA-2048 (P, Q, DP1, DQ1, PQ) trong W_AUTH. */
    public static final int AUTH_COMPONENT_LEN = 128;
    /** W_AUTH = iv[12] ‖ AES-256-GCM(MK, P‖Q‖DP1‖DQ1‖PQ = 640 B) ‖ tag[16] = 668 B, AAD "SRC.AUTH". */
    public static final int W_AUTH_LEN = GCM_IV_LEN + 5 * AUTH_COMPONENT_LEN + GCM_TAG_LEN;
    public static final int W_RECOVERY_LEN = 256;
    /** Loại đối tượng dữ liệu mã hóa (P1 của OBJ_RAW_*, byte type trong AAD). */
    public static final int OBJ_INFO = 0x01;
    public static final int OBJ_PHOTO = 0x02;
    /** Dung lượng một lần OBJ_RAW_READ (≤ 240) và một lần OBJ_RAW_WRITE (≤ 190 byte bản mã, sau offset[2]). */
    public static final int OBJ_RAW_READ_CHUNK = 240;
    public static final int OBJ_RAW_WRITE_CHUNK = 190;
    /** Kích thước khối mã hóa của ảnh/thông tin (bản rõ). */
    public static final int BLOCK = 192;
    public static final int PREFIX_LEN = 8;
    public static final int MAX_PAYLOAD = 240;
    /** Khóa công khai RSA: modulus 256 byte (P1=0) + exponent 3 byte (P1=1); dạng "thô" = modulus || exponent. */
    public static final int RSA_MODULUS_LEN = 256;
    public static final int RSA_EXPONENT_LEN = 3;
    public static final int PUBLIC_KEY_LEN = RSA_MODULUS_LEN + RSA_EXPONENT_LEN;
    public static final int SIGNATURE_LEN = 256;
    public static final int AES_BLOCK = 16;
    /** Thông tin cư dân: dung lượng tối đa, kích thước mỗi APDU ghi (≤ 200) và đọc (một khối 192 B). */
    public static final int INFO_MAX = 480;
    public static final int INFO_WRITE_CHUNK = 200;
    public static final int INFO_READ_CHUNK = BLOCK;
    public static final int INFO_STATUS_LEN = 5;
    /** Ảnh trên thẻ: dung lượng tối đa, kích thước mỗi APDU ghi/đọc, độ dài mã nhận dạng (SHA-256 cắt 8 byte), dự phòng bộ nhớ. */
    public static final int PHOTO_MAX = 3072;
    public static final int PHOTO_CHUNK = BLOCK;   // offset là bội 192: thẻ mã hóa AES-GCM từng khối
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
    /** 6A86: P1/P2 sai. */
    public static final int SW_INCORRECT_P1P2 = 0x6A86;
    public static final int SW_INS_NOT_SUPPORTED = 0x6D00;
    public static final int SW_CLA_NOT_SUPPORTED = 0x6E00;
    public static final int SW_UNKNOWN = 0x6F00;
    /** 63Cx: sai, còn x lần. */
    public static final int SW_VERIFY_FAILED_BASE = 0x63C0;

    /** Kích thước vùng lưu đối tượng mã hóa: {@code prefix[8] + len + 16·⌈len/192⌉} (mỗi khối 192 B có tag GCM 16 B). */
    public static int objectStorageSize(int len) {
        return PREFIX_LEN + len + GCM_TAG_LEN * ((len + BLOCK - 1) / BLOCK);
    }

    /** Số byte bản rõ lớn nhất chứa được trong vùng lưu {@code storageBytes} byte (ngược của {@link #objectStorageSize}). */
    public static int plainCapacityOf(int storageBytes) {
        int rest = storageBytes - PREFIX_LEN;
        if (rest <= GCM_TAG_LEN) {
            return 0;
        }
        int full = rest / (BLOCK + GCM_TAG_LEN);
        int rem = rest - full * (BLOCK + GCM_TAG_LEN);
        return full * BLOCK + Math.max(0, rem - GCM_TAG_LEN);
    }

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

    /** PUK hợp lệ: 8–16 chữ số ASCII. */
    public static boolean isPukFormat(byte[] puk, int off, int len) {
        return len >= PUK_MIN_LEN && len <= PUK_MAX_LEN && isDigits(puk, off, len);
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
