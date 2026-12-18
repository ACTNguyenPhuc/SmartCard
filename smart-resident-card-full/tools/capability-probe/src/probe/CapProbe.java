package probe;

import javacard.framework.*;
import javacard.security.*;
import javacardx.crypto.*;

/** Applet dò khả năng thuật toán của Java Card Simulator. INS=01, P1=test id. Phản hồi: [status][data...]. */
public class CapProbe extends Applet {
    private final byte[] stage = new byte[300];
    private short stageLen;
    private final byte[] work = new byte[600];
    private KeyPair kp;

    public static void install(byte[] b, short o, byte l) { new CapProbe().register(b, (short) (o + 1), b[o]); }

    public void process(APDU apdu) {
        if (selectingApplet()) return;
        byte[] buf = apdu.getBuffer();
        byte ins = buf[ISO7816.OFFSET_INS];
        short lc = (short) (buf[ISO7816.OFFSET_LC] & 0xFF);
        short read = apdu.setIncomingAndReceive();
        short n;
        if (ins == 0x02) { // stage chunk: P1P2 = offset
            short off = Util.getShort(buf, ISO7816.OFFSET_P1);
            Util.arrayCopyNonAtomic(buf, ISO7816.OFFSET_CDATA, stage, off, read);
            stageLen = (short) (off + read);
            return;
        }
        if (ins == 0x03) { // read work buffer: P1P2 = offset, Le
            short off = Util.getShort(buf, ISO7816.OFFSET_P1);
            short le = apdu.setOutgoing();
            Util.arrayCopyNonAtomic(work, off, buf, (short) 0, le);
            apdu.setOutgoingLength(le);
            apdu.sendBytes((short) 0, le);
            return;
        }
        byte test = buf[ISO7816.OFFSET_P1];
        byte status = 0;
        n = 0;
        short reason = 0;
        try {
            n = run(test, buf, lc);
        } catch (CryptoException e) { status = 1; reason = e.getReason(); }
        catch (SystemException e) { status = 2; reason = e.getReason(); }
        catch (ISOException e) { status = 3; reason = e.getReason(); }
        catch (CardRuntimeException e) { status = 4; reason = e.getReason(); }
        catch (Exception e) { status = 5; }
        short outLen = (status == 0) ? n : 2;
        if (status != 0) { Util.setShort(work, (short) 0, reason); }
        // dữ liệu ra ở work[0..outLen); trả tối đa 200 byte trong APDU này, phần còn lại đọc bằng INS 03
        short send = outLen > 200 ? 200 : outLen;
        buf[0] = status;
        Util.setShort(buf, (short) 1, outLen);
        Util.arrayCopyNonAtomic(work, (short) 0, buf, (short) 3, send);
        apdu.setOutgoing();
        apdu.setOutgoingLength((short) (3 + send));
        apdu.sendBytes((short) 0, (short) (3 + send));
    }

    private static final byte[] K256 = {0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23,24,25,26,27,28,29,30,31};
    private static final byte[] IV12 = {(byte)0xA0,(byte)0xA1,(byte)0xA2,(byte)0xA3,(byte)0xA4,(byte)0xA5,(byte)0xA6,(byte)0xA7,(byte)0xA8,(byte)0xA9,(byte)0xAA,(byte)0xAB};
    private static final byte[] AAD = {'h','d','r'};

