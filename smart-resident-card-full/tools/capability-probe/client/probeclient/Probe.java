package probeclient;

import java.io.FileInputStream;
import java.net.InetSocketAddress;
import java.security.*;
import java.security.spec.*;
import java.security.interfaces.*;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.Mac;
import javax.crypto.spec.*;
import javax.smartcardio.*;
import com.oracle.javacard.ams.*;
import com.oracle.javacard.ams.config.*;
import com.oracle.javacard.ams.script.*;

public class Probe {
    static CardChannel ch;
    static String hex(byte[] b) { StringBuilder sb = new StringBuilder(); for (byte x : b) sb.append(String.format("%02x", x)); return sb.toString(); }
    static byte[] hex(String s) { byte[] b = new byte[s.length()/2]; for (int i=0;i<b.length;i++) b[i]=(byte)Integer.parseInt(s.substring(2*i,2*i+2),16); return b; }

    /** gọi test, trả [status, data] ; data gom đủ qua INS 03 */
    static Object[] test(int id, byte[] data) throws Exception {
        long t0 = System.nanoTime();
        ResponseAPDU r = ch.transmit(data == null || data.length == 0 ? new CommandAPDU(0xB0, 0x01, id, 0, 256) : new CommandAPDU(0xB0, 0x01, id, 0, data, 256));
        long ms = (System.nanoTime() - t0) / 1_000_000;
        if (r.getSW() != 0x9000) return new Object[]{-1, ("SW=" + Integer.toHexString(r.getSW())).getBytes(), ms};
        byte[] d = r.getData();
        int status = d[0] & 0xFF;
        int len = ((d[1] & 0xFF) << 8) | (d[2] & 0xFF);
        byte[] out = new byte[len];
        int first = Math.min(len, d.length - 3);
        System.arraycopy(d, 3, out, 0, first);
        int off = first;
        while (off < len) {
            int n = Math.min(200, len - off);
            ResponseAPDU r2 = ch.transmit(new CommandAPDU(0xB0, 0x03, off >> 8, off & 0xFF, n));
            System.arraycopy(r2.getData(), 0, out, off, n);
            off += n;
        }
        return new Object[]{status, out, ms};
    }
    static void stage(byte[] mod) throws Exception {
        for (int off = 0; off < mod.length; off += 128) {
            int n = Math.min(128, mod.length - off);
            ch.transmit(new CommandAPDU(0xB0, 0x02, off >> 8, off & 0xFF, Arrays.copyOfRange(mod, off, off + n)));
        }
    }
    static void show(String name, Object[] r) {
        int st = (Integer) r[0];
        byte[] d = (byte[]) r[1];
        System.out.printf("%-34s status=%s %dms %s%n", name, st == 0 ? "OK" : ("ERR" + st), r[2], st == 0 ? (d.length <= 40 ? hex(d) : "(" + d.length + " B)") : (st == -1 ? new String(d) : ("reason=0x" + hex(d))));
    }
    static boolean ok(Object[] r) { return (Integer) r[0] == 0; }
    static byte[] bigToFixed(java.math.BigInteger n, int len) {
        byte[] b = n.toByteArray();
        if (b.length == len) return b;
        if (b.length == len + 1 && b[0] == 0) return Arrays.copyOfRange(b, 1, b.length);
        byte[] o = new byte[len]; System.arraycopy(b, 0, o, len - b.length, b.length); return o;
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
        System.out.println("Da nap + install probe applet");
        try { run(); } finally {
            try { new APDUScript().append(undeploy).run(ch); } catch (Exception ignored) { }
            card.disconnect(true);
        }
    }

