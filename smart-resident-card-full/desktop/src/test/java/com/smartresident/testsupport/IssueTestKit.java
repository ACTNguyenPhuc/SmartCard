package com.smartresident.testsupport;

import com.smartresident.card.CardManager;
import com.smartresident.card.CardService;
import com.smartresident.card.SimulatedCardTransport;
import com.smartresident.cards.model.InitialSecrets;
import com.smartresident.cards.model.IssueResult;
import com.smartresident.cards.service.CardIssueService;
import com.smartresident.cards.service.IssueSession;
import com.smartresident.recovery.RecoveryCrypto;
import com.smartresident.recovery.RecoveryKeyService;
import com.smartresident.recovery.RecoveryKeyStore;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Bộ dựng cho test thẻ v2: một thẻ ảo thuần bộ nhớ (không ghi ~/.smartresident), CardIssueService trỏ vào nó, và các lối tắt để chạy
 * trọn luồng cấp thẻ (PIN mặc định -> {@link #issueFull}) hoặc cấp rồi cư dân đổi PIN ({@link #issueAndChangePin}).
 * Số vòng PBKDF2 của test = {@link CardTestSupport#KDF_ITER} qua hook {@link IssueSession#setKdfIterationsForTests(int)}.
 * Khóa Recovery phải có trong DB trước khi cấp: {@link #installRecoveryKey()} (chỉ public key, nhanh) hoặc
 * {@link #installRealRecoveryKey(Path)} (kho khóa PKCS12 thật, cần cho test khôi phục).
 */
public class IssueTestKit {
    public static final String STORE_PASSPHRASE = "Correct-Horse-12";

    public final SimulatedCardTransport sim = new SimulatedCardTransport(null);
    public final CardService svc = new CardService(sim);
    public final List<CardManager.ServerSideState> serverStates = new ArrayList<>();
    public final CardIssueService issue = new CardIssueService(() -> svc, serverStates::add);

    /** PIN cư dân chọn sau khi đổi PIN mặc định. */
    public char[] pin = "482916".toCharArray();
    /** PUK thật của thẻ vừa cấp (bản sao của kết quả). */
    public char[] puk;
    /** PIN mặc định trên thẻ vừa cấp. */
    public char[] pinInitial;
    public IssueResult last;

    public IssueTestKit() {
        sim.insertBlankCard();
        IssueSession.setKdfIterationsForTests(CardTestSupport.KDF_ITER);
    }

    /** Chèn khóa Recovery ACTIVE (khóa công khai của cặp khóa test, không có kho khóa riêng) nếu DB chưa có. */
    public static void installRecoveryKey() {
        if (CardFixtures.count("SELECT count(*) FROM recovery_key WHERE status='ACTIVE'") > 0) return;
        try (Connection c = PgTestSupport.connection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO recovery_key(alias, public_key, fingerprint, status) VALUES ('test-recovery', ?, ?, 'ACTIVE')")) {
            ps.setBytes(1, CardTestSupport.recoveryKeyPair().getPublic().getEncoded());
            ps.setString(2, RecoveryCrypto.fingerprint(CardTestSupport.recoveryKeyPair().getPublic()));
            ps.executeUpdate();
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Tạo khóa Recovery thật (PKCS12 trong {@code dir}) bằng quản trị viên; sau đó phiên đăng nhập là admin. */
    public static RecoveryKeyStore installRealRecoveryKey(Path dir) {
        RecoveryKeyStore store = new RecoveryKeyStore(dir.resolve("recovery.p12"));
        PgTestSupport.loginAdmin();
        new RecoveryKeyService(store).generateFirstKey(STORE_PASSPHRASE.toCharArray());
        return store;
    }

    /** Chạy bước 2..9 (thẻ ACTIVE trên chip, PIN mặc định) và trả phiên đang ở bước 10. */
    public IssueSession runUntilActivate(UUID residentId) {
        return runUntilActivate(issue.begin(residentId));
    }

    /** Chạy hết luồng cấp thẻ trên một phiên đã mở (vd từ reissue). */
    public IssueResult runIssue(IssueSession s) {
        last = runUntilActivate(s).activate();
        return last;
    }

    public IssueSession runUntilActivate(IssueSession s) {
        s.connectCard();
        s.confirmApplet();
        s.createRecord();
        InitialSecrets sec = s.prepareInitialSecrets();
        pinInitial = sec.pin().clone();
        puk = sec.puk().clone();
        sec.wipe();
        s.generateKey();
        s.registerPublicKey();
        s.verifyKeyOwnership();
        s.writeCardData();
        return s;
    }

    /** Cấp thẻ trọn vẹn; thẻ còn PIN mặc định (PIN_MUST_CHANGE). */
    public IssueResult issueFull(UUID residentId) {
        last = runUntilActivate(residentId).activate();
        return last;
    }

    /** Cấp thẻ rồi cư dân đổi PIN mặc định thành {@link #pin} (chip + resident_card.pin_changed_at). */
    public IssueResult issueAndChangePin(UUID residentId) {
        IssueResult r = issueFull(residentId);
        changePinOnChip(r.cardId(), pin);
        return r;
    }

    public void changePinOnChip(UUID cardId, char[] newPin) {
        svc.verifyPin(pinInitial.clone());
        svc.changePin(newPin.clone());
        svc.resetSession();
        CardFixtures.exec("UPDATE resident_card SET pin_changed_at = now() WHERE card_id = ?", cardId);
    }

    public byte[] pukBytes() {
        byte[] b = new byte[puk.length];
        for (int i = 0; i < b.length; i++) b[i] = (byte) puk[i];
        return b;
    }
}
