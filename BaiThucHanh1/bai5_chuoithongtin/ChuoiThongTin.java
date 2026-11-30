package bai5_chuoithongtin;

import javacard.framework.*;

/**
 * BAI 5 - Applet gui mot chuoi thong tin xuong va in tach gui lai
 *
 * Package AID : 11 22 33 44 55 05
 * Applet  AID : 11 22 33 44 55 05 00
 * CLA         : 0xA0
 *
 * INS 0x01 : nhap chuoi "MaSV|HoTen|NgaySinh|QueQuan" (ASCII, ngan cach boi '|' = 0x7C)
 * INS 0x02 : in thong tin, chon truong bang P1:
 *            P1 = 0x00 : ca chuoi
 *            P1 = 0x01 : ma sinh vien
 *            P1 = 0x02 : ho ten
 *            P1 = 0x03 : ngay sinh
 *            P1 = 0x04 : que quan
 */
public class ChuoiThongTin extends Applet {

    final static byte APPLET_CLA = (byte) 0xA0;

    final static byte INS_NHAP = (byte) 0x01;
    final static byte INS_IN   = (byte) 0x02;

    final static byte P1_CA_CHUOI = (byte) 0x00;
    final static byte SO_TRUONG   = (byte) 4;   // MSV, ho ten, ngay sinh, que quan

    final static byte PHAN_CACH = (byte) '|';
    final static short MAX_LEN = (short) 255;

    final static short SW_CHUA_CO_DU_LIEU = (short) 0x6A88;

    // Du lieu persistent (EEPROM)
    private byte[] chuoi;          // toan bo chuoi da nhap
    private short lenChuoi;        // do dai chuoi
    private short[] batDau;        // vi tri bat dau cua tung truong trong chuoi
    private short[] doDai;         // do dai cua tung truong

    // Bo dem tam trong RAM
    private byte[] tmp;
    private short[] tmpBatDau;
    private short[] tmpDoDai;

    private ChuoiThongTin() {
        chuoi = new byte[MAX_LEN];
        batDau = new short[SO_TRUONG];
        doDai = new short[SO_TRUONG];
        tmp = JCSystem.makeTransientByteArray(MAX_LEN, JCSystem.CLEAR_ON_DESELECT);
        tmpBatDau = JCSystem.makeTransientShortArray(SO_TRUONG, JCSystem.CLEAR_ON_DESELECT);
        tmpDoDai = JCSystem.makeTransientShortArray(SO_TRUONG, JCSystem.CLEAR_ON_DESELECT);
        lenChuoi = 0;
    }

    public static void install(byte[] bArray, short bOffset, byte bLength) {
        new ChuoiThongTin().register(bArray, (short) (bOffset + 1), bArray[bOffset]);
    }

    public void process(APDU apdu) {
        if (selectingApplet()) {
            return;
        }

        byte[] buf = apdu.getBuffer();

        if (buf[ISO7816.OFFSET_CLA] != APPLET_CLA) {
            ISOException.throwIt(ISO7816.SW_CLA_NOT_SUPPORTED);
        }

        switch (buf[ISO7816.OFFSET_INS]) {
            case INS_NHAP:
                nhapChuoi(apdu);
                break;
            case INS_IN:
                inThongTin(apdu, buf[ISO7816.OFFSET_P1]);
                break;
            default:
                ISOException.throwIt(ISO7816.SW_INS_NOT_SUPPORTED);
        }
    }

    /** Nhan chuoi, tach thanh 4 truong roi luu lai. */
    private void nhapChuoi(APDU apdu) {
        byte[] buf = apdu.getBuffer();
        short lc = (short) (buf[ISO7816.OFFSET_LC] & 0xFF);
        if (lc == 0 || lc > MAX_LEN) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }

        // 1. Nhan toan bo du lieu vao tmp (vong lap receiveBytes cho du lieu dai)
        short recv = apdu.setIncomingAndReceive();
        short len = 0;
        while (recv > 0) {
            Util.arrayCopyNonAtomic(buf, ISO7816.OFFSET_CDATA, tmp, len, recv);
            len += recv;
            recv = apdu.receiveBytes(ISO7816.OFFSET_CDATA);
        }

        // 2. Tach chuoi theo ky tu '|'
        short truong = 0;      // chi so truong dang xet
        short start = 0;       // vi tri bat dau truong hien tai
        for (short i = 0; i <= len; i++) {
            if (i == len || tmp[i] == PHAN_CACH) {
                // Gap ky tu phan cach hoac het chuoi -> ket thuc 1 truong
                if (truong >= SO_TRUONG || i == start) {
                    // qua nhieu truong hoac co truong rong
                    ISOException.throwIt(ISO7816.SW_WRONG_DATA);
                }
                tmpBatDau[truong] = start;
                tmpDoDai[truong] = (short) (i - start);
                truong++;
                start = (short) (i + 1);
            }
        }
        if (truong != SO_TRUONG) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }

        // 3. Luu vao EEPROM trong 1 transaction (hoac ghi het, hoac khong ghi gi)
        JCSystem.beginTransaction();
        Util.arrayCopy(tmp, (short) 0, chuoi, (short) 0, len);
        for (short k = 0; k < SO_TRUONG; k++) {
            batDau[k] = tmpBatDau[k];
            doDai[k] = tmpDoDai[k];
        }
        lenChuoi = len;
        JCSystem.commitTransaction();
    }

    /** In ca chuoi (P1 = 0) hoac tung truong (P1 = 1..4). */
    private void inThongTin(APDU apdu, byte p1) {
        if (lenChuoi == 0) {
            ISOException.throwIt(SW_CHUA_CO_DU_LIEU);
        }

        short off;
        short len;
        if (p1 == P1_CA_CHUOI) {
            off = 0;
            len = lenChuoi;
        } else if (p1 >= 1 && p1 <= SO_TRUONG) {
            off = batDau[(short) (p1 - 1)];
            len = doDai[(short) (p1 - 1)];
        } else {
            ISOException.throwIt(ISO7816.SW_INCORRECT_P1P2);
            return; // khong bao gio toi day, chi de trinh bien dich biet off/len da gan
        }

        apdu.setOutgoing();
        apdu.setOutgoingLength(len);
        apdu.sendBytesLong(chuoi, off, len);
    }
}