    /** EMSA-PSS (SHA-256, MGF1-SHA256, salt 32) + RSA thô bằng khóa riêng kp. Kết quả 256 B ở work[0..256). */
    private short pssManual(byte[] buf, short lc) {
        MessageDigest md = MessageDigest.getInstance(MessageDigest.ALG_SHA_256, false);
        RandomData r = RandomData.getInstance(RandomData.ALG_SECURE_RANDOM);
        final short EM = 0, MH = 300, SALT = 332, H = 364;      // vùng làm việc trong work[]
        md.doFinal(buf, ISO7816.OFFSET_CDATA, lc, work, MH);
        r.generateData(work, SALT, (short) 32);
        md.reset();
        Util.arrayFillNonAtomic(work, (short) 400, (short) 8, (byte) 0);
        Util.arrayCopyNonAtomic(work, MH, work, (short) 408, (short) 32);
        Util.arrayCopyNonAtomic(work, SALT, work, (short) 440, (short) 32);
        md.doFinal(work, (short) 400, (short) 72, work, H);    // H = SHA256(0^8 || mHash || salt)
        // DB (223 B) = 0^190 || 01 || salt  tại work[0..223)
        Util.arrayFillNonAtomic(work, EM, (short) 190, (byte) 0);
        work[190] = 1;
        Util.arrayCopyNonAtomic(work, SALT, work, (short) 191, (short) 32);
        // MGF1(H, 223) xor vào DB, từng khối 32 B
        for (short i = 0; i < 7; i++) {
            Util.arrayCopyNonAtomic(work, H, work, (short) 400, (short) 32);
            work[432] = 0; work[433] = 0; work[434] = 0; work[435] = (byte) i;
            md.doFinal(work, (short) 400, (short) 36, work, (short) 440);
            short n = (short) (i == 6 ? 223 - 192 : 32);
            for (short j = 0; j < n; j++) work[(short) (i * 32 + j)] ^= work[(short) (440 + j)];
        }
        work[0] &= (byte) 0x7F;
        Util.arrayCopyNonAtomic(work, H, work, (short) 223, (short) 32);
        work[255] = (byte) 0xBC;
        Cipher c = Cipher.getInstance(Cipher.ALG_RSA_NOPAD, false);
        c.init(kp.getPrivate(), Cipher.MODE_ENCRYPT);
        return c.doFinal(work, (short) 0, (short) 256, work, (short) 0);
    }

