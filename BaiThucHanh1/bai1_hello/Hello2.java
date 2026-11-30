package bai1_hello;

import javacard.framework.*;

/**
 * BAI 1 - Applet in ra chu "Hello"
 *
 * Package AID : 11 22 33 44 55 01
 * Applet  AID : 11 22 33 44 55 01 00
 * CLA         : 0xA0
 * INS 0x00    : tra ve chuoi "Hello"
 */
public class Hello2 extends Applet {

    // Ma CLA cua applet
    final static byte HELLO_CLA = (byte) 0xA0;
    // Ma lenh in "Hello"
    final static byte INS_HELLO = (byte) 0x00;

    // Chuoi "Hello" duoi dang mang byte ASCII: 48 65 6C 6C 6F
    private static final byte[] HELLO = {'H', 'e', 'l', 'l', 'o'};

    public static void install(byte[] bArray, short bOffset, byte bLength) {
        new Hello2().register(bArray, (short) (bOffset + 1), bArray[bOffset]);
    }

    public void process(APDU apdu) {
        // Lenh SELECT applet -> chi can tra ve 90 00
        if (selectingApplet()) {
            return;
        }

        byte[] buf = apdu.getBuffer();

        // Kiem tra CLA
        if (buf[ISO7816.OFFSET_CLA] != HELLO_CLA) {
            ISOException.throwIt(ISO7816.SW_CLA_NOT_SUPPORTED);
        }

        switch (buf[ISO7816.OFFSET_INS]) {
            case INS_HELLO:
                short len = (short) HELLO.length;
                // Chep "Hello" vao bo dem APDU tai offset 0
                Util.arrayCopyNonAtomic(HELLO, (short) 0, buf, (short) 0, len);
                // setOutgoing + setOutgoingLength + sendBytes trong 1 lenh
                apdu.setOutgoingAndSend((short) 0, len);
                break;
            default:
                ISOException.throwIt(ISO7816.SW_INS_NOT_SUPPORTED);
        }
    }
}
