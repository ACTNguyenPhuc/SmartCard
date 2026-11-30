package smartresident;

import javacard.framework.APDU;
import javacard.framework.Applet;
import javacard.framework.ISO7816;
import javacard.framework.ISOException;
import javacard.framework.JCSystem;
import javacard.framework.OwnerPIN;
import javacard.framework.Util;

/**
 * Smart Resident Card - Giai đoạn 1: nền tảng thẻ.
 *
 * AID : F0 53 52 43 41 52 44 01  ("SRCARD" + 01)
 * CLA : 0xB0
 *
 * INS  Tên             Dữ liệu vào                                   Dữ liệu ra   Yêu cầu
 * 0x01 INIT            [lenCode][code][lenPin][pin][lenPuk][puk(8)]  -            chưa khởi tạo
 * 0x02 VERIFY_PIN      pin (4..8 byte)                               -            đã khởi tạo
 * 0x03 CHANGE_PIN      [lenOld][old][lenNew][new]                    -            đã khởi tạo
 * 0x04 UNBLOCK_PIN     puk(8) + pinMới(4..8)                         -            đã khởi tạo
 * 0x05 RESET_CARD      puk(8)                                        -            đã khởi tạo
 * 0x06 GET_STATUS      -                                             5 byte       -
 * 0x07 GET_CODE        -                                             mã cư dân    đã khởi tạo
 * 0x08 LOGOUT          -                                             -            -
 * 0x10 WRITE_INFO      P1=0 chunk đầu / P1=1 chunk tiếp              -            PIN đã xác thực
 * 0x11 READ_INFO       P1P2 = offset, Le = số byte                   chunk        PIN đã xác thực
 * 0x12 GET_INFO_LEN    -                                             2 byte       PIN đã xác thực
 *
 * GET_STATUS trả về: [initialized][pinValidated][pinTriesLeft][pukTriesLeft][hasInfo]
 *
 * Mã lỗi: 63Cx = sai PIN/PUK (x = số lần còn lại), 6983 = PIN/PUK bị khóa,
 *         6982 = chưa xác thực PIN, 6985 = sai trạng thái thẻ, 6A84 = hết bộ nhớ.
 */
public class SmartResidentApplet extends Applet {

    private static final byte CLA_APP = (byte) 0xB0;

    private static final byte INS_INIT = (byte) 0x01;
    private static final byte INS_VERIFY_PIN = (byte) 0x02;
    private static final byte INS_CHANGE_PIN = (byte) 0x03;
    private static final byte INS_UNBLOCK_PIN = (byte) 0x04;
    private static final byte INS_RESET_CARD = (byte) 0x05;
    private static final byte INS_GET_STATUS = (byte) 0x06;
    private static final byte INS_GET_CODE = (byte) 0x07;
    private static final byte INS_LOGOUT = (byte) 0x08;
    private static final byte INS_WRITE_INFO = (byte) 0x10;
    private static final byte INS_READ_INFO = (byte) 0x11;
    private static final byte INS_GET_INFO_LEN = (byte) 0x12;

    private static final byte PIN_TRY_LIMIT = (byte) 3;
    private static final byte PUK_TRY_LIMIT = (byte) 5;
    private static final short PIN_MIN = (short) 4;
    private static final short PIN_MAX = (short) 8;
    private static final short PUK_LEN = (short) 8;
    private static final short CODE_MAX = (short) 16;
    private static final short INFO_MAX = (short) 480;

    private static final short SW_PIN_FAILED = (short) 0x63C0;
    private static final short SW_AUTH_BLOCKED = (short) 0x6983;

    private final OwnerPIN userPin;
    private final OwnerPIN pukPin;
    private final byte[] code;
    private final byte[] info;
    private short codeLen;
    private short infoLen;
    private boolean initialized;

    private SmartResidentApplet() {
        userPin = new OwnerPIN(PIN_TRY_LIMIT, (byte) PIN_MAX);
        pukPin = new OwnerPIN(PUK_TRY_LIMIT, (byte) PUK_LEN);
        code = new byte[CODE_MAX];
        info = new byte[INFO_MAX];
        codeLen = 0;
        infoLen = 0;
        initialized = false;
    }

    public static void install(byte[] bArray, short bOffset, byte bLength) {
        new SmartResidentApplet().register(bArray, (short) (bOffset + 1), bArray[bOffset]);
    }

    public void deselect() {
        userPin.reset();
        pukPin.reset();
    }