    private short run(byte test, byte[] buf, short lc) {
        switch (test) {
            case 1: { // AES-256 ECB: khối 0 với khóa K256
                AESKey k = (AESKey) KeyBuilder.buildKey(KeyBuilder.TYPE_AES, KeyBuilder.LENGTH_AES_256, false);
                k.setKey(K256, (short) 0);
                Cipher c = Cipher.getInstance(Cipher.ALG_AES_BLOCK_256_ECB_NOPAD, false);
                c.init(k, Cipher.MODE_ENCRYPT);
                Util.arrayFillNonAtomic(work, (short) 100, (short) 16, (byte) 0);
                return c.doFinal(work, (short) 100, (short) 16, work, (short) 0);
            }
            case 2: { // AES-256-GCM encrypt: data trong APDU = plaintext
                AESKey k = (AESKey) KeyBuilder.buildKey(KeyBuilder.TYPE_AES, KeyBuilder.LENGTH_AES_256, false);
                k.setKey(K256, (short) 0);
                AEADCipher c = (AEADCipher) Cipher.getInstance(AEADCipher.CIPHER_AES_GCM, Cipher.PAD_NULL, false);
                c.init(k, Cipher.MODE_ENCRYPT, IV12, (short) 0, (short) 12);
                c.updateAAD(AAD, (short) 0, (short) 3);
                short o = c.doFinal(buf, ISO7816.OFFSET_CDATA, lc, work, (short) 0);
                short t = c.retrieveTag(work, o, (short) 16);
                return (short) (o + t);
            }
            case 3: { // AES-256-GCM decrypt: data = ct || tag(16). Trả plaintext hoặc lỗi xác thực.
                AESKey k = (AESKey) KeyBuilder.buildKey(KeyBuilder.TYPE_AES, KeyBuilder.LENGTH_AES_256, false);
                k.setKey(K256, (short) 0);
                AEADCipher c = (AEADCipher) Cipher.getInstance(AEADCipher.CIPHER_AES_GCM, Cipher.PAD_NULL, false);
                c.init(k, Cipher.MODE_DECRYPT, IV12, (short) 0, (short) 12);
                c.updateAAD(AAD, (short) 0, (short) 3);
                short ctLen = (short) (lc - 16);
                short o = c.doFinal(buf, ISO7816.OFFSET_CDATA, ctLen, work, (short) 0);
                if (!c.verifyTag(buf, (short) (ISO7816.OFFSET_CDATA + ctLen), (short) 16, (short) 16)) {
                    ISOException.throwIt((short) 0x6A99);
                }
                return o;
            }
            case 4: case 5: { // RSA-OAEP: dùng modulus 256 B đã stage, e=65537; mã hóa 32 byte trong APDU
                RSAPublicKey pk = (RSAPublicKey) KeyBuilder.buildKey(KeyBuilder.TYPE_RSA_PUBLIC, KeyBuilder.LENGTH_RSA_2048, false);
                pk.setModulus(stage, (short) 0, (short) 256);
                pk.setExponent(new byte[]{1,0,1}, (short) 0, (short) 3);
                Cipher c = (test == 4)
                        ? Cipher.getInstance(Cipher.ALG_RSA_PKCS1_OAEP, false)
                        : Cipher.getInstance(Cipher.CIPHER_RSA, Cipher.PAD_PKCS1_OAEP_SHA256, false);
                c.init(pk, Cipher.MODE_ENCRYPT);
                return c.doFinal(buf, ISO7816.OFFSET_CDATA, lc, work, (short) 0);
            }
            case 6: { // sinh RSA-2048 CRT, trả modulus
                kp = new KeyPair(KeyPair.ALG_RSA_CRT, KeyBuilder.LENGTH_RSA_2048);
                kp.genKeyPair();
                return ((RSAPublicKey) kp.getPublic()).getModulus(work, (short) 0);
            }
            case 7: { // RSA-PSS SHA-256 ký payload trong APDU bằng khóa của test 6
                Signature s = Signature.getInstance(Signature.ALG_RSA_SHA_256_PKCS1_PSS, false);
                s.init(kp.getPrivate(), Signature.MODE_SIGN);
                return s.sign(buf, ISO7816.OFFSET_CDATA, lc, work, (short) 0);
            }
            case 8: { // HMAC-SHA256: khóa 20 byte 0x0b, dữ liệu trong APDU
                HMACKey hk = (HMACKey) KeyBuilder.buildKey(KeyBuilder.TYPE_HMAC, KeyBuilder.LENGTH_HMAC_SHA_256_BLOCK_64, false);
                Util.arrayFillNonAtomic(work, (short) 100, (short) 20, (byte) 0x0b);
                hk.setKey(work, (short) 100, (short) 20);
                Signature s = Signature.getInstance(Signature.ALG_HMAC_SHA_256, false);
                s.init(hk, Signature.MODE_SIGN);
                return s.sign(buf, ISO7816.OFFSET_CDATA, lc, work, (short) 0);
            }
            case 9: { // PBKDF2-HMAC-SHA256, block 1; data = iterations[2] || pwd(ascii) ; salt = 16 byte 0x55 ; trả 32 byte
                short iters = Util.getShort(buf, ISO7816.OFFSET_CDATA);
                short pl = (short) (lc - 2);
                HMACKey hk = (HMACKey) KeyBuilder.buildKey(KeyBuilder.TYPE_HMAC, KeyBuilder.LENGTH_HMAC_SHA_256_BLOCK_64, false);
                hk.setKey(buf, (short) (ISO7816.OFFSET_CDATA + 2), pl);
                Signature s = Signature.getInstance(Signature.ALG_HMAC_SHA_256, false);
                s.init(hk, Signature.MODE_SIGN);
                // u1 = HMAC(P, salt || 00000001)
                Util.arrayFillNonAtomic(work, (short) 100, (short) 16, (byte) 0x55);
                work[116] = 0; work[117] = 0; work[118] = 0; work[119] = 1;
                s.sign(work, (short) 100, (short) 20, work, (short) 200);          // u = work[200..232)
                Util.arrayCopyNonAtomic(work, (short) 200, work, (short) 0, (short) 32); // T = u
                for (short i = 1; i < iters; i++) {
                    s.sign(work, (short) 200, (short) 32, work, (short) 200);
                    for (short j = 0; j < 32; j++) work[j] ^= work[(short) (200 + j)];
                }
                return 32;
            }
            case 10: { // thông tin môi trường
                short o = 0;
                o = Util.setShort(work, o, JCSystem.getAvailableMemory(JCSystem.MEMORY_TYPE_PERSISTENT));
                o = Util.setShort(work, o, JCSystem.getAvailableMemory(JCSystem.MEMORY_TYPE_TRANSIENT_RESET));
                o = Util.setShort(work, o, JCSystem.getAvailableMemory(JCSystem.MEMORY_TYPE_TRANSIENT_DESELECT));
                o = Util.setShort(work, o, (short) APDU.getCurrentAPDUBuffer().length);
                work[o++] = JCSystem.isObjectDeletionSupported() ? (byte) 1 : 0;
                o = Util.setShort(work, o, JCSystem.getVersion());
                return o;
            }
            case 11: { // SecureRandom 16 byte
                RandomData r = RandomData.getInstance(RandomData.ALG_SECURE_RANDOM);
                r.generateData(work, (short) 0, (short) 16);
                return 16;
            }
            case 12: { // SHA-256 trên dữ liệu APDU
                MessageDigest md = MessageDigest.getInstance(MessageDigest.ALG_SHA_256, false);
                return md.doFinal(buf, ISO7816.OFFSET_CDATA, lc, work, (short) 0);
            }
            case 13: { // ECB 256 sau khi setKey — bọc khóa 32 byte bằng AES-256 ECB (data = 32 byte)
                AESKey k = (AESKey) KeyBuilder.buildKey(KeyBuilder.TYPE_AES, KeyBuilder.LENGTH_AES_256, false);
                k.setKey(K256, (short) 0);
                Cipher c = Cipher.getInstance(Cipher.ALG_AES_BLOCK_256_ECB_NOPAD, false);
                c.init(k, Cipher.MODE_ENCRYPT);
                return c.doFinal(buf, ISO7816.OFFSET_CDATA, lc, work, (short) 0);
            }
            case 14: { AESKey k = (AESKey) KeyBuilder.buildKey(KeyBuilder.TYPE_AES, KeyBuilder.LENGTH_AES_256, false); k.setKey(K256, (short) 0);
                Cipher c = Cipher.getInstance(Cipher.ALG_AES_BLOCK_256_CBC_NOPAD, false);
                c.init(k, Cipher.MODE_ENCRYPT, new byte[16], (short) 0, (short) 16);
                Util.arrayFillNonAtomic(work, (short) 100, (short) 16, (byte) 0);
                return c.doFinal(work, (short) 100, (short) 16, work, (short) 0); }
            case 15: { AESKey k = (AESKey) KeyBuilder.buildKey(KeyBuilder.TYPE_AES, KeyBuilder.LENGTH_AES_256, false); k.setKey(K256, (short) 0);
                Cipher c = Cipher.getInstance(Cipher.CIPHER_AES_ECB, Cipher.PAD_NOPAD, false);
                c.init(k, Cipher.MODE_ENCRYPT);
                Util.arrayFillNonAtomic(work, (short) 100, (short) 16, (byte) 0);
                return c.doFinal(work, (short) 100, (short) 16, work, (short) 0); }
            case 16: { AESKey k = (AESKey) KeyBuilder.buildKey(KeyBuilder.TYPE_AES, KeyBuilder.LENGTH_AES_256, false); k.setKey(K256, (short) 0);
                Cipher c = Cipher.getInstance(Cipher.CIPHER_AES_CBC, Cipher.PAD_NOPAD, false);
                c.init(k, Cipher.MODE_ENCRYPT, new byte[16], (short) 0, (short) 16);
                Util.arrayFillNonAtomic(work, (short) 100, (short) 16, (byte) 0);
                return c.doFinal(work, (short) 100, (short) 16, work, (short) 0); }
            case 17: { AESKey k = (AESKey) KeyBuilder.buildKey(KeyBuilder.TYPE_AES, KeyBuilder.LENGTH_AES_128, false); k.setKey(K256, (short) 0);
                Cipher c = Cipher.getInstance(Cipher.ALG_AES_BLOCK_128_ECB_NOPAD, false);
                c.init(k, Cipher.MODE_ENCRYPT);
                Util.arrayFillNonAtomic(work, (short) 100, (short) 16, (byte) 0);
                return c.doFinal(work, (short) 100, (short) 16, work, (short) 0); }
            case 18: { kp = new KeyPair(KeyPair.ALG_RSA_CRT, KeyBuilder.LENGTH_RSA_2048); kp.genKeyPair();
                Signature s = Signature.getInstance(Signature.ALG_RSA_SHA_256_PKCS1, false);
                s.init(kp.getPrivate(), Signature.MODE_SIGN);
                return s.sign(buf, ISO7816.OFFSET_CDATA, lc, work, (short) 0); }
            case 19: { kp = new KeyPair(KeyPair.ALG_RSA_CRT, KeyBuilder.LENGTH_RSA_2048); kp.genKeyPair();
                Signature s = Signature.getInstance(Signature.ALG_RSA_SHA_PKCS1_PSS, false);
                s.init(kp.getPrivate(), Signature.MODE_SIGN);
                return s.sign(buf, ISO7816.OFFSET_CDATA, lc, work, (short) 0); }
            case 20: { kp = new KeyPair(KeyPair.ALG_RSA_CRT, KeyBuilder.LENGTH_RSA_2048); kp.genKeyPair();
                Signature s = Signature.getInstance(Signature.ALG_RSA_SHA_256_PKCS1_PSS, false);
                s.init(kp.getPrivate(), Signature.MODE_SIGN);
                return s.sign(buf, ISO7816.OFFSET_CDATA, lc, work, (short) 0); }
            case 21: { kp = new KeyPair(KeyPair.ALG_RSA_CRT, KeyBuilder.LENGTH_RSA_2048); kp.genKeyPair();
                Signature s = Signature.getInstance(MessageDigest.ALG_SHA_256, Signature.SIG_CIPHER_RSA, Cipher.PAD_PKCS1_PSS, false);
                s.init(kp.getPrivate(), Signature.MODE_SIGN);
                return s.sign(buf, ISO7816.OFFSET_CDATA, lc, work, (short) 0); }
            case 22: { Signature s = Signature.getInstance(Signature.ALG_RSA_SHA_256_PKCS1_PSS, false); return 1; }
            case 23: { kp = new KeyPair(KeyPair.ALG_RSA_CRT, KeyBuilder.LENGTH_RSA_2048); kp.genKeyPair();
                Signature s = Signature.getInstance(Signature.ALG_RSA_SHA_256_PKCS1_PSS, false);
                s.init(kp.getPrivate(), Signature.MODE_SIGN); return 2; }
            case 24: { kp = new KeyPair(KeyPair.ALG_RSA_CRT, KeyBuilder.LENGTH_RSA_2048); kp.genKeyPair();
                Signature s = Signature.getInstance(Signature.ALG_RSA_SHA_256_PKCS1_PSS, false);
                s.init(kp.getPrivate(), Signature.MODE_SIGN);
                s.update(buf, ISO7816.OFFSET_CDATA, lc);
                return s.sign(buf, (short) 0, (short) 0, work, (short) 0); }
            case 26: return pssManual(buf, lc);
            default:
                ISOException.throwIt(ISO7816.SW_INCORRECT_P1P2);
                return 0;
        }
    }
}