    static void run() throws Exception {
        ch.transmit(new CommandAPDU(0x00, 0xA4, 0x04, 0x00, hex("F050524F424501"), 256));
        Object[] r;

        String only = System.getProperty("only", "env,aes,gcm,pss,oaep,hmac");
        if (only.contains("env")) {
        r = test(10, null); show("T10 env", r);
        if (ok(r)) { byte[] d = (byte[]) r[1]; java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(d);
            System.out.printf("    EEPROM free=%d  RAM(reset)=%d  RAM(deselect)=%d  APDU buf=%d  objDeletion=%d  JCversion=%04x%n",
                bb.getShort() & 0xFFFF, bb.getShort() & 0xFFFF, bb.getShort() & 0xFFFF, bb.getShort() & 0xFFFF, bb.get(), bb.getShort() & 0xFFFF); }

        }
        if (only.contains("aes")) {
        for (int tt : new int[]{1, 14, 15, 16, 17}) { r = test(tt, null); show("T" + tt + " AES variants", r); }
        r = test(1, null);
        System.out.println("    kỳ vọng (khóa 00..1f, khối 0): " + hex(Cipher.getInstance("AES/ECB/NoPadding") == null ? new byte[0] : aes256(new byte[16])));
        r = test(11, null); show("T11 SecureRandom", r);
        r = test(12, "abc".getBytes()); show("T12 SHA-256(abc)", r);
        System.out.println("    kỳ vọng: " + hex(MessageDigest.getInstance("SHA-256").digest("abc".getBytes())));

        }
        if (only.contains("gcm")) {
        byte[] K = new byte[32]; for (int i = 0; i < 32; i++) K[i] = (byte) i;
        byte[] IV = new byte[12]; for (int i = 0; i < 12; i++) IV[i] = (byte) (0xA0 + i);
        for (int len : new int[]{16, 48, 192}) {
            byte[] p = new byte[len]; new SecureRandom().nextBytes(p);
            r = test(2, p); show("T2  AES-256-GCM enc " + len + "B", r);
            Cipher jc = Cipher.getInstance("AES/GCM/NoPadding");
            jc.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(K, "AES"), new GCMParameterSpec(128, IV));
            jc.updateAAD("hdr".getBytes());
            byte[] exp = jc.doFinal(p);
            if (ok(r)) System.out.println("    khớp Java AES/GCM: " + Arrays.equals((byte[]) r[1], exp));
            if (ok(r)) {
                Object[] d = test(3, (byte[]) r[1]); show("T3  GCM dec+verifyTag " + len + "B", d);
                if (ok(d)) System.out.println("    plaintext khớp: " + Arrays.equals((byte[]) d[1], p));
                byte[] bad = ((byte[]) r[1]).clone(); bad[0] ^= 1;
                Object[] d2 = test(3, bad); show("T3b GCM giải mã khi bản mã bị sửa", d2);
                byte[] bad2 = ((byte[]) r[1]).clone(); bad2[bad2.length - 1] ^= 1;
                Object[] d3 = test(3, bad2); show("T3c GCM giải mã khi tag bị sửa", d3);
            }
        }

        }
        if (only.contains("pss")) {
        for (String ts : (System.getProperty("pssTests","").isBlank() ? "18" : System.getProperty("pssTests")).split(",")) { int tt = Integer.parseInt(ts); { Object[] q = test(tt, "abc".getBytes()); show("T" + tt + " (18=PKCS1 19=PSS-SHA1 20=PSS-SHA256)", q); } }
        if (Boolean.getBoolean("pssFull")) {
        r = test(6, null); show("T6  genKeyPair RSA-2048 CRT", r);
        if (ok(r)) {
            byte[] mod = (byte[]) r[1];
            RSAPublicKey pub = (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(new java.math.BigInteger(1, mod), java.math.BigInteger.valueOf(65537)));
            byte[] msg = "hello-challenge-payload".getBytes();
            Object[] s = test(26, msg); show("T7  RSA-PSS SHA-256 sign", s);
            if (ok(s)) {
                for (int salt : new int[]{32, 0, 20}) {
                    Signature v = Signature.getInstance("RSASSA-PSS");
                    v.setParameter(new PSSParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, salt, 1));
                    v.initVerify(pub); v.update(msg);
                    boolean good = false; try { good = v.verify((byte[]) s[1]); } catch (Exception e) { }
                    System.out.println("    verify bằng Java RSASSA-PSS(SHA-256, MGF1-SHA256, salt=" + salt + "): " + good);
                }
            }
        }

        }
        }
        if (only.contains("oaep")) {
        // ---- RSA OAEP (khóa Recovery ở backend; thẻ chỉ giữ public key)
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA"); g.initialize(2048);
        KeyPair rk = g.generateKeyPair();
        byte[] rmod = bigToFixed(((RSAPublicKey) rk.getPublic()).getModulus(), 256);
        stage(rmod);
        byte[] mk = new byte[32]; new SecureRandom().nextBytes(mk);
        r = test(4, mk); show("T4  RSA-OAEP(SHA-1) encrypt 32B", r);
        if (ok(r)) {
            Cipher dc = Cipher.getInstance("RSA/ECB/OAEPWithSHA-1AndMGF1Padding");
            dc.init(Cipher.DECRYPT_MODE, rk.getPrivate());
            try { System.out.println("    Java giải mã khớp: " + Arrays.equals(dc.doFinal((byte[]) r[1]), mk)); } catch (Exception e) { System.out.println("    Java giải mã LỖI " + e); }
        }
        r = test(5, mk); show("T5  RSA-OAEP(SHA-256) encrypt 32B", r);
        if (ok(r)) {
            Cipher dc = Cipher.getInstance("RSA/ECB/OAEPPadding");
            dc.init(Cipher.DECRYPT_MODE, rk.getPrivate(), new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT));
            try { System.out.println("    Java giải mã khớp: " + Arrays.equals(dc.doFinal((byte[]) r[1]), mk)); } catch (Exception e) { System.out.println("    Java giải mã LỖI " + e); }
        }

        }
        if (only.contains("hmac")) {
        // ---- HMAC + PBKDF2
        r = test(8, "Hi There".getBytes()); show("T8  HMAC-SHA256 (RFC4231 #1)", r);
        System.out.println("    kỳ vọng: b0344c61d8db38535ca8afceaf0bf12b881dc200c9833da726e9376c2e32cff7");
        byte[] salt = new byte[16]; Arrays.fill(salt, (byte) 0x55);
        for (int iters : new int[]{100, 1000, 4000}) {
            byte[] data = new byte[2 + 6]; data[0] = (byte) (iters >> 8); data[1] = (byte) iters; System.arraycopy("123456".getBytes(), 0, data, 2, 6);
            r = test(9, data); show("T9  PBKDF2-HMAC-SHA256 x" + iters, r);
            if (ok(r)) {
                byte[] exp = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(new PBEKeySpec("123456".toCharArray(), salt, iters, 256)).getEncoded();
                System.out.println("    khớp Java PBKDF2: " + Arrays.equals(exp, (byte[]) r[1]));
            }
        }
        }
    }
    static byte[] aes256(byte[] blk) throws Exception {
        byte[] K = new byte[32]; for (int i = 0; i < 32; i++) K[i] = (byte) i;
        Cipher c = Cipher.getInstance("AES/ECB/NoPadding"); c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(K, "AES")); return c.doFinal(blk);
    }
}
