package apdutest;

import java.io.FileInputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PSSParameterSpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.*;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;
import javax.smartcardio.*;
import com.oracle.javacard.ams.*;
import com.oracle.javacard.ams.config.*;
import com.oracle.javacard.ams.script.*;

/**
 * Kiem thu applet SmartResidentApplet v2 (docs/APDU_SPEC.md) tren Java Card Simulator (jcsw.exe).
 * Tham so: <file.cap> <client.config.properties> <pkgAidHex> <appletAidHex> [host:port]
 * Thoat ma 0 neu moi kiem tra dat.
 *
 * Cac pha: A (the chinh: BLANK, PERSONALIZE, escrow, ky, quy tac truy cap, anh/thong tin, PIN/PUK, tamper, PUK het luot),
 *          B (khoi phuc sang the moi bang Recovery Key), C (do thoi gian PBKDF2 voi kdfIter lon).
 * Thiet ke khoa RSA xac thuc: private key duoc boc bang MK (W_AUTH, khong co APDU nao doc ra) va chi giai ma vao khoa
 * transient sau VERIFY_PIN => SIGN_CHALLENGE (INS 40) can phien PIN (6982), ky xong van dung duoc khi con PIN_MUST_CHANGE.
 * Client tu kiem tra tuan thu spec bang Java: RSA-OAEP giai W_recovery, AES-GCM giai W_DEK va giai ma OBJ_RAW bang DEK,
 * RSASSA-PSS xac minh chu ky.
 */
public class ApduTest {
    static CardChannel ch;
    static int pass = 0, fail = 0;
    static AMService ams;
    static AMSession deploy, undeploy;

    // ---------- tien ich ----------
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
    static byte[] be16(int v) { return new byte[]{(byte) (v >> 8), (byte) v}; }
    static int u16(byte[] d, int o) { return ((d[o] & 0xFF) << 8) | (d[o + 1] & 0xFF); }
    static byte[] rnd(int n, long seed) { byte[] b = new byte[n]; new Random(seed).nextBytes(b); return b; }
    static byte[] sha256(byte[] d) throws Exception { return MessageDigest.getInstance("SHA-256").digest(d); }
    static byte[] tag8(byte[] data) throws Exception { return Arrays.copyOf(sha256(data), 8); }
    static byte[] tail(byte[] b, int from, int len) { return Arrays.copyOfRange(b, from, from + len); }

    static ResponseAPDU tx(int cla, int ins, int p1, int p2, byte[] data) throws Exception {
        CommandAPDU c = (data == null || data.length == 0)
                ? new CommandAPDU(cla, ins, p1, p2, 256)
                : new CommandAPDU(cla, ins, p1, p2, data);
        return ch.transmit(c);
    }
    static ResponseAPDU tx(int ins, byte[] data) throws Exception { return tx(0xB0, ins, 0, 0, data); }
    static ResponseAPDU tx(int ins, int p1, int p2, byte[] data) throws Exception { return tx(0xB0, ins, p1, p2, data); }
    static ResponseAPDU tx4(int ins, int p1, int p2, byte[] data) throws Exception {
        return ch.transmit(new CommandAPDU(0xB0, ins, p1, p2, data, 256));
    }
    static ResponseAPDU select() throws Exception {
        return ch.transmit(new CommandAPDU(0x00, 0xA4, 0x04, 0x00, hex("F053524341524401"), 256));
    }

    static void check(String name, boolean ok, String detail) {
        if (ok) pass++; else fail++;
        System.out.printf("  [%s] %s %s%n", ok ? "PASS" : "FAIL", name, ok ? "" : ("-> " + detail));
    }
    static void expectSw(String name, ResponseAPDU r, int sw) {
        check(name + " (SW " + String.format("%04X", sw) + ")", r.getSW() == sw, String.format("got %04X", r.getSW()));
    }

    static void expectSw(String name, int got, int sw) {
        check(name + " (SW " + String.format("%04X", sw) + ")", got == sw, String.format("got %04X", got));
    }

