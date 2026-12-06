package apdutest;

import java.io.FileInputStream;
import java.net.InetSocketAddress;
import java.security.MessageDigest;
import java.math.BigInteger;
import java.util.*;
import javax.smartcardio.*;
import com.oracle.javacard.ams.*;
import com.oracle.javacard.ams.config.*;
import com.oracle.javacard.ams.script.*;

/**
 * Kiem thu applet SmartResidentApplet tren Java Card Simulator (jcsw.exe).
 * Tham so: <file.cap> <client.config.properties> <pkgAidHex> <appletAidHex> [host:port]
 * Thoat ma 0 neu moi kiem tra dat.
 */
public class ApduTest {
    static CardChannel ch;
    static int pass = 0, fail = 0;

    static byte[] hex(String s) {
        s = s.replaceAll("[^0-9A-Fa-f]", "");
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return b;
    }
    static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02X", x));
        return sb.toString();
    }
    static byte[] cat(byte[]... p) {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        for (byte[] x : p) o.writeBytes(x);
        return o.toByteArray();
    }
    static byte[] lv(String ascii) { byte[] b = ascii.getBytes(); return cat(new byte[]{(byte) b.length}, b); }

    static ResponseAPDU tx(int cla, int ins, int p1, int p2, byte[] data) throws Exception {
        CommandAPDU c = (data == null || data.length == 0)
                ? new CommandAPDU(cla, ins, p1, p2, 256)
                : new CommandAPDU(cla, ins, p1, p2, data);
        return ch.transmit(c);
    }
    static ResponseAPDU tx(int ins, byte[] data) throws Exception { return tx(0xB0, ins, 0, 0, data); }

    static void check(String name, boolean ok, String detail) {
        if (ok) pass++; else fail++;
        System.out.printf("  [%s] %s %s%n", ok ? "PASS" : "FAIL", name, ok ? "" : ("-> " + detail));
    }
    static void expectSw(String name, ResponseAPDU r, int sw) {
        check(name + " (SW " + String.format("%04X", sw) + ")", r.getSW() == sw, String.format("got %04X", r.getSW()));
    }

    public static void main(String[] a) throws Exception {
        Properties props = new Properties();
        props.load(new FileInputStream(a[1]));
        String pkg = "aid:" + a[2], app = "aid:" + a[3];
        String[] host = (a.length > 4 ? a[4] : "localhost:9025").split(":");
        CAPFile cap = CAPFile.from(a[0]);
        String isd = "aid:A000000151000000";
        AMService ams = AMServiceFactory.getInstance("GP2.2");
        ams.setProperties(props);
        AMSession deploy = ams.openSession(isd).load(pkg, cap.getBytes()).install(pkg, app, app).close();
        AMSession undeploy = ams.openSession(isd).uninstall(app).unload(pkg).close();

        TerminalFactory tf = TerminalFactory.getInstance("SocketCardTerminalFactoryType",
                List.of(new InetSocketAddress(host[0], Integer.parseInt(host[1]))), "SocketCardTerminalProvider");
        CardTerminal t = tf.terminals().list().get(0);
        if (!t.waitForCardPresent(10000)) { System.out.println("Khong ket noi duoc simulator"); System.exit(2); }
        Card card = t.connect("*");
        ch = card.getBasicChannel();
        try { new APDUScript().append(undeploy).run(ch); } catch (Exception ignored) { }
        new APDUScript().append(deploy).run(ch);
        System.out.println("Da nap + install applet");

        try {
            run();
        } finally {
            try { new APDUScript().append(undeploy).run(ch); } catch (Exception ignored) { }
            card.disconnect(true);
        }
        System.out.printf("%nKET QUA: %d dat, %d loi%n", pass, fail);
        System.exit(fail == 0 ? 0 : 1);
    }

    static void run() throws Exception {
        ResponseAPDU r;
        byte[] cardId = hex("00112233445566778899AABBCCDDEEFF");
        byte[] keyId = hex("FFEEDDCCBBAA99887766554433221100");
        String pin = "123456", puk = "87654321";

        System.out.println("# SELECT + trang thai BLANK");
        r = ch.transmit(new CommandAPDU(0x00, 0xA4, 0x04, 0x00, hex("F053524341524401"), 256));
        expectSw("SELECT", r, 0x9000);
        r = tx(0x10, null);
        expectSw("GET_CARD_INFO", r, 0x9000);
        check("GET_CARD_INFO 22 byte, card_id=0, state=00", r.getData().length == 22
                && hex(Arrays.copyOf(r.getData(), 16)).equals("00000000000000000000000000000000")
                && r.getData()[18] == 0, hex(r.getData()));
        System.out.println("    info = " + hex(r.getData()));
        r = tx(0x11, null); check("GET_CARD_STATE=00", r.getSW() == 0x9000 && r.getData().length == 1 && r.getData()[0] == 0, hex(r.getBytes()));
        expectSw("VERIFY_PIN khi BLANK", tx(0x20, cat(lv(pin))), 0x6985);
        expectSw("GET_PUBLIC_KEY chua co key", tx(0x30, null), 0x6A82);
        expectSw("GET_KEY_INFO chua co key", tx(0x31, null), 0x6A82);
        expectSw("SIGN khi BLANK", tx(0x40, new byte[]{1, 2, 3}), 0x6985);
        expectSw("CLA sai", tx(0x80, 0x10, 0, 0, null), 0x6E00);
        expectSw("INS la", tx(0x99, null), 0x6D00);
        expectSw("PERSONALIZE sai do dai", tx(0x60, new byte[10]), 0x6700);
        expectSw("PERSONALIZE PIN ngan (5)", tx(0x60, cat(cardId, keyId, lv("12345"), puk.getBytes())), 0x6A80);
        expectSw("PERSONALIZE PIN co chu", tx(0x60, cat(cardId, keyId, lv("12345a"), puk.getBytes())), 0x6A80);

        System.out.println("# PERSONALIZE");
        r = tx(0x60, cat(cardId, keyId, lv(pin), puk.getBytes()));
        expectSw("PERSONALIZE", r, 0x9000);
        expectSw("PERSONALIZE lan 2", tx(0x60, cat(cardId, keyId, lv(pin), puk.getBytes())), 0x6985);
        r = tx(0x10, null);
        System.out.println("    info = " + hex(r.getData()));
        byte[] d = r.getData();
        check("info: card_id dung", hex(Arrays.copyOf(d, 16)).equals(hex(cardId)), hex(d));
        check("info: state=01 flags=01 pin=3 puk=5", d[18] == 1 && d[19] == 1 && d[20] == 3 && d[21] == 5, hex(d));

        System.out.println("# Khoa");
        r = tx(0x30, null);
        expectSw("GET_PUBLIC_KEY", r, 0x9000);
        byte[] w = r.getData();
        check("public key 65 byte, bat dau 04", w.length == 65 && w[0] == 4, "len=" + w.length);
        BigInteger[] pub = toPub(w);
        check("public key nam tren duong cong P-256", onCurve(pub), hex(w));
        r = tx(0x31, null);
        expectSw("GET_KEY_INFO", r, 0x9000);
        d = r.getData();
        check("key_info 51 byte", d.length == 51, "len=" + d.length);
        check("key_id dung", hex(Arrays.copyOf(d, 16)).equals(hex(keyId)), hex(d));
        check("alg=01 size=0100", d[16] == 1 && d[17] == 1 && d[18] == 0, hex(d));
        byte[] fp = MessageDigest.getInstance("SHA-256").digest(w);
        check("fingerprint = SHA-256(pubkey)", Arrays.equals(fp, Arrays.copyOfRange(d, 19, 51)), hex(d));

        System.out.println("# PIN");
        expectSw("SIGN khi INITIALIZED", tx(0x40, new byte[]{1, 2, 3}), 0x6985);
        expectSw("CHANGE_PIN chua verify", tx(0x21, lv("654321")), 0x6982);
        expectSw("VERIFY_PIN sai 1", tx(0x20, lv("000000")), 0x63C2);
        expectSw("VERIFY_PIN sai 2", tx(0x20, lv("000000")), 0x63C1);
        expectSw("VERIFY_PIN do dai sai", tx(0x20, lv("123")), 0x6700);
        r = tx(0x10, null);
        check("pinTries = 1", r.getData()[20] == 1, hex(r.getData()));
        expectSw("VERIFY_PIN sai 3 -> khoa", tx(0x20, lv("000000")), 0x6983);
        expectSw("VERIFY_PIN khi da khoa", tx(0x20, lv(pin)), 0x6983);
        expectSw("UNBLOCK PUK sai", tx(0x22, cat(lv("00000000"), lv("246810"))), 0x63C4);
        expectSw("UNBLOCK PIN moi sai dinh dang", tx(0x22, cat(lv(puk), lv("12"))), 0x6A80);
        r = tx(0x10, null);
        check("pukTries = 4 (dinh dang sai khong tru luot)", r.getData()[21] == 4, hex(r.getData()));
        expectSw("UNBLOCK dung PUK", tx(0x22, cat(lv(puk), lv("246810"))), 0x9000);
        r = tx(0x10, null);
        check("sau unblock: pin=3 puk=5 flags=00", r.getData()[20] == 3 && r.getData()[21] == 5 && r.getData()[19] == 0, hex(r.getData()));
        expectSw("VERIFY_PIN cu (sai)", tx(0x20, lv(pin)), 0x63C2);
        expectSw("VERIFY_PIN moi dung", tx(0x20, lv("246810")), 0x9000);
        expectSw("CHANGE_PIN dinh dang sai", tx(0x21, lv("12ab56")), 0x6A80);
        expectSw("CHANGE_PIN dung", tx(0x21, lv("135790")), 0x9000);
        expectSw("RESET_SESSION", tx(0x50, null), 0x9000);
        expectSw("CHANGE_PIN sau reset", tx(0x21, lv("111111")), 0x6982);
        expectSw("VERIFY_PIN moi (sau doi)", tx(0x20, lv("135790")), 0x9000);

        System.out.println("# Trang thai ACTIVE");
        expectSw("SET_CARD_STATE PUK sai", tx(0x61, 2, 0, cat(lv("00000000"))), 0x63C4);
        expectSw("SET_CARD_STATE P1 sai (01)", tx(0x61, 1, 0, cat(lv(puk))), 0x6A80);
        expectSw("SET_CARD_STATE ACTIVE", tx(0x61, 2, 0, cat(lv(puk))), 0x9000);
        expectSw("SET_CARD_STATE ACTIVE lan 2", tx(0x61, 2, 0, cat(lv(puk))), 0x6985);
        r = tx(0x11, null); check("state=02", r.getData()[0] == 2, hex(r.getBytes()));

        System.out.println("# Ky so");
        byte[] payload = cat(new byte[]{1}, hex("010200010210"), cardId, hex("0310"), keyId, hex("0510"), new byte[16]);
        r = tx(0x40, payload);
        expectSw("SIGN_CHALLENGE (PIN van verify)", r, 0x9000);
        check("chu ky DER <= 72", r.getData().length >= 68 && r.getData().length <= 72 && r.getData()[0] == 0x30, "len=" + r.getData().length);
        check("chu ky verify (SHA256withECDSA)", verify(pub, payload, r.getData()), hex(r.getData()));
        byte[] p240 = new byte[240]; new Random(7).nextBytes(p240);
        r = tx(0x41, p240);
        expectSw("SIGN_TRANSACTION 240 byte", r, 0x9000);
        check("chu ky 240B verify", verify(pub, p240, r.getData()), hex(r.getData()));
        check("chu ky khong khop payload khac", !verify(pub, payload, r.getData()), "");
        r = tx(0x41, new byte[241]);
        expectSw("SIGN 241 byte", r, 0x6700);
        r = ch.transmit(new CommandAPDU(new byte[]{(byte) 0xB0, 0x40, 0, 0}));
        expectSw("SIGN khong co data", r, 0x6700);
        expectSw("RESET_SESSION", tx(0x50, null), 0x9000);
        expectSw("SIGN sau RESET (chua PIN)", tx(0x40, payload), 0x6982);
        expectSw("VERIFY_PIN", tx(0x20, lv("135790")), 0x9000);
        expectSw("SIGN lai", tx(0x40, payload), 0x9000);

        System.out.println("# Deselect/Select xoa phien PIN");
        r = ch.transmit(new CommandAPDU(0x00, 0xA4, 0x04, 0x00, hex("F053524341524401"), 256));
        expectSw("SELECT lai", r, 0x9000);
        expectSw("SIGN sau SELECT lai", tx(0x40, payload), 0x6982);

        System.out.println("# BLOCKED");
        expectSw("SET_CARD_STATE BLOCKED", tx(0x61, 3, 0, cat(lv(puk))), 0x9000);
        expectSw("VERIFY_PIN khi BLOCKED", tx(0x20, lv("135790")), 0x6985);
        expectSw("SIGN khi BLOCKED", tx(0x40, payload), 0x6985);
        r = tx(0x10, null); check("state=03", r.getData()[18] == 3, hex(r.getData()));
        expectSw("SET_CARD_STATE ACTIVE lai", tx(0x61, 2, 0, cat(lv(puk))), 0x9000);
        expectSw("VERIFY_PIN", tx(0x20, lv("135790")), 0x9000);
        expectSw("SIGN", tx(0x40, payload), 0x9000);

        System.out.println("# PUK het luot");
        for (int i = 0; i < 4; i++) tx(0x61, 3, 0, cat(lv("00000000")));
        expectSw("PUK sai lan 5 -> khoa", tx(0x61, 3, 0, cat(lv("00000000"))), 0x6983);
        expectSw("PUK dung khi da khoa", tx(0x61, 3, 0, cat(lv(puk))), 0x6983);
    }

    static ResponseAPDU tx(int ins, int p1, int p2, byte[] data) throws Exception { return tx(0xB0, ins, p1, p2, data); }

    // Xac minh ECDSA P-256 bang BigInteger (JCA SunEC khong nap duoc khi chay duoi module path cua AMService).
    static final BigInteger P = new BigInteger("FFFFFFFF00000001000000000000000000000000FFFFFFFFFFFFFFFFFFFFFFFF", 16);
    static final BigInteger A = P.subtract(BigInteger.valueOf(3));
    static final BigInteger N = new BigInteger("FFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551", 16);
    static final BigInteger[] G = {
        new BigInteger("6B17D1F2E12C4247F8BCE6E563A440F277037D812DEB33A0F4A13945D898C296", 16),
        new BigInteger("4FE342E2FE1A7F9B8EE7EB4A7C0F9E162BCE33576B315ECECBB6406837BF51F5", 16)};

    static BigInteger[] add(BigInteger[] p, BigInteger[] q) {
        if (p == null) return q;
        if (q == null) return p;
        BigInteger l;
        if (p[0].equals(q[0])) {
            if (!p[1].equals(q[1]) || p[1].signum() == 0) return null;
            l = p[0].pow(2).multiply(BigInteger.valueOf(3)).add(A).multiply(p[1].shiftLeft(1).modInverse(P)).mod(P);
        } else {
            l = q[1].subtract(p[1]).multiply(q[0].subtract(p[0]).modInverse(P)).mod(P);
        }
        BigInteger x = l.pow(2).subtract(p[0]).subtract(q[0]).mod(P);
        BigInteger y = l.multiply(p[0].subtract(x)).subtract(p[1]).mod(P);
        return new BigInteger[]{x, y};
    }
    static BigInteger[] mul(BigInteger k, BigInteger[] pt) {
        BigInteger[] r = null;
        for (int i = k.bitLength() - 1; i >= 0; i--) {
            r = add(r, r);
            if (k.testBit(i)) r = add(r, pt);
        }
        return r;
    }
    static boolean onCurve(BigInteger[] q) {
        BigInteger b = new BigInteger("5AC635D8AA3A93E7B3EBBD55769886BC651D06B0CC53B0F63BCE3C3E27D2604B", 16);
        return q[1].pow(2).mod(P).equals(q[0].pow(3).add(A.multiply(q[0])).add(b).mod(P));
    }
    static BigInteger[] toPub(byte[] w) {
        return new BigInteger[]{new BigInteger(1, Arrays.copyOfRange(w, 1, 33)), new BigInteger(1, Arrays.copyOfRange(w, 33, 65))};
    }
    static boolean verify(BigInteger[] q, byte[] msg, byte[] sig) throws Exception {
        try {
            int i = 0;
            if (sig[i++] != 0x30) return false;
            int total = sig[i++] & 0xFF;
            if (total != sig.length - 2) return false;
            if (sig[i++] != 2) return false;
            int rl = sig[i++] & 0xFF;
            BigInteger r = new BigInteger(1, Arrays.copyOfRange(sig, i, i + rl)); i += rl;
            if (sig[i++] != 2) return false;
            int sl = sig[i++] & 0xFF;
            BigInteger s = new BigInteger(1, Arrays.copyOfRange(sig, i, i + sl)); i += sl;
            if (i != sig.length) return false;
            if (r.signum() <= 0 || r.compareTo(N) >= 0 || s.signum() <= 0 || s.compareTo(N) >= 0) return false;
            BigInteger e = new BigInteger(1, MessageDigest.getInstance("SHA-256").digest(msg));
            BigInteger w = s.modInverse(N);
            BigInteger[] pt = add(mul(e.multiply(w).mod(N), G), mul(r.multiply(w).mod(N), q));
            return pt != null && pt[0].mod(N).equals(r);
        } catch (RuntimeException ex) { return false; }
    }
}
