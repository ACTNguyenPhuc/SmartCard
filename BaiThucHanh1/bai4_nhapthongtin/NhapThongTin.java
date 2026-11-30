package bai4_nhapthongtin;

import javacard.framework.*;

/**
 * BAI 4 - Applet nhap thong tin tu ban phim va gui thong tin
 *
 * Package AID : 11 22 33 44 55 04
 * Applet  AID : 11 22 33 44 55 04 00
 * CLA         : 0xA0
 *
 * Lenh nhap (du lieu nam trong truong DATA cua APDU, ma ASCII):
 *   INS 0x10 : nhap ho ten
 *   INS 0x11 : nhap ngay sinh
 *   INS 0x12 : nhap ca ho ten va ngay sinh trong 1 lenh, ngan cach boi '|' (0x7C)
 *
 * Lenh in:
 *   INS 0x20, P1 = 0x01 : Case 1 - in ho ten
 *   INS 0x20, P1 = 0x02 : Case 2 - in ngay sinh
 *   INS 0x20, P1 = 0x03 : Case 3 - in ca ho ten va ngay sinh ("hoten|ngaysinh")
 */
public class NhapThongTin extends Applet {

    final static byte APPLET_CLA = (byte) 0xA0;

    final static byte INS_NHAP_HO_TEN    = (byte) 0x10;
    final static byte INS_NHAP_NGAY_SINH = (byte) 0x11;
    final static byte INS_NHAP_CA_HAI    = (byte) 0x12;
    final static byte INS_IN             = (byte) 0x20;

    final static byte CASE_HO_TEN    = (byte) 0x01;
    final static byte CASE_NGAY_SINH = (byte) 0x02;
    final static byte CASE_CA_HAI    = (byte) 0x03;

    final static byte PHAN_CACH = (byte) '|';

    final static short MAX_HO_TEN    = (short) 64;
    final static short MAX_NGAY_SINH = (short) 16;

    // Ma loi tu dinh nghia: chua nhap du lieu
    final static short SW_CHUA_CO_DU_LIEU = (short) 0x6A88;

    // Du lieu luu trong bo nho EEPROM (persistent) -> van con sau khi rut the
    private byte[] hoTen;
    private byte[] ngaySinh;
    private short lenHoTen;
    private short lenNgaySinh;

    // Bo dem tam trong RAM (transient) dung de nhan du lieu
    private byte[] tmp;

    private NhapThongTin() {
        hoTen = new byte[MAX_HO_TEN];
        ngaySinh = new byte[MAX_NGAY_SINH];
        tmp = JCSystem.makeTransientByteArray((short) (MAX_HO_TEN + 1 + MAX_NGAY_SINH),
                JCSystem.CLEAR_ON_DESELECT);
        lenHoTen = 0;
        lenNgaySinh = 0;
    }

    public static void install(byte[] bArray, short bOffset, byte bLength) {
        new NhapThongTin().register(bArray, (short) (bOffset + 1), bArray[bOffset]);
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
            case INS_NHAP_HO_TEN: {
                short len = nhanDuLieu(apdu, MAX_HO_TEN);
                Util.arrayCopy(tmp, (short) 0, hoTen, (short) 0, len);
                lenHoTen = len;
                break;
            }
            case INS_NHAP_NGAY_SINH: {
                short len = nhanDuLieu(apdu, MAX_NGAY_SINH);
                Util.arrayCopy(tmp, (short) 0, ngaySinh, (short) 0, len);
                lenNgaySinh = len;
                break;
            }
            case INS_NHAP_CA_HAI:
                nhapCaHai(apdu);
                break;
            case INS_IN:
                inThongTin(apdu, buf[ISO7816.OFFSET_P1]);
                break;
            default:
                ISOException.throwIt(ISO7816.SW_INS_NOT_SUPPORTED);
        }
    }

    /**
     * Nhan toan bo truong DATA cua APDU vao mang tmp (bat dau tu offset 0).
     * Dung setIncomingAndReceive + vong lap receiveBytes de nhan het du lieu
     * ke ca khi du lieu dai hon bo dem APDU.
     * @return so byte nhan duoc
     */
    private short nhanDuLieu(APDU apdu, short maxLen) {
        byte[] buf = apdu.getBuffer();
        short lc = (short) (buf[ISO7816.OFFSET_LC] & 0xFF);
        if (lc == 0 || lc > maxLen) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        short recv = apdu.setIncomingAndReceive();
        short pointer = 0;
        while (recv > 0) {
            Util.arrayCopyNonAtomic(buf, ISO7816.OFFSET_CDATA, tmp, pointer, recv);
            pointer += recv;
            recv = apdu.receiveBytes(ISO7816.OFFSET_CDATA);
        }
        return pointer;
    }

    /** Nhap "hoten|ngaysinh" trong 1 lenh, tach theo ky tu '|'. */
    private void nhapCaHai(APDU apdu) {
        short len = nhanDuLieu(apdu, (short) (MAX_HO_TEN + 1 + MAX_NGAY_SINH));

        // Tim vi tri ky tu phan cach
        short pos = -1;
        for (short i = 0; i < len; i++) {
            if (tmp[i] == PHAN_CACH) {
                pos = i;
                break;
            }
        }
        short lenTen = pos;
        short lenNs = (short) (len - pos - 1);
        if (pos <= 0 || lenTen > MAX_HO_TEN || lenNs <= 0 || lenNs > MAX_NGAY_SINH) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }

        // Ghi ca 2 truong trong 1 giao dich (transaction) de dam bao tinh nguyen tu
        JCSystem.beginTransaction();
        Util.arrayCopy(tmp, (short) 0, hoTen, (short) 0, lenTen);
        Util.arrayCopy(tmp, (short) (pos + 1), ngaySinh, (short) 0, lenNs);
        lenHoTen = lenTen;
        lenNgaySinh = lenNs;
        JCSystem.commitTransaction();
    }

    /** In thong tin theo Case (P1). */
    private void inThongTin(APDU apdu, byte kase) {
        short total;
        switch (kase) {
            case CASE_HO_TEN:
                kiemTra(lenHoTen);
                apdu.setOutgoing();
                apdu.setOutgoingLength(lenHoTen);
                apdu.sendBytesLong(hoTen, (short) 0, lenHoTen);
                break;

            case CASE_NGAY_SINH:
                kiemTra(lenNgaySinh);
                apdu.setOutgoing();
                apdu.setOutgoingLength(lenNgaySinh);
                apdu.sendBytesLong(ngaySinh, (short) 0, lenNgaySinh);
                break;

            case CASE_CA_HAI:
                kiemTra(lenHoTen);
                kiemTra(lenNgaySinh);
                total = (short) (lenHoTen + 1 + lenNgaySinh);
                // Ghep "hoten|ngaysinh" vao bo dem APDU roi gui 1 lan
                byte[] buf = apdu.getBuffer();
                Util.arrayCopyNonAtomic(hoTen, (short) 0, buf, (short) 0, lenHoTen);
                buf[lenHoTen] = PHAN_CACH;
                Util.arrayCopyNonAtomic(ngaySinh, (short) 0, buf, (short) (lenHoTen + 1), lenNgaySinh);
                apdu.setOutgoingAndSend((short) 0, total);
                break;

            default:
                ISOException.throwIt(ISO7816.SW_INCORRECT_P1P2);
        }
    }

    private void kiemTra(short len) {
        if (len == 0) {
            ISOException.throwIt(SW_CHUA_CO_DU_LIEU);
        }
    }
}
