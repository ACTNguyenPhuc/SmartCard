package com.smartresident.recovery;

import com.smartresident.admin.ConfigService;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Kho khóa Recovery = tệp PKCS12 trên đĩa, mô phỏng HSM ("simulated HSM").
 *
 * <p><b>Lựa chọn thiết kế (chỉ dùng JDK, không BouncyCastle):</b> JDK không có API công khai để tạo chứng chỉ X.509,
 * mà PKCS12 PrivateKeyEntry bắt buộc có chuỗi chứng chỉ. Lớp này tự dựng một chứng chỉ X.509 v1 tự ký tối thiểu
 * (DER viết tay, ký {@code SHA256withRSA}); JDK {@link CertificateFactory} phân tích lại để kiểm chứng. Kết quả là
 * tệp PKCS12 chuẩn: mở được bằng {@code keytool -list -keystore recovery.p12 -storetype PKCS12}. Khóa riêng được
 * bảo vệ bằng PBES2 (PBEWithHmacSHA256AndAES_256, mặc định của JDK 17) với mật khẩu kho; toàn vẹn bằng HmacPBESHA256.
 *
 * <p><b>Giới hạn (phải nêu khi báo cáo):</b> đây KHÔNG phải HSM — khóa riêng nằm trên đĩa của máy desktop, chỉ được
 * bảo vệ bằng mật khẩu (số vòng PBKDF2 của JDK mặc định 10 000, thấp); kẻ chiếm được máy khi quản trị viên nhập
 * mật khẩu có thể lấy khóa; không có dual-control/M-of-N; chỉ một mật khẩu duy nhất cho cả kho. Môi trường sản xuất cần HSM/KMS.
 *
 * <p>Mật khẩu là {@code char[]}: lớp này KHÔNG xóa mảng đầu vào (người gọi - service - xóa sau khi xong, để dùng lại
 * cho nhiều thao tác). Không log mật khẩu, khóa riêng, đường dẫn.
 */
public final class RecoveryKeyStore {

    public static final String SYSTEM_PROPERTY = "src.recovery.store";
    public static final String SETTING_PATH = "card.recovery.store_path";
    public static final int MIN_PASSPHRASE_LENGTH = 12;

    private static final Object LOCK = new Object();
    private static final SecureRandom RNG = new SecureRandom();

    private final Path file;

    public RecoveryKeyStore(Path file) {
        if (file == null) throw new IllegalArgumentException("file");
        this.file = file;
    }

    /** ~/.smartresident/recovery.p12 */
    public static Path defaultPath() {
        return Path.of(System.getProperty("user.home"), ".smartresident", "recovery.p12");
    }

    /** Thứ tự ưu tiên: -Dsrc.recovery.store > app_setting {@code card.recovery.store_path} (không rỗng) > mặc định. */
    public static Path configuredPath() {
        String sys = System.getProperty(SYSTEM_PROPERTY);
        if (sys != null && !sys.isBlank()) return expand(sys.trim());
        String st = null;
        try { st = new ConfigService().getString(SETTING_PATH, ""); } catch (RuntimeException ignored) { /* DB lỗi: dùng mặc định */ }
        if (st != null && !st.isBlank()) return expand(st.trim());
        return defaultPath();
    }

    public static RecoveryKeyStore open() { return new RecoveryKeyStore(configuredPath()); }

    private static Path expand(String p) {
        if (p.equals("~") || p.startsWith("~/") || p.startsWith("~\\")) {
            return Path.of(System.getProperty("user.home"), p.length() > 2 ? p.substring(2) : "");
        }
        return Path.of(p);
    }

    public Path path() { return file; }

    public boolean exists() { return Files.isRegularFile(file); }

    /** Khóa vừa tạo. */
    public record StoredKey(String alias, PublicKey publicKey) {}

    // ---- thao tác ------------------------------------------------------------------------------

    /**
     * Sinh cặp RSA-2048 mới + chứng chỉ tự ký, ghi vào kho dưới {@code alias}. Tạo tệp nếu chưa có (mật khẩu phải
     * >= {@value #MIN_PASSPHRASE_LENGTH} ký tự); nếu đã có thì mật khẩu phải khớp. Alias trùng -> CONFLICT.
     */
    public StoredKey generate(String alias, char[] passphrase) {
        checkAlias(alias);
        synchronized (LOCK) {
            boolean fresh = !exists();
            if (fresh) checkNewPassphrase(passphrase);
            KeyStore ks = fresh ? newEmpty() : load(passphrase);
            try {
                if (ks.containsAlias(alias)) throw new AppException(ErrorCode.CONFLICT, "Alias khóa Recovery đã tồn tại trong kho.");
                KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
                g.initialize(2048, RNG);
                KeyPair kp = g.generateKeyPair();
                Certificate cert = selfSigned(kp, "CN=SmartResident Recovery " + alias + ", O=Simulated HSM");
                ks.setKeyEntry(alias, kp.getPrivate(), passphrase, new Certificate[]{cert});
                save(ks, passphrase);
                return new StoredKey(alias, kp.getPublic());
            } catch (GeneralSecurityException e) {
                throw new AppException(ErrorCode.RECOVERY_KEYSTORE_ERROR, "Không tạo được khóa Recovery trong kho.", e);
            }
        }
    }