    public void process(APDU apdu) {
        if (selectingApplet()) {
            return;
        }
        byte[] buf = apdu.getBuffer();
        if (buf[ISO7816.OFFSET_CLA] != CLA_APP) {
            ISOException.throwIt(ISO7816.SW_CLA_NOT_SUPPORTED);
        }
        switch (buf[ISO7816.OFFSET_INS]) {
            case INS_INIT:
                initCard(apdu);
                break;
            case INS_VERIFY_PIN:
                verifyPin(apdu);
                break;
            case INS_CHANGE_PIN:
                changePin(apdu);
                break;
            case INS_UNBLOCK_PIN:
                unblockPin(apdu);
                break;
            case INS_RESET_CARD:
                resetCard(apdu);
                break;
            case INS_GET_STATUS:
                getStatus(apdu);
                break;
            case INS_GET_CODE:
                getCode(apdu);
                break;
            case INS_LOGOUT:
                userPin.reset();
                break;
            case INS_WRITE_INFO:
                writeInfo(apdu);
                break;
            case INS_READ_INFO:
                readInfo(apdu);
                break;
            case INS_GET_INFO_LEN:
                getInfoLen(apdu);
                break;
            default:
                ISOException.throwIt(ISO7816.SW_INS_NOT_SUPPORTED);
        }
    }

    // ------------------------------------------------------------------ helpers

    /** Nhận toàn bộ dữ liệu của lệnh (Lc phải nằm trọn trong APDU buffer). */
    private short receive(APDU apdu) {
        byte[] buf = apdu.getBuffer();
        short lc = (short) (buf[ISO7816.OFFSET_LC] & 0x00FF);
        short read = apdu.setIncomingAndReceive();
        if (read != lc) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        return lc;
    }

    private void requireInitialized() {
        if (!initialized) {
            ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
        }
    }

    private void requirePin() {
        requireInitialized();
        if (!userPin.isValidated()) {
            ISOException.throwIt(ISO7816.SW_SECURITY_STATUS_NOT_SATISFIED);
        }
    }

    /** Ném 63Cx hoặc 6983 sau khi kiểm tra PIN/PUK thất bại. */
    private void throwFailed(OwnerPIN p) {
        short left = p.getTriesRemaining();
        if (left == 0) {
            ISOException.throwIt(SW_AUTH_BLOCKED);
        }
        ISOException.throwIt((short) (SW_PIN_FAILED + left));
    }

    // ------------------------------------------------------------------ commands

    private void initCard(APDU apdu) {
        if (initialized) {
            ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
        }
        byte[] buf = apdu.getBuffer();
        short lc = receive(apdu);
        short off = ISO7816.OFFSET_CDATA;
        short end = (short) (off + lc);
        if (lc < 3) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }

