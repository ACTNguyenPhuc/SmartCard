package com.smartresident.recovery;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

/** Kho khóa PKCS12 mô phỏng HSM (không cần DB). */
class RecoveryKeyStoreTest {

    @TempDir Path dir;

    @Test
    void generateRoundTripAndStandardPkcs12() throws Exception {
        RecoveryKeyStore ks = RecoveryTestKit.store(dir);
        assertFalse(ks.exists());
        RecoveryKeyStore.StoredKey k = ks.generate("recovery-test-1", RecoveryTestKit.pass());
        assertTrue(ks.exists());
        assertEquals(2048, ((RSAPublicKey) k.publicKey()).getModulus().bitLength());

        PrivateKey priv = ks.loadPrivateKey("recovery-test-1", RecoveryTestKit.pass());
        PublicKey pub = ks.loadPublicKey("recovery-test-1", RecoveryTestKit.pass());
        assertArrayEquals(k.publicKey().getEncoded(), pub.getEncoded());

        byte[] mk = RecoveryTestKit.random(32);
        byte[] w = RecoveryCrypto.encryptMk(pub, mk);
        assertEquals(256, w.length);
        assertArrayEquals(mk, RecoveryCrypto.decryptMk(priv, w));

        // Tệp là PKCS12 chuẩn: mở bằng KeyStore thường (như keytool) và chứng chỉ tự ký xác minh được
        KeyStore std = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(ks.path())) { std.load(in, RecoveryTestKit.pass()); }
        X509Certificate cert = (X509Certificate) std.getCertificate("recovery-test-1");
        cert.verify(cert.getPublicKey());
        cert.checkValidity();
        assertEquals("SHA256withRSA", cert.getSigAlgName());
        assertTrue(cert.getSubjectX500Principal().getName().contains("SmartResident Recovery"));
        assertArrayEquals(pub.getEncoded(), cert.getPublicKey().getEncoded());
    }

    @Test
    void wrongPassphraseAndMissingAliasAreKeystoreErrors() {
        RecoveryKeyStore ks = RecoveryTestKit.store(dir);
        ks.generate("recovery-a", RecoveryTestKit.pass());
        assertEquals(ErrorCode.RECOVERY_KEYSTORE_ERROR,
                assertThrows(AppException.class, () -> ks.loadPrivateKey("recovery-a", "Sai-mat-khau-123".toCharArray())).code());
        assertEquals(ErrorCode.RECOVERY_KEYSTORE_ERROR,
                assertThrows(AppException.class, () -> ks.loadPrivateKey("khong-co", RecoveryTestKit.pass())).code());
        assertEquals(ErrorCode.VALIDATION_ERROR,
                assertThrows(AppException.class, () -> ks.loadPrivateKey("recovery-a", new char[0])).code());
        // thông báo không lộ đường dẫn
        AppException e = assertThrows(AppException.class, () -> ks.verifyPassphrase("Sai-mat-khau-123".toCharArray()));
        assertFalse(e.getMessage().contains(dir.toString()));
    }

    @Test
    void newStoreNeedsLongPassphraseAndDuplicateAliasRejected() {
        RecoveryKeyStore ks = RecoveryTestKit.store(dir);
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class, () -> ks.generate("recovery-a", "ngan".toCharArray())).code());
        assertFalse(ks.exists());
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class, () -> ks.generate("x", RecoveryTestKit.pass())).code());
        ks.generate("recovery-a", RecoveryTestKit.pass());
        assertEquals(ErrorCode.CONFLICT, assertThrows(AppException.class, () -> ks.generate("recovery-a", RecoveryTestKit.pass())).code());
    }

    @Test
    void multipleKeysAndDelete() {
        RecoveryKeyStore ks = RecoveryTestKit.store(dir);
        ks.generate("recovery-a", RecoveryTestKit.pass());
        ks.generate("recovery-b", RecoveryTestKit.pass());
        assertEquals(2, ks.aliases(RecoveryTestKit.pass()).size());
        assertTrue(ks.containsAlias("recovery-b", RecoveryTestKit.pass()));
        ks.deleteEntry("recovery-a", RecoveryTestKit.pass());
        assertFalse(ks.containsAlias("recovery-a", RecoveryTestKit.pass()));
        assertDoesNotThrow(() -> ks.loadPrivateKey("recovery-b", RecoveryTestKit.pass()));
        ks.deleteEntry("recovery-a", RecoveryTestKit.pass());   // xóa lại alias không có: không lỗi
    }

    @Test
    void fileDoesNotContainPrivateKeyInTheClear() throws Exception {
        RecoveryKeyStore ks = RecoveryTestKit.store(dir);
        ks.generate("recovery-a", RecoveryTestKit.pass());
        byte[] priv = ks.loadPrivateKey("recovery-a", RecoveryTestKit.pass()).getEncoded();
        byte[] file = Files.readAllBytes(ks.path());
        byte[] probe = Arrays.copyOfRange(priv, priv.length - 64, priv.length);   // đoạn cuối PKCS#8 (CRT params)
        assertEquals(-1, indexOf(file, probe), "khóa riêng không được nằm dạng rõ trong tệp");
    }

    @Test
    void systemPropertyOverridesPath() {
        String old = System.getProperty(RecoveryKeyStore.SYSTEM_PROPERTY);
        try {
            System.setProperty(RecoveryKeyStore.SYSTEM_PROPERTY, dir.resolve("custom.p12").toString());
            assertEquals(dir.resolve("custom.p12"), RecoveryKeyStore.configuredPath());
        } finally {
            if (old == null) System.clearProperty(RecoveryKeyStore.SYSTEM_PROPERTY); else System.setProperty(RecoveryKeyStore.SYSTEM_PROPERTY, old);
        }
        assertTrue(RecoveryKeyStore.defaultPath().endsWith(Path.of(".smartresident", "recovery.p12")));
    }

    private static int indexOf(byte[] hay, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= hay.length; i++) {
            for (int j = 0; j < needle.length; j++) if (hay[i + j] != needle[j]) continue outer;
            return i;
        }
        return -1;
    }
}