    /** Nạp khóa riêng; sai mật khẩu / thiếu alias -> RECOVERY_KEYSTORE_ERROR. Người gọi nên giữ ngắn và để GC. */
    public PrivateKey loadPrivateKey(String alias, char[] passphrase) {
        synchronized (LOCK) {
            KeyStore ks = load(passphrase);
            try {
                Key k = ks.getKey(alias, passphrase);
                if (!(k instanceof PrivateKey pk)) {
                    throw new AppException(ErrorCode.RECOVERY_KEYSTORE_ERROR, "Kho khóa không có khóa Recovery '" + alias + "'.");
                }
                return pk;
            } catch (GeneralSecurityException e) {
                throw badPassphrase(e);
            }
        }
    }

    public PublicKey loadPublicKey(String alias, char[] passphrase) {
        synchronized (LOCK) {
            KeyStore ks = load(passphrase);
            try {
                Certificate c = ks.getCertificate(alias);
                if (c == null) throw new AppException(ErrorCode.RECOVERY_KEYSTORE_ERROR, "Kho khóa không có khóa Recovery '" + alias + "'.");
                return c.getPublicKey();
            } catch (GeneralSecurityException e) {
                throw badPassphrase(e);
            }
        }
    }

    public boolean containsAlias(String alias, char[] passphrase) {
        synchronized (LOCK) {
            try { return load(passphrase).containsAlias(alias); }
            catch (GeneralSecurityException e) { throw badPassphrase(e); }
        }
    }

    public List<String> aliases(char[] passphrase) {
        synchronized (LOCK) {
            try { return new ArrayList<>(Collections.list(load(passphrase).aliases())); }
            catch (GeneralSecurityException e) { throw badPassphrase(e); }
        }
    }

    /** Xóa vĩnh viễn khóa riêng khỏi kho (dùng khi REVOKE). Không thể hoàn tác. */
    public void deleteEntry(String alias, char[] passphrase) {
        synchronized (LOCK) {
            KeyStore ks = load(passphrase);
            try {
                if (!ks.containsAlias(alias)) return;
                ks.deleteEntry(alias);
                save(ks, passphrase);
            } catch (GeneralSecurityException e) {
                throw new AppException(ErrorCode.RECOVERY_KEYSTORE_ERROR, "Không xóa được khóa khỏi kho.", e);
            }
        }
    }

    /** Ném RECOVERY_KEYSTORE_ERROR nếu kho không mở được với mật khẩu này. */
    public void verifyPassphrase(char[] passphrase) {
        synchronized (LOCK) { load(passphrase); }
    }

    // ---- nội bộ --------------------------------------------------------------------------------

