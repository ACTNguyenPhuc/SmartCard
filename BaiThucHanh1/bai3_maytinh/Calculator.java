package bai3_maytinh;

import javacard.framework.*;

/**
 * BAI 3 - Applet may tinh bo tui: cong, tru, nhan, chia
 *
 * Package AID : 11 22 33 44 55 03
 * Applet  AID : 11 22 33 44 55 03 00
 * CLA         : 0xA0
 * INS 0x00 cong | 0x01 tru | 0x02 nhan | 0x03 chia
 * Toan hang   : a = P1, b = P2 (so khong dau 0..255)
 * Ket qua     : 2 byte (short, big-endian, so am bieu dien bu 2)
 *               voi phep chia tra ve 4 byte: thuong (2 byte) + so du (2 byte)
 */
public class Calculator extends Applet {

    final static byte CALCULATOR_CLA = (byte) 0xA0;

    final static byte INS_CONG = (byte) 0x00;
    final static byte INS_TRU  = (byte) 0x01;
    final static byte INS_NHAN = (byte) 0x02;
    final static byte INS_CHIA = (byte) 0x03;

    // Ma loi tu dinh nghia: chia cho 0 (dung ma "Incorrect P1/P2")
    final static short SW_CHIA_CHO_0 = (short) 0x6A86;

    public static void install(byte[] bArray, short bOffset, byte bLength) {
        new Calculator().register(bArray, (short) (bOffset + 1), bArray[bOffset]);
    }

    public void process(APDU apdu) {
        if (selectingApplet()) {
            return;
        }

        byte[] buf = apdu.getBuffer();

        if (buf[ISO7816.OFFSET_CLA] != CALCULATOR_CLA) {
            ISOException.throwIt(ISO7816.SW_CLA_NOT_SUPPORTED);
        }

        // & 0xFF de doi byte co dau thanh so khong dau (vd 0xFF -> 255 thay vi -1)
        short a = (short) (buf[ISO7816.OFFSET_P1] & 0xFF);
        short b = (short) (buf[ISO7816.OFFSET_P2] & 0xFF);
        short res = 0;
        short outLen = 2;

        switch (buf[ISO7816.OFFSET_INS]) {
            case INS_CONG:
                res = (short) (a + b);
                break;
            case INS_TRU:
                res = (short) (a - b);
                break;
            case INS_NHAN:
                // 255 * 255 = 65025 = 0xFE01 -> van vua 2 byte (doc nhu so khong dau)
                res = (short) (a * b);
                break;
            case INS_CHIA:
                if (b == 0) {
                    ISOException.throwIt(SW_CHIA_CHO_0);
                }
                res = (short) (a / b);
                // ghi them so du vao byte 2..3
                Util.setShort(buf, (short) 2, (short) (a % b));
                outLen = 4;
                break;
            default:
                ISOException.throwIt(ISO7816.SW_INS_NOT_SUPPORTED);
        }

        // Ghi ket qua (2 byte) vao dau bo dem APDU
        Util.setShort(buf, (short) 0, res);

        // Gui ket qua len may chu: setOutgoing -> setOutgoingLength -> sendBytes
        apdu.setOutgoing();
        apdu.setOutgoingLength(outLen);
        apdu.sendBytes((short) 0, outLen);
    }
}
