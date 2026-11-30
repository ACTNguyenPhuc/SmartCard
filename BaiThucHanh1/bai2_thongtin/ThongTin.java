package bai2_thongtin;

import javacard.framework.*;

/**
 * BAI 2 - Applet co 3 chuc nang, gia tri cac truong duoc fix san tu dau
 *
 * Package AID : 11 22 33 44 55 02
 * Applet  AID : 11 22 33 44 55 02 00
 * CLA         : 0xA0
 * INS 0x01    : in ra ho ten
 * INS 0x02    : in ra ngay sinh
 * INS 0x03    : in ra ho ten va ngay sinh
 */
public class ThongTin extends Applet {

    final static byte THONGTIN_CLA = (byte) 0xA0;

    final static byte INS_HO_TEN    = (byte) 0x01;
    final static byte INS_NGAY_SINH = (byte) 0x02;
    final static byte INS_CA_HAI    = (byte) 0x03;

    // Du lieu fix san (ASCII). Ban co the sua thanh ten / ngay sinh cua minh.
    private static final byte[] HO_TEN = {
        'N', 'g', 'u', 'y', 'e', 'n', ' ', 'V', 'a', 'n', ' ', 'A'
    };
    private static final byte[] NGAY_SINH = {
        '0', '1', '/', '0', '1', '/', '2', '0', '0', '3'
    };
    // Ky tu phan cach khi in ca 2 truong
    private static final byte[] PHAN_CACH = {' ', '-', ' '};

    public static void install(byte[] bArray, short bOffset, byte bLength) {
        new ThongTin().register(bArray, (short) (bOffset + 1), bArray[bOffset]);
    }

    public void process(APDU apdu) {
        if (selectingApplet()) {
            return;
        }

        byte[] buf = apdu.getBuffer();

        if (buf[ISO7816.OFFSET_CLA] != THONGTIN_CLA) {
            ISOException.throwIt(ISO7816.SW_CLA_NOT_SUPPORTED);
        }

        short lenTen = (short) HO_TEN.length;
        short lenNs  = (short) NGAY_SINH.length;
        short lenPc  = (short) PHAN_CACH.length;

        switch (buf[ISO7816.OFFSET_INS]) {
            case INS_HO_TEN:
                apdu.setOutgoing();
                apdu.setOutgoingLength(lenTen);
                apdu.sendBytesLong(HO_TEN, (short) 0, lenTen);
                break;

            case INS_NGAY_SINH:
                apdu.setOutgoing();
                apdu.setOutgoingLength(lenNs);
                apdu.sendBytesLong(NGAY_SINH, (short) 0, lenNs);
                break;

            case INS_CA_HAI:
                // Gui du lieu tu nhieu vi tri khac nhau -> dung sendBytesLong nhieu lan
                apdu.setOutgoing();
                apdu.setOutgoingLength((short) (lenTen + lenPc + lenNs));
                apdu.sendBytesLong(HO_TEN, (short) 0, lenTen);
                apdu.sendBytesLong(PHAN_CACH, (short) 0, lenPc);
                apdu.sendBytesLong(NGAY_SINH, (short) 0, lenNs);
                break;

            default:
                ISOException.throwIt(ISO7816.SW_INS_NOT_SUPPORTED);
        }
    }
}