    private static void checkAlias(String alias) {
        if (alias == null || !alias.matches("[A-Za-z0-9._-]{3,80}")) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Alias khóa Recovery gồm 3–80 ký tự chữ, số, '.', '_' hoặc '-'.");
        }
    }

    private static void checkNewPassphrase(char[] p) {
        if (p == null || p.length < MIN_PASSPHRASE_LENGTH) {
            throw new AppException(ErrorCode.VALIDATION_ERROR,
                    "Mật khẩu kho khóa Recovery phải có tối thiểu " + MIN_PASSPHRASE_LENGTH + " ký tự.");
        }
        if (!isAsciiPrintable(p)) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, ASCII_ONLY_MESSAGE);
        }
    }

    /** PKCS12 của JDK chỉ chấp nhận mật khẩu ASCII (không dấu tiếng Việt, không ký tự điều khiển). */
    public static final String ASCII_ONLY_MESSAGE =
            "Mật khẩu KeyStore chỉ được dùng ký tự ASCII (chữ không dấu, số, ký hiệu, dấu cách): kho PKCS12 không hỗ trợ chữ có dấu.";

    public static boolean isAsciiPrintable(char[] p) {
        if (p == null) return false;
        for (char c : p) if (c < 0x20 || c > 0x7E) return false;
        return true;
    }

    private static AppException badPassphrase(Exception cause) {
        return new AppException(ErrorCode.RECOVERY_KEYSTORE_ERROR,
                "Mật khẩu kho khóa Recovery không đúng hoặc kho bị hỏng.", cause);
    }

    private static KeyStore newEmpty() {
        try {
            KeyStore ks = KeyStore.getInstance("PKCS12");
            ks.load(null, null);
            return ks;
        } catch (GeneralSecurityException | IOException e) {
            throw new AppException(ErrorCode.RECOVERY_KEYSTORE_ERROR, "Không khởi tạo được kho khóa.", e);
        }
    }

    private KeyStore load(char[] passphrase) {
        if (passphrase == null || passphrase.length == 0) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng nhập mật khẩu kho khóa Recovery.");
        }
        if (!exists()) throw new AppException(ErrorCode.RECOVERY_KEYSTORE_ERROR, "Chưa có kho khóa Recovery (cần tạo khóa Recovery đầu tiên).");
        try (InputStream in = Files.newInputStream(file)) {
            KeyStore ks = KeyStore.getInstance("PKCS12");
            ks.load(in, passphrase);
            return ks;
        } catch (IOException | GeneralSecurityException e) {
            throw badPassphrase(e);   // sai mật khẩu và tệp hỏng cùng một thông báo, không lộ đường dẫn
        }
    }

    /** Ghi nguyên tử: tệp tạm cùng thư mục rồi đổi tên; đặt quyền 600 nếu hệ tệp hỗ trợ POSIX. */
    private void save(KeyStore ks, char[] passphrase) {
        try {
            Path dir = file.toAbsolutePath().getParent();
            Files.createDirectories(dir);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            ks.store(bos, passphrase);
            Path tmp = Files.createTempFile(dir, "recovery-", ".tmp");
            try {
                try { Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------")); }
                catch (UnsupportedOperationException ignored) { /* Windows: dựa vào ACL thư mục người dùng */ }
                try (OutputStream out = Files.newOutputStream(tmp)) { out.write(bos.toByteArray()); }
                try { Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
                catch (java.nio.file.AtomicMoveNotSupportedException e) { Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING); }
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException | GeneralSecurityException e) {
            throw new AppException(ErrorCode.RECOVERY_KEYSTORE_ERROR, "Không ghi được kho khóa Recovery.", e);
        }
    }

    // ---- chứng chỉ X.509 v1 tự ký tối thiểu (DER) -----------------------------------------------

    private static final byte[] OID_SHA256_RSA = {0x06, 0x09, 0x2A, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xF7, 0x0D, 0x01, 0x01, 0x0B};
    private static final byte[] OID_CN = {0x06, 0x03, 0x55, 0x04, 0x03};
    private static final byte[] OID_O = {0x06, 0x03, 0x55, 0x04, 0x0A};
    private static final DateTimeFormatter UTC_TIME = DateTimeFormatter.ofPattern("yyMMddHHmmss'Z'");

    static Certificate selfSigned(KeyPair kp, String dn) throws GeneralSecurityException {
        byte[] algId = seq(OID_SHA256_RSA, new byte[]{0x05, 0x00});
        byte[] name = name(dn);
        ZonedDateTime from = ZonedDateTime.now(ZoneOffset.UTC).minusMinutes(5);
        ZonedDateTime to = from.plusYears(10);
        byte[] serial = new byte[16];
        RNG.nextBytes(serial);
        serial[0] &= 0x7F;
        if (serial[0] == 0) serial[0] = 0x01;
        byte[] tbs = seq(
                tlv(0x02, serial),
                algId,
                name,
                seq(tlv(0x17, ascii(UTC_TIME.format(from))), tlv(0x17, ascii(UTC_TIME.format(to)))),
                name,
                kp.getPublic().getEncoded());
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(kp.getPrivate());
        sig.update(tbs);
        byte[] s = sig.sign();
        byte[] bits = new byte[s.length + 1];
        System.arraycopy(s, 0, bits, 1, s.length);
        byte[] cert = seq(tbs, algId, tlv(0x03, bits));
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        return cf.generateCertificate(new ByteArrayInputStream(cert));
    }

    /** "CN=a, O=b" -> Name DER (mỗi RDN một SET{SEQ{OID, UTF8String}}). Chỉ hỗ trợ CN và O. */
    private static byte[] name(String dn) {
        List<byte[]> rdns = new ArrayList<>();
        for (String part : dn.split(",\\s*")) {
            int eq = part.indexOf('=');
            String k = part.substring(0, eq).trim();
            byte[] v = tlv(0x0C, part.substring(eq + 1).trim().getBytes(StandardCharsets.UTF_8));
            rdns.add(tlv(0x31, seq(k.equals("CN") ? OID_CN : OID_O, v)));
        }
        return tlv(0x30, concat(rdns.toArray(new byte[0][])));
    }

    private static byte[] ascii(String s) { return s.getBytes(StandardCharsets.US_ASCII); }

    private static byte[] seq(byte[]... parts) { return tlv(0x30, concat(parts)); }

    private static byte[] tlv(int tag, byte[] value) {
        byte[] len;
        int n = value.length;
        if (n < 0x80) len = new byte[]{(byte) n};
        else if (n < 0x100) len = new byte[]{(byte) 0x81, (byte) n};
        else if (n < 0x10000) len = new byte[]{(byte) 0x82, (byte) (n >> 8), (byte) n};
        else len = new byte[]{(byte) 0x83, (byte) (n >> 16), (byte) (n >> 8), (byte) n};
        byte[] out = new byte[1 + len.length + n];
        out[0] = (byte) tag;
        System.arraycopy(len, 0, out, 1, len.length);
        System.arraycopy(value, 0, out, 1 + len.length, n);
        return out;
    }

    private static byte[] concat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) n += p.length;
        byte[] out = new byte[n];
        int o = 0;
        for (byte[] p : parts) { System.arraycopy(p, 0, out, o, p.length); o += p.length; }
        return out;
    }

}