    // ---------- main ----------
    public static void main(String[] a) throws Exception {
        Properties props = new Properties();
        props.load(new FileInputStream(a[1]));
        String pkg = "aid:" + a[2], app = "aid:" + a[3];
        String[] host = (a.length > 4 ? a[4] : "localhost:9025").split(":");
        CAPFile cap = CAPFile.from(a[0]);
        String isd = "aid:A000000151000000";
        ams = AMServiceFactory.getInstance("GP2.2");
        ams.setProperties(props);
        deploy = ams.openSession(isd).load(pkg, cap.getBytes()).install(pkg, app, app).close();
        undeploy = ams.openSession(isd).uninstall(app).unload(pkg).close();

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
        } catch (Throwable e) {
            e.printStackTrace();
            check("ngoai le khong mong doi trong bo test: " + e, false, "");
        } finally {
            try { new APDUScript().append(undeploy).run(ch); } catch (Exception ignored) { }
            card.disconnect(true);
        }
        System.out.printf("%nKET QUA: %d dat, %d loi%n", pass, fail);
        System.exit(fail == 0 ? 0 : 1);
    }

    /** Go + cai lai applet -> the BLANK moi (dung cho pha B, C). */
    static void reinstall() throws Exception {
        try { new APDUScript().append(undeploy).run(ch); } catch (Exception ignored) { }
        new APDUScript().append(deploy).run(ch);
        select();
    }

    // ---------- trang thai dung chung giua cac pha ----------
    static final byte[] cardIdA = hex("00112233445566778899AABBCCDDEEFF");
    static final byte[] keyIdA = hex("FFEEDDCCBBAA99887766554433221100");
    static final String DEF_PIN = "123456";
    static final String PUK = "123456789012";   // 12 chu so
    static KeyPair recKp;                        // khoa Recovery do "backend" (client) sinh
    static byte[] recPub259;
    static BigInteger[] pubA;                    // {n, e} RSA xac thuc cua the A
    static byte[] wRecA, wDekA, mk, dek;
    static byte[] infoBackup, photoBackup, infoPlain, photoPlain;
    static byte[] infoTag0 = new byte[8], photoTagBackup;
    static int infoLenBackup, photoLenBackup;

    static byte[] persData(byte[] cid, byte[] kid, int kdf, String pin, String puk) {
        return cat(cid, kid, be16(kdf), lv(pin), lv(puk));
    }

    /** STAGE_WRITE tuan tu (moi goi <= 190 B). */
    static boolean stageAll(byte[] data) throws Exception {
        for (int off = 0; off < data.length; off += 190) {
            int n = Math.min(190, data.length - off);
            ResponseAPDU r = tx(0x62, off >> 8, off & 0xFF, Arrays.copyOfRange(data, off, off + n));
            if (r.getSW() != 0x9000) return false;
        }
        return true;
    }

    static void run() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        recKp = g.generateKeyPair();
        RSAPublicKey rp = (RSAPublicKey) recKp.getPublic();
        recPub259 = cat(fixed(rp.getModulus(), 256), hex("010001"));

        phaseA();
        phaseB();
        phaseC();
    }

    static byte[] fixed(BigInteger n, int len) {
        byte[] b = n.toByteArray();
        if (b.length == len) return b;
        if (b.length == len + 1 && b[0] == 0) return Arrays.copyOfRange(b, 1, b.length);
        byte[] o = new byte[len];
        System.arraycopy(b, 0, o, len - b.length, b.length);
        return o;
    }

    // ======================================================================== PHA A
    static void phaseA() throws Exception {
        ResponseAPDU r;
        byte[] d;
        System.out.println("# A1. SELECT + trang thai BLANK");
        r = select();
        expectSw("SELECT", r, 0x9000);
        r = tx(0x10, null);
        expectSw("GET_CARD_INFO", r, 0x9000);
        d = r.getData();
        check("GET_CARD_INFO 24 byte, card_id=0, state=00, flags=00, kdfIter=0", d.length == 24
                && hex(Arrays.copyOf(d, 16)).equals("00000000000000000000000000000000")
                && d[18] == 0 && d[19] == 0 && u16(d, 22) == 0, hex(d));
        check("version 2.0", d[16] == 2 && d[17] == 0, hex(d));
        r = tx(0x11, null); check("GET_CARD_STATE=00", r.getSW() == 0x9000 && r.getData().length == 1 && r.getData()[0] == 0, hex(r.getBytes()));
        expectSw("VERIFY_PIN khi BLANK", tx(0x20, lv(DEF_PIN)), 0x6985);
        expectSw("GET_PUBLIC_KEY chua co key", tx(0x30, null), 0x6A82);
        expectSw("GET_KEY_INFO chua co key", tx(0x31, null), 0x6A82);
        expectSw("SIGN_CHALLENGE khi BLANK", tx(0x40, hex("0101020001")), 0x6985);
        expectSw("SIGN_TRANSACTION khi BLANK", tx(0x41, hex("0101020003")), 0x6985);
        expectSw("EXPORT_ESCROW khi BLANK", tx(0x63, 0, 0, null), 0x6985);
        expectSw("GET_TRANSPORT_KEY truoc RESTORE_BEGIN", tx(0x65, 0, 0, null), 0x6985);
        expectSw("OBJ_RAW_READ khi chua co", tx4(0x90, 1, 0, be16(0)), 0x6A82);
        expectSw("INFO_WRITE khi BLANK", tx(0x80, 0, 0, new byte[10]), 0x6985);
        expectSw("PHOTO_BEGIN khi BLANK", tx(0x71, cat(be16(10), new byte[8])), 0x6985);
        expectSw("CLA sai", tx(0x80, 0x10, 0, 0, null), 0x6E00);
        expectSw("INS la", tx(0x99, null), 0x6D00);
        expectSw("PERSONALIZE sai do dai", tx(0x60, new byte[10]), 0x6700);
        expectSw("PERSONALIZE PIN ngan (5)", tx(0x60, persData(cardIdA, keyIdA, 1000, "12345", PUK)), 0x6A80);
        expectSw("PERSONALIZE PIN co chu", tx(0x60, persData(cardIdA, keyIdA, 1000, "12345a", PUK)), 0x6A80);
        expectSw("PERSONALIZE PUK ngan (7)", tx(0x60, persData(cardIdA, keyIdA, 1000, DEF_PIN, "1234567")), 0x6A80);
        expectSw("PERSONALIZE kdfIter=999", tx(0x60, persData(cardIdA, keyIdA, 999, DEF_PIN, PUK)), 0x6A80);
        expectSw("PERSONALIZE card_id toan 0", tx(0x60, persData(new byte[16], keyIdA, 1000, DEF_PIN, PUK)), 0x6A80);
        expectSw("PERSONALIZE thieu stage (RecoveryPub)", tx(0x60, persData(cardIdA, keyIdA, 1000, DEF_PIN, PUK)), 0x6985);

        System.out.println("# A2. STAGE_WRITE");
        expectSw("STAGE_WRITE offset lech (5)", tx(0x62, 0, 5, new byte[10]), 0x6A80);
        expectSw("STAGE_WRITE 200 B @0", tx(0x62, 0, 0, new byte[200]), 0x9000);
        expectSw("STAGE_WRITE 200 B @200", tx(0x62, 0, 200, new byte[200]), 0x9000);
        expectSw("STAGE_WRITE 200 B @400", tx(0x62, 0x01, 0x90, new byte[200]), 0x9000);
        expectSw("STAGE_WRITE tran 608 (20 B @600)", tx(0x62, 0x02, 0x58, new byte[20]), 0x6A80);
        expectSw("STAGE_WRITE 201 B", tx(0x62, 0, 0, new byte[201]), 0x6700);
        expectSw("PERSONALIZE sau khi stage bi xoa do loi (thieu stage)", tx(0x60, persData(cardIdA, keyIdA, 1000, DEF_PIN, PUK)), 0x6985);
        // modulus khong hop le (bit cao = 0) -> 6A80
        byte[] badMod = recPub259.clone();
        badMod[0] = 0x01;
        check("stage modulus sai", stageAll(badMod), "");
        expectSw("PERSONALIZE modulus Recovery sai", tx(0x60, persData(cardIdA, keyIdA, 1000, DEF_PIN, PUK)), 0x6A80);

        System.out.println("# A3. PERSONALIZE (kdfIter=1000, PIN mac dinh)");
        check("stage RecoveryPub 259 B", stageAll(recPub259), "");
        long t0 = System.nanoTime();
        r = tx(0x60, persData(cardIdA, keyIdA, 1000, DEF_PIN, PUK));
        System.out.printf("    PERSONALIZE (kdfIter=1000, gom sinh RSA-2048) = %d ms%n", (System.nanoTime() - t0) / 1000000);
        expectSw("PERSONALIZE", r, 0x9000);
        expectSw("PERSONALIZE lan 2", tx(0x60, persData(cardIdA, keyIdA, 1000, DEF_PIN, PUK)), 0x6985);
        d = tx(0x10, null).getData();
        check("info: card_id dung", hex(Arrays.copyOf(d, 16)).equals(hex(cardIdA)), hex(d));
        check("info: state=01 flags=03 pin=3 puk=5 kdfIter=1000", d[18] == 1 && d[19] == 3 && d[20] == 3 && d[21] == 5 && u16(d, 22) == 1000, hex(d));

        System.out.println("# A4. Khoa RSA xac thuc");
        r = tx(0x30, 0, 0, null);
        expectSw("GET_PUBLIC_KEY (modulus)", r, 0x9000);
        byte[] mod = r.getData();
        check("modulus 256 byte, bit cao = 1", mod.length == 256 && (mod[0] & 0x80) != 0, "len=" + mod.length);
        r = tx(0x30, 1, 0, null);
        byte[] exp = r.getData();
        check("exponent = 010001", hex(exp).equals("010001"), hex(exp));
        expectSw("GET_PUBLIC_KEY P1 sai", tx(0x30, 2, 0, null), 0x6A86);
        pubA = new BigInteger[]{new BigInteger(1, mod), new BigInteger(1, exp)};
        r = tx(0x31, null);
        expectSw("GET_KEY_INFO", r, 0x9000);
        d = r.getData();
        check("key_info 51 byte", d.length == 51, "len=" + d.length);
        check("key_id dung", hex(Arrays.copyOf(d, 16)).equals(hex(keyIdA)), hex(d));
        check("algorithm=03, size=0800", d[16] == 3 && d[17] == 8 && d[18] == 0, hex(d));
        check("fingerprint = SHA-256(modulus||exponent)", Arrays.equals(sha256(cat(mod, exp)), tail(d, 19, 32)), hex(d));

        System.out.println("# A5. EXPORT_ESCROW + doi chieu cay khoa bang Java");
        r = tx(0x63, 0, 0, null);
        expectSw("EXPORT_ESCROW W_recovery", r, 0x9000);
        wRecA = r.getData();
        r = tx(0x63, 1, 0, null);
        expectSw("EXPORT_ESCROW W_DEK", r, 0x9000);
        wDekA = r.getData();
        check("W_recovery 256 B, W_DEK 60 B", wRecA.length == 256 && wDekA.length == 60, wRecA.length + "/" + wDekA.length);
        expectSw("EXPORT_ESCROW P1 sai", tx(0x63, 2, 0, null), 0x6A86);
        mk = oaepDecrypt(recKp.getPrivate(), wRecA);
        check("Java: RSA-OAEP-SHA256 giai W_recovery -> MK 32 B", mk != null && mk.length == 32, "");
        dek = gcmUnwrap(mk, "SRC.DEK", wDekA);
        check("Java: AES-GCM(MK, AAD SRC.DEK) giai W_DEK -> DEK 32 B", dek != null && dek.length == 32, "");
        check("MK != DEK", mk != null && dek != null && !Arrays.equals(mk, dek), "");
        byte[] bad = wDekA.clone(); bad[20] ^= 1;
        check("Java: W_DEK bi sua -> tag sai", gcmUnwrap(mk, "SRC.DEK", bad) == null, "");
        check("Java: sai AAD (SRC.MK.PIN) -> tag sai", gcmUnwrap(mk, "SRC.MK.PIN", wDekA) == null, "");

        System.out.println("# A6. Trinh tu cap the: VERIFY_PIN -> SET_CARD_STATE ACTIVE (giu phien) -> SIGN_CHALLENGE ngay");
        expectSw("SIGN_CHALLENGE khi INITIALIZED, chua PIN (state truoc)", tx(0x40, hex("0101020001")), 0x6985);
        expectSw("VERIFY_PIN mac dinh khi INITIALIZED (nap W_AUTH)", tx(0x20, lv(DEF_PIN)), 0x9000);
        expectSw("SIGN_CHALLENGE khi INITIALIZED (da PIN) van 6985", tx(0x40, hex("0101020001")), 0x6985);
        expectSw("SET_CARD_STATE PUK sai", tx(0x61, 2, 0, lv("00000000")), 0x63C4);
        expectSw("SET_CARD_STATE P1 sai (01)", tx(0x61, 1, 0, lv(PUK)), 0x6A80);
        expectSw("SET_CARD_STATE ACTIVE", tx(0x61, 2, 0, lv(PUK)), 0x9000);
        expectSw("SET_CARD_STATE ACTIVE lan 2", tx(0x61, 2, 0, lv(PUK)), 0x6985);
        d = tx(0x10, null).getData();
        check("state=02, pukTries=5 (sau PUK dung)", d[18] == 2 && d[21] == 5, hex(d));
        check("pinTries=3 (PUK dung khong dong vao bo dem PIN)", d[20] == 3, hex(d));
        byte[] payload = cat(new byte[]{1}, hex("010200010210"), cardIdA, hex("0310"), keyIdA, hex("0510"), new byte[16]);
        r = tx(0x40, payload);
        expectSw("SIGN_CHALLENGE CARD_AUTH ngay sau ACTIVE (phien PIN con, con PIN_MUST_CHANGE)", r, 0x9000);
        check("chu ky 256 B", r.getData().length == 256, "len=" + r.getData().length);
        check("chu ky RSASSA-PSS (SHA-256, MGF1, salt 32) verify bang public key cua the (chung minh so huu khoa)", pssVerify(pubA, payload, r.getData()), hex(r.getData()));
        byte[] sig1 = r.getData();
        byte[] sig2 = tx(0x40, payload).getData();
        check("cung payload -> chu ky khac (salt ngau nhien), ca hai deu verify", !Arrays.equals(sig1, sig2) && pssVerify(pubA, payload, sig2), "");
        check("chu ky khong khop payload khac", !pssVerify(pubA, cat(payload, new byte[1]), sig1), "");
        byte[] sigBad = sig1.clone(); sigBad[100] ^= 1;
        check("chu ky bi sua -> verify that bai", !pssVerify(pubA, payload, sigBad), "");
        check("khong verify bang khoa khac (khoa Recovery)", !pssVerify(new BigInteger[]{((RSAPublicKey) recKp.getPublic()).getModulus(), BigInteger.valueOf(65537)}, payload, sig1), "");
        byte[] p240 = cat(hex("0101020001"), rnd(235, 7));
        r = tx(0x40, p240);
        expectSw("SIGN_CHALLENGE 240 byte", r, 0x9000);
        check("chu ky 240B verify", pssVerify(pubA, p240, r.getData()), "");
        expectSw("SIGN_CHALLENGE 241 byte", tx(0x40, cat(hex("0101020001"), new byte[236])), 0x6700);
        expectSw("SIGN_CHALLENGE 4 byte", tx(0x40, hex("01010200")), 0x6700);
        r = ch.transmit(new CommandAPDU(new byte[]{(byte) 0xB0, 0x40, 0, 0}));
        expectSw("SIGN_CHALLENGE khong co data", r, 0x6700);
        expectSw("CARD_AUTH 5 byte toi thieu", tx(0x40, hex("0101020001")), 0x9000);

        System.out.println("# A6b. Khong co phien PIN thi khong co chu ky (RESET_SESSION / SELECT / PIN sai xoa khoa RSA khoi RAM)");
        expectSw("RESET_SESSION", tx(0x50, null), 0x9000);
        expectSw("SIGN_CHALLENGE sau RESET_SESSION", tx(0x40, payload), 0x6982);
        expectSw("SIGN_CHALLENGE sau RESET: payload sai op van 6982 (PIN truoc payload)", tx(0x40, hex("0101020002")), 0x6982);
        expectSw("SIGN_CHALLENGE sau RESET: khong data van 6982 (PIN truoc Lc)", ch.transmit(new CommandAPDU(new byte[]{(byte) 0xB0, 0x40, 0, 0})), 0x6982);
        expectSw("SIGN_TRANSACTION chua PIN", tx(0x41, hex("0101020003")), 0x6982);
        expectSw("VERIFY_PIN mac dinh", tx(0x20, lv(DEF_PIN)), 0x9000);
        expectSw("SIGN_CHALLENGE sau VERIFY_PIN", tx(0x40, payload), 0x9000);
        select();
        expectSw("SIGN_CHALLENGE sau SELECT lai (deselect xoa khoa)", tx(0x40, payload), 0x6982);
        expectSw("VERIFY_PIN mac dinh", tx(0x20, lv(DEF_PIN)), 0x9000);
        r = tx(0x40, payload);
        check("khoa duoc nap lai tu W_AUTH: chu ky verify", r.getSW() == 0x9000 && pssVerify(pubA, payload, r.getData()), String.format("%04X", r.getSW()));
        expectSw("VERIFY_PIN sai khi phien dang mo", tx(0x20, lv("000000")), 0x63C2);
        expectSw("SIGN_CHALLENGE sau PIN sai (phien bi huy, khoa khong lo ra)", tx(0x40, payload), 0x6982);
        d = tx(0x10, null).getData();
        check("pinTries=2 sau 1 lan sai", d[20] == 2, hex(d));
        expectSw("VERIFY_PIN dung (reset bo dem)", tx(0x20, lv(DEF_PIN)), 0x9000);
        d = tx(0x10, null).getData();
        check("pinTries=3 sau verify dung", d[20] == 3, hex(d));
        for (int i = 0; i < 3; i++) {
            expectSw("RESET_SESSION #" + i, tx(0x50, null), 0x9000);
            expectSw("VERIFY_PIN #" + i, tx(0x20, lv(DEF_PIN)), 0x9000);
            r = tx(0x40, payload);
            check("nap W_AUTH lan " + i + ": chu ky verify bang cung public key", r.getSW() == 0x9000 && pssVerify(pubA, payload, r.getData()), String.format("%04X", r.getSW()));
        }

        System.out.println("# A7. Chinh sach op-code (trong phien PIN)");
        for (String op : new String[]{"0000", "0002", "0003", "0004", "0007", "0008", "FFFF"})
            expectSw("SIGN_CHALLENGE op=" + op + " bi tu choi", tx(0x40, hex("010102" + op)), 0x6A80);
        expectSw("SIGN_CHALLENGE version sai (02)", tx(0x40, hex("0201020001")), 0x6A80);
        expectSw("SIGN_CHALLENGE tag dau sai", tx(0x40, hex("0102020001")), 0x6A80);
        expectSw("SIGN_CHALLENGE len op sai", tx(0x40, hex("0101030001")), 0x6A80);
        for (String op : new String[]{"0003", "0004", "0005", "0006", "0007"})
            expectSw("SIGN_TRANSACTION op=" + op + " con PIN_MUST_CHANGE bi chan", tx(0x41, hex("010102" + op)), 0x6985);
        expectSw("SIGN_CHALLENGE van ky duoc khi con PIN_MUST_CHANGE", tx(0x40, payload), 0x9000);

        System.out.println("# A8. PIN_MUST_CHANGE: ghi duoc, doc bi chan");
        infoPlain = rnd(300, 21);
        photoPlain = rnd(1500, 22);
        check("INFO ghi (con PIN_MUST_CHANGE)", infoWriteAll(infoPlain) == 0x9000, "");
        check("PHOTO ghi (con PIN_MUST_CHANGE)", photoWriteAll(photoPlain) == 0x9000, "");
        expectSw("INFO_READ con PIN_MUST_CHANGE", tx(0x82, 0, 0, null), 0x6985);
        expectSw("PHOTO_READ con PIN_MUST_CHANGE", tx(0x74, 0, 0, null), 0x6985);
        d = tx(0x70, null).getData();
        check("GET_PHOTO_INFO: co anh len=1500 capacity=1500 free>0 max=3072", d.length == 17 && d[0] == 1 && u16(d, 1) == 1500
                && u16(d, 11) == 1500 && u16(d, 13) > 0 && u16(d, 15) == 3072 && Arrays.equals(tail(d, 3, 8), tag8(photoPlain)), hex(d));
        d = tx(0x83, null).getData();
        check("INFO_STATUS: co, len=300, capacity=480", d.length == 5 && d[0] == 1 && u16(d, 1) == 300 && u16(d, 3) == 480, hex(d));
        byte[] rawInfo = rawAll(1, 300);
        byte[] rawPhoto = rawAll(2, 1500);
        check("OBJ_RAW_READ khong can PIN, kich thuoc dung (info 8+300+32, anh 8+1500+128)", rawInfo != null && rawInfo.length == 340
                && rawPhoto != null && rawPhoto.length == 1636, "");
        check("ban ma khong chua ban ro", indexOf(rawInfo, Arrays.copyOf(infoPlain, 20)) < 0 && indexOf(rawPhoto, Arrays.copyOf(photoPlain, 20)) < 0, "");
        check("Java: giai ma info bang DEK (IV=prefix||i, AAD SRC.OBJ...) == ban ro", Arrays.equals(javaDecrypt(1, 300, infoTag0, rawInfo), infoPlain), "");
        check("Java: giai ma anh bang DEK == ban ro", Arrays.equals(javaDecrypt(2, 1500, tag8(photoPlain), rawPhoto), photoPlain), "");
        check("Java: sai type trong AAD -> tag sai", javaDecrypt(2, 300, infoTag0, rawInfo) == null, "");
        expectSw("OBJ_RAW_READ type sai", tx4(0x90, 3, 0, be16(0)), 0x6A86);
        expectSw("OBJ_RAW_READ offset ngoai", tx4(0x90, 1, 0, be16(340)), 0x6A80);

        System.out.println("# A9. CHANGE_PIN: mo khoa doc, du lieu giu nguyen");
        expectSw("CHANGE_PIN dinh dang sai", tx(0x21, lv("12ab56")), 0x6A80);
        expectSw("CHANGE_PIN ngan (5)", tx(0x21, lv("12345")), 0x6A80);
        byte[] rawInfoBefore = rawAll(1, 300);
        expectSw("CHANGE_PIN dung (98765432)", tx(0x21, lv("98765432")), 0x9000);
        d = tx(0x10, null).getData();
        check("flags=02 (PIN_MUST_CHANGE da xoa, ESCROW con)", d[19] == 2 && d[20] == 3, hex(d));
        check("doi PIN khong ghi lai du lieu (OBJ_RAW giu nguyen)", Arrays.equals(rawInfoBefore, rawAll(1, 300)), "");
        check("INFO_READ trong phien sau CHANGE_PIN", Arrays.equals(readAll(0x82, 300), infoPlain), "");
        check("PHOTO_READ trong phien sau CHANGE_PIN", Arrays.equals(readAll(0x74, 1500), photoPlain), "");
        r = tx(0x40, payload);
        check("CHANGE_PIN giu khoa RSA dung duoc trong phien (CARD_AUTH verify)", r.getSW() == 0x9000 && pssVerify(pubA, payload, r.getData()), String.format("%04X", r.getSW()));
        expectSw("SIGN_TRANSACTION op 3 (PIN + het MUST_CHANGE)", tx(0x41, hex("0101020003")), 0x9000);
        for (String op : new String[]{"0004", "0005", "0006", "0007"}) {
            byte[] p = cat(hex("010102" + op), rnd(30, op.hashCode()));
            r = tx(0x41, p);
            check("SIGN_TRANSACTION op=" + op + " ky + verify", r.getSW() == 0x9000 && pssVerify(pubA, p, r.getData()), String.format("%04X", r.getSW()));
        }
        for (String op : new String[]{"0000", "0001", "0002", "0008"})
            expectSw("SIGN_TRANSACTION op=" + op + " bi tu choi", tx(0x41, hex("010102" + op)), 0x6A80);
        expectSw("SIGN_TRANSACTION 241 byte", tx(0x41, cat(hex("0101020003"), new byte[236])), 0x6700);
        expectSw("RESET_SESSION", tx(0x50, null), 0x9000);
        expectSw("SIGN_TRANSACTION sau RESET (chua PIN)", tx(0x41, hex("0101020003")), 0x6982);
        expectSw("SIGN_CHALLENGE sau RESET (can PIN)", tx(0x40, payload), 0x6982);
        expectSw("INFO_READ sau RESET", tx(0x82, 0, 0, null), 0x6982);
        expectSw("PHOTO_READ sau RESET", tx(0x74, 0, 0, null), 0x6982);
        expectSw("INFO_WRITE sau RESET", tx(0x80, 0, 0, new byte[10]), 0x6982);
        expectSw("VERIFY_PIN mac dinh (da doi) bi tu choi", tx(0x20, lv(DEF_PIN)), 0x63C2);
        expectSw("VERIFY_PIN moi", tx(0x20, lv("98765432")), 0x9000);
        r = tx(0x40, payload);
        check("sau CHANGE_PIN + RESET + VERIFY_PIN moi: W_AUTH giai duoc, CARD_AUTH verify", r.getSW() == 0x9000 && pssVerify(pubA, payload, r.getData()), String.format("%04X", r.getSW()));
        check("INFO_READ sau verify lai (khoa tu PIN moi)", Arrays.equals(readAll(0x82, 300), infoPlain), "");
        select();
        expectSw("SIGN_TRANSACTION sau SELECT lai (phien bi xoa)", tx(0x41, hex("0101020003")), 0x6982);
        expectSw("SIGN_CHALLENGE sau SELECT lai (khoa RSA bi xoa)", tx(0x40, payload), 0x6982);

        System.out.println("# A9b. Private key RSA khong doc ra duoc qua bat ky APDU nao (quet INS 00..FF)");
        expectSw("VERIFY_PIN moi (phien PIN mo, khoa RSA da nap)", tx(0x20, lv("98765432")), 0x9000);
        privateKeyNotLeaked("trong phien PIN", pubA[0]);
        expectSw("RESET_SESSION", tx(0x50, null), 0x9000);
        privateKeyNotLeaked("ngoai phien PIN", pubA[0]);
        expectSw("EXPORT_ESCROW P1=2 (W_AUTH khong duoc export)", tx(0x63, 2, 0, null), 0x6A86);
        expectSw("EXPORT_ESCROW P1=3", tx(0x63, 3, 0, null), 0x6A86);
        expectSw("GET_PUBLIC_KEY P1=2 (khong co thanh phan rieng)", tx(0x30, 2, 0, null), 0x6A86);
        expectSw("VERIFY_PIN", tx(0x20, lv("98765432")), 0x9000);

        System.out.println("# A10. Ban ma cu the: kich thuoc 1/191/192/193/3072 (anh), 1/191/192/193/384/480 (info)");
        expectSw("VERIFY_PIN", tx(0x20, lv("98765432")), 0x9000);
        for (int len : new int[]{1, 191, 192, 193, 3072}) photoRoundTrip(len);
        for (int len : new int[]{1, 191, 192, 193, 384, 480}) infoRoundTrip(len);
        // anh thuong
        expectSw("PHOTO_BEGIN len=0", tx(0x71, cat(be16(0), new byte[8])), 0x6A80);
        expectSw("PHOTO_BEGIN len=3073", tx(0x71, cat(be16(3073), new byte[8])), 0x6A80);
        expectSw("PHOTO_BEGIN do dai data sai", tx(0x71, new byte[5]), 0x6700);
        expectSw("PHOTO_WRITE khi chua BEGIN (sau commit)", tx(0x72, 0, 0, new byte[10]), 0x6985);
        photoPlain = rnd(1500, 33);
        byte[] tg = tag8(photoPlain);
        expectSw("PHOTO_BEGIN 1500", tx(0x71, cat(be16(1500), tg)), 0x9000);
        d = tx(0x70, null).getData();
        check("dang ghi do: flags=02 len=0", d[0] == 2 && u16(d, 1) == 0, hex(d));
        expectSw("PHOTO_READ khi dang ghi do", tx(0x74, 0, 0, null), 0x6A82);
        expectSw("PHOTO_WRITE sai offset (192 khi chua ghi)", tx(0x72, 0, 192, new byte[192]), 0x6A80);
        expectSw("PHOTO_WRITE offset khong boi 192 (5)", tx(0x72, 0, 5, new byte[192]), 0x6A80);
        expectSw("PHOTO_WRITE goi giua khong du 192 (100)", tx(0x72, 0, 0, new byte[100]), 0x6A80);
        expectSw("PHOTO_WRITE goi > 192", tx(0x72, 0, 0, new byte[193]), 0x6A80);
        expectSw("PHOTO_WRITE 192 B dau toan 0 (de thu sai tag)", tx(0x72, 0, 0, new byte[192]), 0x9000);
        expectSw("PHOTO_COMMIT thieu du lieu", tx(0x73, null), 0x6985);
        for (int off = 192; off < photoPlain.length; off += 192) {
            int n = Math.min(192, photoPlain.length - off);
            if (tx(0x72, off >> 8, off & 0xFF, Arrays.copyOfRange(photoPlain, off, off + n)).getSW() != 0x9000) { check("PHOTO_WRITE", false, "off " + off); break; }
        }
        expectSw("PHOTO_COMMIT du lieu sai (khoi dau la 0) -> bo anh", tx(0x73, null), 0x6A80);
        d = tx(0x70, null).getData();
        check("sau commit hong: khong co anh", d[0] == 0 && u16(d, 1) == 0, hex(d));
        check("ghi lai anh dung", photoWriteAll(photoPlain) == 0x9000, "");
        check("doc lai dung", Arrays.equals(readAll(0x74, 1500), photoPlain), "");
        expectSw("PHOTO_READ offset ngoai anh", tx(0x74, 0x0F, 0xC0, null), 0x6A80);
        expectSw("PHOTO_READ offset khong boi 192", tx(0x74, 0, 16, null), 0x6A80);
        // INFO
        infoPlain = rnd(300, 44);
        expectSw("INFO_WRITE sai offset", tx(0x80, 0, 50, new byte[10]), 0x6A80);
        expectSw("INFO_WRITE 200 dau", tx(0x80, 0, 0, Arrays.copyOfRange(infoPlain, 0, 200)), 0x9000);
        expectSw("INFO_COMMIT thieu du lieu (loi xoa stage)", tx(0x81, be16(300)), 0x6985);
        expectSw("INFO_WRITE 200 dau (viet lai)", tx(0x80, 0, 0, Arrays.copyOfRange(infoPlain, 0, 200)), 0x9000);
        expectSw("INFO_WRITE 100 tiep", tx(0x80, 0, 200, Arrays.copyOfRange(infoPlain, 200, 300)), 0x9000);
        expectSw("INFO_COMMIT len sai (301)", tx(0x81, be16(301)), 0x6985);
        expectSw("INFO_WRITE 0..200", tx(0x80, 0, 0, new byte[200]), 0x9000);
        expectSw("INFO_WRITE 200..400", tx(0x80, 0, 200, new byte[200]), 0x9000);
        expectSw("INFO_WRITE vuot 480 (400+200)", tx(0x80, 0x01, 0x90, new byte[200]), 0x6A80);
        expectSw("INFO_WRITE lai tu 0",tx(0x80, 0, 0, Arrays.copyOfRange(infoPlain, 0, 200)), 0x9000);
        expectSw("INFO_WRITE tiep", tx(0x80, 0, 200, Arrays.copyOfRange(infoPlain, 200, 300)), 0x9000);
        expectSw("INFO_COMMIT 300", tx(0x81, be16(300)), 0x9000);
        rawInfo = rawAll(1, 340);
        check("INFO doc dung 300 B", Arrays.equals(readAll(0x82, 300), infoPlain), "");
        expectSw("INFO_READ offset khong boi 192", tx(0x82, 0, 7, null), 0x6A80);
        expectSw("INFO_READ offset ngoai", tx(0x82, 0x01, 0x00, null), 0x6A80);
        // ghi lai cung noi dung -> prefix moi
        check("INFO ghi lai", infoWriteAll(infoPlain) == 0x9000, "");
        check("cung ban ro, prefix moi -> ban ma khac", !Arrays.equals(rawInfo, rawAll(1, 340)), "");
        check("INFO tag8 = 00x8: Java giai ma", Arrays.equals(javaDecrypt(1, 300, infoTag0, rawAll(1, 340)), infoPlain), "");

        System.out.println("# A11. Sao luu ban ma + tamper (OBJ_RAW_COMMIT voi byte hong)");
        infoLenBackup = 300;
        photoLenBackup = 1500;
        infoBackup = rawAll(1, 340);
        photoBackup = rawAll(2, 1636);
        photoTagBackup = tag8(photoPlain);
        infoPlain = readAll(0x82, 300);
        // chuyen anh va info hien tai thanh gia tri sao luu: ghi lai cung noi dung
        check("backup info/anh lay duoc", infoBackup != null && photoBackup != null && infoBackup.length == 340 && photoBackup.length == 1636, "");
        // tamper 1: lat 1 bit giua khoi 3 cua anh
        byte[] t1 = photoBackup.clone(); t1[8 + 208 * 2 + 10] ^= 0x01;
        expectSw("OBJ_RAW anh: bit bi lat -> COMMIT 6A80", rawWrite(2, 1500, photoTagBackup, t1), 0x6A80);
        d = tx(0x70, null).getData();
        check("sau tamper: anh bi bo (len=0, khong ghi do)", d[0] == 0 && u16(d, 1) == 0, hex(d));
        // tamper 2: sua tag GCM khoi cuoi
        byte[] t2 = photoBackup.clone(); t2[t2.length - 1] ^= 0x80;
        expectSw("OBJ_RAW anh: tag khoi cuoi sai -> 6A80", rawWrite(2, 1500, photoTagBackup, t2), 0x6A80);
        // tamper 3: doi cho hai khoi (reorder)
        byte[] t3 = photoBackup.clone();
        System.arraycopy(photoBackup, 8 + 208, t3, 8, 208);
        System.arraycopy(photoBackup, 8, t3, 8 + 208, 208);
        expectSw("OBJ_RAW anh: dao khoi 0/1 -> 6A80", rawWrite(2, 1500, photoTagBackup, t3), 0x6A80);
        // tamper 4: cat bot (khai len nho hon) -> AAD len khac
        byte[] t4 = Arrays.copyOf(photoBackup, 8 + 1400 + 16 * 8);
        expectSw("OBJ_RAW anh: khai len khac (cat khoi cuoi) -> 6A80", rawWrite(2, 1400, photoTagBackup, t4), 0x6A80);
        // tamper 5: sai tag8 anh (AAD)
        expectSw("OBJ_RAW anh: tag8 sai -> 6A80", rawWrite(2, 1500, new byte[8], photoBackup), 0x6A80);
        // tamper 6: prefix bi sua
        byte[] t6 = photoBackup.clone(); t6[0] ^= 1;
        expectSw("OBJ_RAW anh: prefix doi -> 6A80", rawWrite(2, 1500, photoTagBackup, t6), 0x6A80);
        expectSw("OBJ_RAW info: byte hong -> 6A80", rawWrite(1, 300, infoTag0, flip(infoBackup, 8 + 5)), 0x6A80);
        check("sau tamper info: INFO_STATUS rong", tx(0x83, null).getData()[0] == 0, "");
        expectSw("OBJ_RAW info: tag8 khac 0 -> 6A80", tx(0x91, 1, 0, cat(be16(300), new byte[]{1, 0, 0, 0, 0, 0, 0, 0})), 0x6A80);
        expectSw("OBJ_RAW info: len 481 -> 6A80", tx(0x91, 1, 0, cat(be16(481), new byte[8])), 0x6A80);
        expectSw("OBJ_RAW_BEGIN type sai", tx(0x91, 3, 0, cat(be16(10), new byte[8])), 0x6A86);
        expectSw("OBJ_RAW_WRITE khi chua BEGIN", tx(0x92, 1, 0, cat(be16(0), new byte[5])), 0x6985);
        expectSw("OBJ_RAW_COMMIT khi chua BEGIN", tx(0x93, 1, 0, null), 0x6985);
        // ghi lai dung
        expectSw("OBJ_RAW anh: ghi dung -> COMMIT 9000", rawWrite(2, 1500, photoTagBackup, photoBackup), 0x9000);
        expectSw("OBJ_RAW info: ghi dung -> COMMIT 9000", rawWrite(1, 300, infoTag0, infoBackup), 0x9000);
        check("sau khoi phuc raw: PHOTO_READ == ban dau", Arrays.equals(readAll(0x74, 1500), photoPlain), "");
        check("sau khoi phuc raw: INFO_READ == ban dau", Arrays.equals(readAll(0x82, 300), infoPlain), "");
        check("OBJ_RAW_READ giong ban sao luu", Arrays.equals(rawAll(1, 340), infoBackup) && Arrays.equals(rawAll(2, 1636), photoBackup), "");
        expectSw("OBJ_RAW_BEGIN anh (de thu loi WRITE/COMMIT)", tx(0x91, 2, 0, cat(be16(1500), photoTagBackup)), 0x9000);
        expectSw("OBJ_RAW_WRITE offset lech (100 thay vi 0)", tx(0x92, 2, 0, cat(be16(100), new byte[10])), 0x6A80);
        expectSw("OBJ_RAW_WRITE qua 190 B", tx(0x92, 2, 0, cat(be16(0), new byte[191])), 0x6700);
        expectSw("OBJ_RAW_COMMIT thieu byte", tx(0x93, 2, 0, null), 0x6985);
        expectSw("PHOTO_WRITE khi dang ghi raw", tx(0x72, 0, 0, new byte[192]), 0x6985);
        expectSw("OBJ_RAW anh: ghi dung lai -> 9000", rawWrite(2, 1500, photoTagBackup, photoBackup), 0x9000);
        check("anh sau khi bo dang ghi do: doc dung", Arrays.equals(readAll(0x74, 1500), photoPlain), "");

        System.out.println("# A12. PIN sai / het luot / UNBLOCK_PIN bang PUK, du lieu van giai ma duoc");
        expectSw("VERIFY_PIN do dai 5", tx(0x20, lv("12345")), 0x6700);
        expectSw("VERIFY_PIN do dai 9", tx(0x20, lv("123456789")), 0x6700);
        expectSw("VERIFY_PIN Lc sai", tx(0x20, cat(new byte[]{6}, "1234".getBytes())), 0x6700);
        expectSw("SIGN_CHALLENGE trong phien PIN (truoc khi nhap sai)", tx(0x40, payload), 0x9000);
        expectSw("VERIFY_PIN sai 1 (khi phien dang mo)", tx(0x20, lv("000000")), 0x63C2);
        expectSw("SIGN_CHALLENGE sau PIN sai: 6982, khoa RSA da bi xoa khoi RAM", tx(0x40, payload), 0x6982);
        expectSw("VERIFY_PIN sai 2", tx(0x20, lv("000000")), 0x63C1);
        d = tx(0x10, null).getData();
        check("pinTries = 1", d[20] == 1, hex(d));
        expectSw("VERIFY_PIN sai 3 -> khoa", tx(0x20, lv("000000")), 0x6983);
        expectSw("SIGN_CHALLENGE khi PIN bi khoa", tx(0x40, payload), 0x6982);
        expectSw("VERIFY_PIN dung khi da khoa", tx(0x20, lv("98765432")), 0x6983);
        expectSw("INFO_READ khi PIN khoa", tx(0x82, 0, 0, null), 0x6982);
        expectSw("UNBLOCK PUK sai", tx(0x22, cat(lv("00000000"), lv("246810"))), 0x63C4);
        expectSw("UNBLOCK PIN moi sai dinh dang", tx(0x22, cat(lv(PUK), lv("12"))), 0x6A80);
        d = tx(0x10, null).getData();
        check("pukTries = 4 (dinh dang sai khong tru luot)", d[21] == 4, hex(d));
        expectSw("UNBLOCK PUK Lc sai", tx(0x22, cat(lv(PUK), new byte[]{6, '1'})), 0x6700);
        byte[] rawI = rawAll(1, 340), rawP = rawAll(2, 1636);
        expectSw("UNBLOCK_PIN dung PUK (PIN moi 246810)", tx(0x22, cat(lv(PUK), lv("246810"))), 0x9000);
        d = tx(0x10, null).getData();
        check("sau unblock: pin=3 puk=5 state=02", d[20] == 3 && d[21] == 5 && d[18] == 2, hex(d));
        check("UNBLOCK khong ghi lai du lieu (OBJ_RAW giu nguyen)", Arrays.equals(rawI, rawAll(1, 340)) && Arrays.equals(rawP, rawAll(2, 1636)), "");
        expectSw("INFO_READ sau UNBLOCK (phien da bi xoa)", tx(0x82, 0, 0, null), 0x6982);
        expectSw("SIGN_CHALLENGE sau UNBLOCK (phien ket thuc, chua PIN moi)", tx(0x40, payload), 0x6982);
        expectSw("VERIFY_PIN cu bi tu choi", tx(0x20, lv("98765432")), 0x63C2);
        expectSw("VERIFY_PIN moi (246810)", tx(0x20, lv("246810")), 0x9000);
        r = tx(0x40, payload);
        check("UNBLOCK bang PUK: khoa RSA van dung duoc sau PIN moi (cung public key)", r.getSW() == 0x9000 && pssVerify(pubA, payload, r.getData()), String.format("%04X", r.getSW()));
        check("sau UNBLOCK: INFO giai ma dung", Arrays.equals(readAll(0x82, 300), infoPlain), "");
        check("sau UNBLOCK: anh giai ma dung", Arrays.equals(readAll(0x74, 1500), photoPlain), "");
        expectSw("CHANGE_PIN (8 chu so, 55555555)", tx(0x21, lv("55555555")), 0x9000);
        expectSw("RESET_SESSION", tx(0x50, null), 0x9000);
        expectSw("VERIFY_PIN 55555555", tx(0x20, lv("55555555")), 0x9000);
        r = tx(0x40, payload);
        check("sau CHANGE_PIN lan 2: khoa RSA dung duoc", r.getSW() == 0x9000 && pssVerify(pubA, payload, r.getData()), String.format("%04X", r.getSW()));
        check("sau CHANGE_PIN lan 2: du lieu giai ma dung", Arrays.equals(readAll(0x74, 1500), photoPlain), "");
        d = tx(0x63, 1, 0, null).getData();
        check("W_DEK khong doi qua doi PIN/UNBLOCK", Arrays.equals(d, wDekA), "");
        d = tx(0x63, 0, 0, null).getData();
        check("W_recovery khong doi qua doi PIN/UNBLOCK", Arrays.equals(d, wRecA), "");

        System.out.println("# A13. BLOCKED / ACTIVE lai");
        expectSw("SIGN_CHALLENGE trong phien PIN truoc khi BLOCKED", tx(0x40, payload), 0x9000);
        expectSw("SET_CARD_STATE BLOCKED", tx(0x61, 3, 0, lv(PUK)), 0x9000);
        expectSw("VERIFY_PIN khi BLOCKED", tx(0x20, lv("55555555")), 0x6985);
        expectSw("SIGN_CHALLENGE khi BLOCKED", tx(0x40, payload), 0x6985);
        expectSw("INFO_READ khi BLOCKED (phien bi huy)", tx(0x82, 0, 0, null), 0x6985);
        expectSw("UNBLOCK_PIN khi BLOCKED", tx(0x22, cat(lv(PUK), lv("111111"))), 0x6985);
        check("state=03", tx(0x10, null).getData()[18] == 3, "");
        expectSw("OBJ_RAW_READ khi BLOCKED (chi ban ma)", tx4(0x90, 1, 0, be16(0)), 0x9000);
        expectSw("SET_CARD_STATE ACTIVE lai", tx(0x61, 2, 0, lv(PUK)), 0x9000);
        expectSw("SIGN_CHALLENGE sau BLOCKED->ACTIVE: phien (va khoa RSA) da bi huy khi BLOCKED", tx(0x40, payload), 0x6982);
        expectSw("VERIFY_PIN", tx(0x20, lv("55555555")), 0x9000);
        r = tx(0x40, payload);
        check("SIGN_CHALLENGE sau VERIFY_PIN (ACTIVE lai)", r.getSW() == 0x9000 && pssVerify(pubA, payload, r.getData()), String.format("%04X", r.getSW()));
        expectSw("SIGN_TRANSACTION", tx(0x41, hex("0101020003")), 0x9000);

        System.out.println("# A14. PUK het luot (5 lan sai)");
        for (int i = 0; i < 4; i++) tx(0x61, 3, 0, lv("00000000"));
        expectSw("PUK sai lan 5 -> khoa", tx(0x61, 3, 0, lv("00000000")), 0x6983);
        expectSw("PUK dung khi da khoa", tx(0x61, 3, 0, lv(PUK)), 0x6983);
        expectSw("UNBLOCK_PIN khi PUK khoa", tx(0x22, cat(lv(PUK), lv("111111"))), 0x6983);
        d = tx(0x10, null).getData();
        check("pukTries=0", d[21] == 0, hex(d));
        expectSw("PIN van dung duoc khi PUK khoa", tx(0x20, lv("55555555")), 0x9000);
        expectSw("SIGN_CHALLENGE khi PUK khoa (PIN dung)", tx(0x40, payload), 0x9000);
    }

    // ======================================================================== PHA B: khoi phuc
    static void phaseB() throws Exception {
        System.out.println("# B. Mat the -> khoi phuc sang the moi (RESTORE)");
        reinstall();
        ResponseAPDU r;
        byte[] d;
        byte[] cardIdB = hex("A1A2A3A4A5A6A7A8A9AAABACADAEAFB0");
        byte[] keyIdB = hex("B1B2B3B4B5B6B7B8B9BABBBCBDBEBFC0");
        String pinB = "654321", pukB = "98765432101";
        expectSw("PERSONALIZE_RESTORE khi chua RESTORE_BEGIN", tx(0x66, persData(cardIdB, keyIdB, 1000, pinB, pukB)), 0x6985);
        expectSw("RESTORE_BEGIN", tx(0x64, null), 0x9000);
        r = tx(0x65, 0, 0, null);
        expectSw("GET_TRANSPORT_KEY modulus", r, 0x9000);
        byte[] tmod = r.getData();
        check("transport modulus 256 B, bit cao 1", tmod.length == 256 && (tmod[0] & 0x80) != 0, "len=" + tmod.length);
        byte[] texp = tx(0x65, 1, 0, null).getData();
        check("transport exponent 010001", hex(texp).equals("010001"), hex(texp));
        expectSw("GET_TRANSPORT_KEY P1 sai", tx(0x65, 2, 0, null), 0x6A86);
        byte[] tmod2 = tx(0x65, 0, 0, null).getData();
        check("khoa van chuyen on dinh giua 2 lan doc", Arrays.equals(tmod, tmod2), "");

        // Recovery Service: giai W_recovery -> MK, bao MK bang OAEP vao khoa van chuyen
        byte[] mkSvc = oaepDecrypt(recKp.getPrivate(), wRecA);
        check("Recovery Service giai W_recovery (the A) ra MK", mkSvc != null && Arrays.equals(mkSvc, mk), "");
        RSAPublicKey tpub = (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(
                new RSAPublicKeySpec(new BigInteger(1, tmod), new BigInteger(1, texp)));
        byte[] mkT = oaepEncrypt(tpub, mkSvc);
        check("mkT 256 B", mkT.length == 256, "");

        // loi: stage sai kich thuoc / thieu
        expectSw("PERSONALIZE_RESTORE thieu stage", tx(0x66, persData(cardIdB, keyIdB, 1000, pinB, pukB)), 0x6985);
        check("stage chi RecoveryPub (259)", stageAll(recPub259), "");
        expectSw("PERSONALIZE_RESTORE stage thieu mkT/W_DEK", tx(0x66, persData(cardIdB, keyIdB, 1000, pinB, pukB)), 0x6985);
        // loi: W_DEK bi sua
        byte[] badW = wDekA.clone(); badW[30] ^= 1;
        check("stage voi W_DEK hong", stageAll(cat(recPub259, mkT, badW)), "");
        expectSw("PERSONALIZE_RESTORE W_DEK hong -> 6A80", tx(0x66, persData(cardIdB, keyIdB, 1000, pinB, pukB)), 0x6A80);
        check("the van BLANK", tx(0x11, null).getData()[0] == 0, "");
        // loi: mkT cua MK khac (W_DEK khong giai duoc)
        byte[] otherMk = rnd(32, 99);
        check("stage voi mkT cua MK khac", stageAll(cat(recPub259, oaepEncrypt(tpub, otherMk), wDekA)), "");
        expectSw("PERSONALIZE_RESTORE MK sai -> 6A80", tx(0x66, persData(cardIdB, keyIdB, 1000, pinB, pukB)), 0x6A80);
        // loi: mkT rac
        check("stage voi mkT rac", stageAll(cat(recPub259, hexFillMod(rnd(256, 5)), wDekA)), "");
        expectSw("PERSONALIZE_RESTORE mkT rac (OAEP loi) -> 6A80", tx(0x66, persData(cardIdB, keyIdB, 1000, pinB, pukB)), 0x6A80);
        check("the van BLANK sau cac loi", tx(0x11, null).getData()[0] == 0, "");
        expectSw("GET_TRANSPORT_KEY van con (chua hoan tat)", tx(0x65, 0, 0, null), 0x9000);

        check("stage dung: RecoveryPub || mkT || W_DEK (575 B)", stageAll(cat(recPub259, mkT, wDekA)), "");
        expectSw("PERSONALIZE_RESTORE", tx(0x66, persData(cardIdB, keyIdB, 1000, pinB, pukB)), 0x9000);
        d = tx(0x10, null).getData();
        check("the B: state=01 flags=03 card_id moi kdfIter=1000", d[18] == 1 && d[19] == 3 && hex(Arrays.copyOf(d, 16)).equals(hex(cardIdB)) && u16(d, 22) == 1000, hex(d));
        expectSw("khoa van chuyen bi xoa sau khi dung", tx(0x65, 0, 0, null), 0x6985);
        expectSw("RESTORE_BEGIN khi da INITIALIZED", tx(0x64, null), 0x6985);
        expectSw("PERSONALIZE_RESTORE lan 2", tx(0x66, persData(cardIdB, keyIdB, 1000, pinB, pukB)), 0x6985);
        byte[] modB = tx(0x30, 0, 0, null).getData();
        byte[] expB = tx(0x30, 1, 0, null).getData();
        check("RSA xac thuc the B MOI, khac the A", !Arrays.equals(modB, fixed(pubA[0], 256)), "");
        BigInteger[] pubB = {new BigInteger(1, modB), new BigInteger(1, expB)};
        byte[] wDekB = tx(0x63, 1, 0, null).getData();
        byte[] wRecB = tx(0x63, 0, 0, null).getData();
        check("W_DEK giu nguyen", Arrays.equals(wDekB, wDekA), "");
        check("W_recovery moi (OAEP ngau nhien) nhung van giai ra cung MK", !Arrays.equals(wRecB, wRecA) && Arrays.equals(oaepDecrypt(recKp.getPrivate(), wRecB), mk), "");

        byte[] payloadB = cat(new byte[]{1}, hex("010200010210"), cardIdB, hex("0310"), keyIdB, hex("0510"), new byte[16]);
        expectSw("SIGN_CHALLENGE the B khi INITIALIZED", tx(0x40, payloadB), 0x6985);
        expectSw("INFO_READ chua PIN", tx(0x82, 0, 0, null), 0x6982);
        expectSw("VERIFY_PIN mac dinh the B (MK khoi phuc -> giai W_AUTH moi)", tx(0x20, lv(pinB)), 0x9000);
        expectSw("SET_CARD_STATE ACTIVE (PUK the B, giu phien PIN)", tx(0x61, 2, 0, lv(pukB)), 0x9000);
        r = tx(0x40, payloadB);
        check("CARD_AUTH the B verify bang khoa MOI (ngay sau ACTIVE)", r.getSW() == 0x9000 && pssVerify(pubB, payloadB, r.getData()), String.format("%04X", r.getSW()));
        check("chu ky the B KHONG verify bang khoa cu (A)", r.getSW() == 0x9000 && !pssVerify(pubA, payloadB, r.getData()), "");
        expectSw("RESET_SESSION (the B)", tx(0x50, null), 0x9000);
        expectSw("SIGN_CHALLENGE the B khong PIN", tx(0x40, payloadB), 0x6982);
        expectSw("EXPORT_ESCROW the B P1=2 (khong export W_AUTH)", tx(0x63, 2, 0, null), 0x6A86);
        expectSw("VERIFY_PIN mac dinh the B", tx(0x20, lv(pinB)), 0x9000);
        expectSw("INFO_READ con PIN_MUST_CHANGE", tx(0x82, 0, 0, null), 0x6985);
        expectSw("INFO_COMMIT khi chua stage gi (len 1)", tx(0x81, be16(1)), 0x6985);
        check("the moi chua co du lieu", tx(0x83, null).getData()[0] == 0 && tx(0x70, null).getData()[0] == 0, "");
        // ghi lai ban ma sao luu
        expectSw("OBJ_RAW anh sao luu -> the B", rawWrite(2, photoLenBackup, photoTagBackup, photoBackup), 0x9000);
        expectSw("OBJ_RAW info sao luu -> the B", rawWrite(1, infoLenBackup, infoTag0, infoBackup), 0x9000);
        check("OBJ_RAW_READ the B == ban ma da luu", Arrays.equals(rawAll(1, 340), infoBackup) && Arrays.equals(rawAll(2, 1636), photoBackup), "");
        expectSw("CHANGE_PIN lan dau (the B)", tx(0x21, lv("777777")), 0x9000);
        r = tx(0x40, payloadB);
        check("the B: CHANGE_PIN giu khoa RSA dung duoc", r.getSW() == 0x9000 && pssVerify(pubB, payloadB, r.getData()), String.format("%04X", r.getSW()));
        check("the B: INFO_READ == thong tin goc the A", Arrays.equals(readAll(0x82, 300), infoPlain), "");
        check("the B: PHOTO_READ == anh goc the A", Arrays.equals(readAll(0x74, 1500), photoPlain), "");
        expectSw("RESET_SESSION", tx(0x50, null), 0x9000);
        expectSw("VERIFY_PIN moi (777777)", tx(0x20, lv("777777")), 0x9000);
        check("sau reset + verify: van doc dung", Arrays.equals(readAll(0x74, 1500), photoPlain), "");
        expectSw("SIGN_TRANSACTION the B", tx(0x41, hex("0101020003")), 0x9000);
        r = tx(0x40, payloadB);
        check("the B sau reset + VERIFY_PIN: CARD_AUTH verify bang khoa moi", r.getSW() == 0x9000 && pssVerify(pubB, payloadB, r.getData()), String.format("%04X", r.getSW()));
        // PUK the B hoat dong; UNBLOCK giu du lieu
        expectSw("RESET_SESSION", tx(0x50, null), 0x9000);
        for (int i = 0; i < 3; i++) tx(0x20, lv("000000"));
        check("PIN khoa", tx(0x10, null).getData()[20] == 0, "");
        expectSw("UNBLOCK the B bang PUK moi", tx(0x22, cat(lv(pukB), lv("13572468"))), 0x9000);
        expectSw("SIGN_CHALLENGE the B sau UNBLOCK (chua PIN)", tx(0x40, payloadB), 0x6982);
        expectSw("VERIFY_PIN 13572468", tx(0x20, lv("13572468")), 0x9000);
        r = tx(0x40, payloadB);
        check("the B: sau UNBLOCK + PIN moi khoa RSA van dung duoc", r.getSW() == 0x9000 && pssVerify(pubB, payloadB, r.getData()), String.format("%04X", r.getSW()));
        check("sau UNBLOCK the B: du lieu van doc dung", Arrays.equals(readAll(0x82, 300), infoPlain) && Arrays.equals(readAll(0x74, 1500), photoPlain), "");
        // the A cu: PUK cu khong dung cho the B
        expectSw("PUK cua the A khong dung cho the B", tx(0x61, 3, 0, lv(PUK)), 0x63C4);
    }

    /**
     * Quet INS 00..FF (P1 0..3, co/khong data) va kiem tra khong phan hoi nao chua 1 cua so lien tiep (64..256 B) la uoc cua modulus
     * (lo p hoac q) hay chua DP/DQ/PQ-suy-ra. Chi dung cua so 128 B can hang (p, q co 1024 bit, bit cao 1) de kiem tra uoc so.
     */
    static void privateKeyNotLeaked(String where, BigInteger n) throws Exception {
        int responses = 0, windows = 0;
        boolean leaked = false;
        int[] skip = {0x50, 0x75, 0x85, 0x61, 0x60, 0x66, 0x64};   // RESET_SESSION, *_DELETE, thay doi trang thai
        for (int ins = 0; ins < 256; ins++) {
            boolean sk = false;
            for (int x : skip) if (x == ins) sk = true;
            if (sk) continue;
            for (int p1 = 0; p1 < 4; p1++) {
                ResponseAPDU[] rs = {
                        ch.transmit(new CommandAPDU(0xB0, ins, p1, 0, 256)),
                        ch.transmit(new CommandAPDU(0xB0, ins, p1, 0, new byte[]{0, 0}, 256))};
                for (ResponseAPDU rr : rs) {
                    byte[] dd = rr.getData();
                    if (dd.length < 64) continue;
                    responses++;
                    for (int w = 0; w + 128 <= dd.length; w++) {
                        BigInteger c = new BigInteger(1, Arrays.copyOfRange(dd, w, w + 128));
                        windows++;
                        if (c.bitLength() > 1000 && !c.equals(n) && n.mod(c).signum() == 0) leaked = true;
                    }
                }
            }
        }
        System.out.printf("    (%s: %d phan hoi co data, %d cua so 128 B kiem tra uoc so cua modulus)%n", where, responses, windows);
        check("khong APDU nao tra ve p/q " + where, !leaked && responses > 0, "");
        // sweep co the de lai stage/phien: dua ve trang thai on dinh (khong dung RESET_SESSION neu dang trong phien)
    }

    static byte[] hexFillMod(byte[] b) { b[0] &= 0x3F; return b; }

    // ======================================================================== PHA C: thoi gian PBKDF2
    static void phaseC() throws Exception {
        System.out.println("# C. Do thoi gian PBKDF2 tren simulator (kdfIter 1000 / 50000 / 65535)");
        long[] ms = new long[3];
        int[] iters = {1000, 50000, 65535};
        for (int k = 0; k < 3; k++) {
            reinstall();
            check("stage RecoveryPub (kdf " + iters[k] + ")", stageAll(recPub259), "");
            long t0 = System.nanoTime();
            ResponseAPDU r = tx(0x60, persData(cardIdA, keyIdA, iters[k], DEF_PIN, PUK));
            long tp = (System.nanoTime() - t0) / 1000000;
            expectSw("PERSONALIZE kdfIter=" + iters[k], r, 0x9000);
            check("GET_CARD_INFO kdfIter=" + iters[k] + " (u16)", u16(tx(0x10, null).getData(), 22) == iters[k], "");
            ms[k] = Long.MAX_VALUE;                      // lay min cua 3 lan do (giam nhieu do JIT/scheduler)
            for (int rep = 0; rep < 3; rep++) {
                t0 = System.nanoTime();
                r = tx(0x20, lv(DEF_PIN));
                ms[k] = Math.min(ms[k], (System.nanoTime() - t0) / 1000000);
                if (rep == 0) expectSw("VERIFY_PIN kdfIter=" + iters[k], r, 0x9000);
            }
            byte[] pl = cat(hex("0101020001"), rnd(60, 3));
            expectSw("SET_CARD_STATE ACTIVE (kdf " + iters[k] + ", giu phien PIN)", tx(0x61, 2, 0, lv(PUK)), 0x9000);
            t0 = System.nanoTime();
            r = tx(0x40, pl);
            long ts = (System.nanoTime() - t0) / 1000000;
            check("SIGN_CHALLENGE sau VERIFY_PIN (kdf " + iters[k] + ") verify", r.getSW() == 0x9000
                    && pssVerify(new BigInteger[]{new BigInteger(1, tx(0x30, 0, 0, null).getData()), BigInteger.valueOf(65537)}, pl, r.getData()), String.format("%04X", r.getSW()));
            System.out.printf("    kdfIter=%d: SIGN_CHALLENGE = %d ms%n", iters[k], ts);
            t0 = System.nanoTime();
            ResponseAPDU w = tx(0x20, lv("000000"));
            long tw = (System.nanoTime() - t0) / 1000000;
            expectSw("VERIFY_PIN sai kdfIter=" + iters[k], w, 0x63C2);
            System.out.printf("    kdfIter=%d: PERSONALIZE=%d ms (2 PBKDF2 + sinh RSA), VERIFY_PIN dung=%d ms, VERIFY_PIN sai=%d ms%n", iters[k], tp, ms[k], tw);
            if (k > 0) System.out.printf("    ~ %.1f us moi vong PBKDF2 (VERIFY_PIN dung gom 1 PBKDF2 + 2 giai GCM)%n", ms[k] * 1000.0 / iters[k]);
        }
        check("thoi gian ti le voi so vong (50000 >= 10x 1000; 65535 ~ 50000 or hon)", ms[1] >= 10 * Math.max(1, ms[0]) && ms[2] * 10 >= ms[1] * 9, ms[0] + "/" + ms[1] + "/" + ms[2]);
        System.out.printf("    ti le thoi gian 65535/50000 = %.2f (ly thuyet 1.31; chi de tham khao, do nhieu theo tai may)%n", ms[2] / (double) ms[1]);
    }

    // ======================================================================== ham dung chung
    static byte[] flip(byte[] b, int pos) { byte[] c = b.clone(); c[pos] ^= 1; return c; }

    static int storage(int len) { return 8 + len + 16 * ((len + 191) / 192); }

    /** Doc lien tiep bang INS (74/82): offset tang theo so byte nhan duoc; null neu loi. */
    static byte[] readAll(int ins, int total) throws Exception {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        while (o.size() < total) {
            ResponseAPDU r = tx(ins, o.size() >> 8, o.size() & 0xFF, null);
            if (r.getSW() != 0x9000 || r.getData().length == 0) return null;
            o.writeBytes(r.getData());
        }
        return o.toByteArray();
    }

    /** OBJ_RAW_READ toan bo vung luu (len = so byte vung luu). */
    static byte[] rawAll(int type, int total) throws Exception {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        while (o.size() < total) {
            ResponseAPDU r = tx4(0x90, type, 0, be16(o.size()));
            if (r.getSW() != 0x9000 || r.getData().length == 0) return null;
            o.writeBytes(r.getData());
        }
        return o.toByteArray();
    }

    /** OBJ_RAW_BEGIN/WRITE.../COMMIT; tra ve SW cua buoc dau tien loi hoac cua COMMIT. */
    static int rawWrite(int type, int len, byte[] tag8, byte[] raw) throws Exception {
        int sw = tx(0x91, type, 0, cat(be16(len), tag8)).getSW();
        if (sw != 0x9000) return sw;
        for (int off = 0; off < raw.length; off += 190) {
            int n = Math.min(190, raw.length - off);
            sw = tx(0x92, type, 0, cat(be16(off), Arrays.copyOfRange(raw, off, off + n))).getSW();
            if (sw != 0x9000) return sw;
        }
        return tx(0x93, type, 0, null).getSW();
    }

    static int infoWriteAll(byte[] plain) throws Exception {
        for (int off = 0; off < plain.length; off += 200) {
            int n = Math.min(200, plain.length - off);
            int sw = tx(0x80, off >> 8, off & 0xFF, Arrays.copyOfRange(plain, off, off + n)).getSW();
            if (sw != 0x9000) return sw;
        }
        return tx(0x81, be16(plain.length)).getSW();
    }

    static int photoWriteAll(byte[] plain) throws Exception {
        int sw = tx(0x71, cat(be16(plain.length), tag8(plain))).getSW();
        if (sw != 0x9000) return sw;
        for (int off = 0; off < plain.length; off += 192) {
            int n = Math.min(192, plain.length - off);
            sw = tx(0x72, off >> 8, off & 0xFF, Arrays.copyOfRange(plain, off, off + n)).getSW();
            if (sw != 0x9000) return sw;
        }
        return tx(0x73, null).getSW();
    }

    static void photoRoundTrip(int len) throws Exception {
        byte[] p = rnd(len, 1000 + len);
        int sw = photoWriteAll(p);
        check("anh " + len + " B: ghi (BEGIN/WRITE x" + ((len + 191) / 192) + "/COMMIT)", sw == 0x9000, String.format("%04X", sw));
        if (sw != 0x9000) return;
        check("anh " + len + " B: PHOTO_READ == goc", Arrays.equals(readAll(0x74, len), p), "");
        byte[] raw = rawAll(2, storage(len));
        check("anh " + len + " B: vung luu " + storage(len) + " B; Java giai ma bang DEK == goc",
                raw != null && raw.length == storage(len) && Arrays.equals(javaDecrypt(2, len, tag8(p), raw), p), "");
        byte[] d = tx(0x70, null).getData();
        check("anh " + len + " B: GET_PHOTO_INFO len/tag/capacity>=len", u16(d, 1) == len && Arrays.equals(tail(d, 3, 8), tag8(p)) && u16(d, 11) >= len, hex(d));
        if (len == 3072) {
            expectSw("PHOTO_READ sau block cuoi (offset 3072)", tx(0x74, 0x0C, 0x00, null), 0x6A80);
        }
    }

    static void infoRoundTrip(int len) throws Exception {
        byte[] p = rnd(len, 2000 + len);
        int sw = infoWriteAll(p);
        check("info " + len + " B: ghi", sw == 0x9000, String.format("%04X", sw));
        if (sw != 0x9000) return;
        check("info " + len + " B: INFO_READ == goc", Arrays.equals(readAll(0x82, len), p), "");
        byte[] raw = rawAll(1, storage(len));
        check("info " + len + " B: vung luu " + storage(len) + " B; Java giai ma bang DEK == goc",
                raw != null && raw.length == storage(len) && Arrays.equals(javaDecrypt(1, len, infoTag0, raw), p), "");
        byte[] d = tx(0x83, null).getData();
        check("info " + len + " B: INFO_STATUS len", u16(d, 1) == len, hex(d));
    }

    // ---------- crypto phia client (dung chung de chung minh tuan thu spec) ----------
    static byte[] oaepDecrypt(java.security.PrivateKey k, byte[] c) {
        try {
            javax.crypto.Cipher dc = javax.crypto.Cipher.getInstance("RSA/ECB/OAEPPadding");
            dc.init(javax.crypto.Cipher.DECRYPT_MODE, k, new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT));
            return dc.doFinal(c);
        } catch (Exception e) { return null; }
    }
    static byte[] oaepEncrypt(java.security.PublicKey k, byte[] m) throws Exception {
        javax.crypto.Cipher ec = javax.crypto.Cipher.getInstance("RSA/ECB/OAEPPadding");
        ec.init(javax.crypto.Cipher.ENCRYPT_MODE, k, new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT));
        return ec.doFinal(m);
    }
    /** W = iv[12] || ct[32] || tag[16]; tra ve khoa 32 B hoac null neu tag sai. */
    static byte[] gcmUnwrap(byte[] key, String aad, byte[] w) {
        try {
            javax.crypto.Cipher c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
            c.init(javax.crypto.Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, w, 0, 12));
            c.updateAAD(aad.getBytes("US-ASCII"));
            return c.doFinal(w, 12, 48);
        } catch (Exception e) { return null; }
    }
    /** Giai ma doi tuong theo spec: prefix[8] || (ct_i||tag_i)...; IV_i=prefix||i(u32); AAD_i="SRC.OBJ"||type||len||i||tag8. */
    static byte[] javaDecrypt(int type, int len, byte[] tag8, byte[] raw) {
        try {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            int chunks = (len + 191) / 192;
            if (raw.length != storage(len)) return null;
            for (int i = 0; i < chunks; i++) {
                int n = Math.min(192, len - 192 * i);
                int off = 8 + 208 * i;
                byte[] iv = cat(Arrays.copyOf(raw, 8), new byte[]{0, 0, (byte) (i >> 8), (byte) i});
                byte[] aad = cat("SRC.OBJ".getBytes("US-ASCII"), new byte[]{(byte) type}, be16(len), be16(i), tag8);
                javax.crypto.Cipher c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
                c.init(javax.crypto.Cipher.DECRYPT_MODE, new SecretKeySpec(dek, "AES"), new GCMParameterSpec(128, iv));
                c.updateAAD(aad);
                out.writeBytes(c.doFinal(raw, off, n + 16));
            }
            return out.toByteArray();
        } catch (Exception e) { return null; }
    }

    // ---------- xac minh RSASSA-PSS (SHA-256, MGF1-SHA-256, salt 32) ----------
    static boolean jcaWarned = false;

    /** Ket qua dung khi BigInteger EMSA-PSS-VERIFY thu cong DONG Y voi java.security Signature (neu provider co san). */
    static boolean pssVerify(BigInteger[] pub, byte[] msg, byte[] sig) throws Exception {
        boolean manual = pssVerifyManual(pub, msg, sig);
        Boolean jca = null;
        try {
            java.security.Signature v = java.security.Signature.getInstance("RSASSA-PSS");
            v.setParameter(new PSSParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, 32, 1));
            v.initVerify(KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(pub[0], pub[1])));
            v.update(msg);
            try { jca = v.verify(sig); } catch (java.security.SignatureException se) { jca = Boolean.FALSE; }
        } catch (Exception e) {
            if (!jcaWarned) { System.out.println("    (java.security RSASSA-PSS khong dung duoc: " + e + " -> chi dung BigInteger)"); jcaWarned = true; }
        }
        if (jca != null && jca.booleanValue() != manual) {
            System.out.println("    CANH BAO: JCA=" + jca + " nhung BigInteger=" + manual);
            return false;
        }
        return manual;
    }

    static byte[] mgf1(byte[] seed, int len) throws Exception {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        for (int c = 0; o.size() < len; c++) o.writeBytes(sha256(cat(seed, new byte[]{0, 0, 0, (byte) c})));
        return Arrays.copyOf(o.toByteArray(), len);
    }

    static boolean pssVerifyManual(BigInteger[] pub, byte[] msg, byte[] sig) throws Exception {
        BigInteger n = pub[0], e = pub[1];
        if (sig.length != 256) return false;
        BigInteger s = new BigInteger(1, sig);
        if (s.compareTo(n) >= 0) return false;
        byte[] em = fixed(s.modPow(e, n), 256);
        if ((em[255] & 0xFF) != 0xBC || (em[0] & 0x80) != 0) return false;
        byte[] maskedDb = Arrays.copyOf(em, 223);
        byte[] h = Arrays.copyOfRange(em, 223, 255);
        byte[] mask = mgf1(h, 223);
        byte[] db = new byte[223];
        for (int i = 0; i < 223; i++) db[i] = (byte) (maskedDb[i] ^ mask[i]);
        db[0] &= 0x7F;
        for (int i = 0; i < 190; i++) if (db[i] != 0) return false;
        if (db[190] != 1) return false;
        byte[] salt = Arrays.copyOfRange(db, 191, 223);
        byte[] h2 = sha256(cat(new byte[8], sha256(msg), salt));
        return Arrays.equals(h, h2);
    }

    static int indexOf(byte[] hay, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= hay.length; i++) {
            for (int j = 0; j < needle.length; j++) if (hay[i + j] != needle[j]) continue outer;
            return i;
        }
        return -1;
    }
}