        short cLen = (short) (buf[off] & 0x00FF);
        off++;
        short cOff = off;
        off += cLen;
        if (cLen == 0 || cLen > CODE_MAX || off >= end) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }

        short pLen = (short) (buf[off] & 0x00FF);
        off++;
        short pOff = off;
        off += pLen;
        if (pLen < PIN_MIN || pLen > PIN_MAX || off >= end) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }

        short kLen = (short) (buf[off] & 0x00FF);
        off++;
        short kOff = off;
        off += kLen;
        if (kLen != PUK_LEN || off != end) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }

        JCSystem.beginTransaction();
        Util.arrayCopy(buf, cOff, code, (short) 0, cLen);
        codeLen = cLen;
        userPin.update(buf, pOff, (byte) pLen);
        pukPin.update(buf, kOff, (byte) kLen);
        infoLen = 0;
        initialized = true;
        JCSystem.commitTransaction();

        Util.arrayFillNonAtomic(buf, ISO7816.OFFSET_CDATA, lc, (byte) 0);
    }

    private void verifyPin(APDU apdu) {
        requireInitialized();
        if (userPin.getTriesRemaining() == 0) {
            ISOException.throwIt(SW_AUTH_BLOCKED);
        }
        byte[] buf = apdu.getBuffer();
        short lc = receive(apdu);
        if (lc < PIN_MIN || lc > PIN_MAX) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        if (!userPin.check(buf, ISO7816.OFFSET_CDATA, (byte) lc)) {
            throwFailed(userPin);
        }
    }

    private void changePin(APDU apdu) {
        requireInitialized();
        if (userPin.getTriesRemaining() == 0) {
            ISOException.throwIt(SW_AUTH_BLOCKED);
        }
        byte[] buf = apdu.getBuffer();
        short lc = receive(apdu);
        short off = ISO7816.OFFSET_CDATA;
        short end = (short) (off + lc);
        if (lc < 2) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }

        short oLen = (short) (buf[off] & 0x00FF);
        off++;
        short oOff = off;
        off += oLen;
        if (oLen < PIN_MIN || oLen > PIN_MAX || off >= end) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
        short nLen = (short) (buf[off] & 0x00FF);
        off++;
        short nOff = off;
        off += nLen;
        if (nLen < PIN_MIN || nLen > PIN_MAX || off != end) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }

        if (!userPin.check(buf, oOff, (byte) oLen)) {
            throwFailed(userPin);
        }
        userPin.update(buf, nOff, (byte) nLen);
        // update() xóa trạng thái đã xác thực -> xác thực lại bằng PIN mới.
        userPin.check(buf, nOff, (byte) nLen);
        Util.arrayFillNonAtomic(buf, ISO7816.OFFSET_CDATA, lc, (byte) 0);
    }

    private void unblockPin(APDU apdu) {
        requireInitialized();
        if (pukPin.getTriesRemaining() == 0) {
            ISOException.throwIt(SW_AUTH_BLOCKED);
        }
        byte[] buf = apdu.getBuffer();
        short lc = receive(apdu);
        short newLen = (short) (lc - PUK_LEN);
        if (newLen < PIN_MIN || newLen > PIN_MAX) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        if (!pukPin.check(buf, ISO7816.OFFSET_CDATA, (byte) PUK_LEN)) {
            throwFailed(pukPin);
        }
        pukPin.reset();
        userPin.update(buf, (short) (ISO7816.OFFSET_CDATA + PUK_LEN), (byte) newLen);
        userPin.resetAndUnblock();
        Util.arrayFillNonAtomic(buf, ISO7816.OFFSET_CDATA, lc, (byte) 0);
    }

    private void resetCard(APDU apdu) {
        requireInitialized();
        if (pukPin.getTriesRemaining() == 0) {
            ISOException.throwIt(SW_AUTH_BLOCKED);
        }
        byte[] buf = apdu.getBuffer();
        short lc = receive(apdu);
        if (lc != PUK_LEN) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        if (!pukPin.check(buf, ISO7816.OFFSET_CDATA, (byte) PUK_LEN)) {
            throwFailed(pukPin);
        }
        Util.arrayFillNonAtomic(info, (short) 0, INFO_MAX, (byte) 0);
        Util.arrayFillNonAtomic(code, (short) 0, CODE_MAX, (byte) 0);
        JCSystem.beginTransaction();
        initialized = false;
        codeLen = 0;
        infoLen = 0;
        JCSystem.commitTransaction();
        userPin.reset();
        pukPin.reset();
    }

    private void getStatus(APDU apdu) {
        byte[] buf = apdu.getBuffer();
        buf[0] = (byte) 0;
        buf[1] = (byte) 0;
        buf[2] = (byte) 0;
        buf[3] = (byte) 0;
        buf[4] = (byte) 0;
        if (initialized) {
            buf[0] = (byte) 1;
            if (userPin.isValidated()) {
                buf[1] = (byte) 1;
            }
            buf[2] = userPin.getTriesRemaining();
            buf[3] = pukPin.getTriesRemaining();
            if (infoLen > 0) {
                buf[4] = (byte) 1;
            }
        }
        apdu.setOutgoingAndSend((short) 0, (short) 5);
    }

    private void getCode(APDU apdu) {
        requireInitialized();
        byte[] buf = apdu.getBuffer();
        Util.arrayCopyNonAtomic(code, (short) 0, buf, (short) 0, codeLen);
        apdu.setOutgoingAndSend((short) 0, codeLen);
    }

    private void writeInfo(APDU apdu) {
        requirePin();
        byte[] buf = apdu.getBuffer();
        byte p1 = buf[ISO7816.OFFSET_P1];
        short lc = receive(apdu);
        short start;
        if (p1 == (byte) 0x00) {
            start = 0;
        } else if (p1 == (byte) 0x01) {
            start = infoLen;
        } else {
            ISOException.throwIt(ISO7816.SW_INCORRECT_P1P2);
            return;
        }
        if ((short) (start + lc) > INFO_MAX) {
            ISOException.throwIt(ISO7816.SW_FILE_FULL);
        }
        Util.arrayCopyNonAtomic(buf, ISO7816.OFFSET_CDATA, info, start, lc);
        infoLen = (short) (start + lc);
    }

    private void readInfo(APDU apdu) {
        requirePin();
        byte[] buf = apdu.getBuffer();
        short offset = Util.makeShort(buf[ISO7816.OFFSET_P1], buf[ISO7816.OFFSET_P2]);
        if (offset < 0 || offset > infoLen) {
            ISOException.throwIt(ISO7816.SW_INCORRECT_P1P2);
        }
        short le = apdu.setOutgoing();
        short n = (short) (infoLen - offset);
        if (le > 0 && n > le) {
            n = le;
        }
        if (n > 255) {
            n = 255;
        }
        apdu.setOutgoingLength(n);
        apdu.sendBytesLong(info, offset, n);
    }

    private void getInfoLen(APDU apdu) {
        requirePin();
        byte[] buf = apdu.getBuffer();
        Util.setShort(buf, (short) 0, infoLen);
        apdu.setOutgoingAndSend((short) 0, (short) 2);
    }
}
