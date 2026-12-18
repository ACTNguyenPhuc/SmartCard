package com.smartresident.cards;

import com.smartresident.cardauth.CardAuthResult;
import com.smartresident.cards.model.IssueResult;
import com.smartresident.cards.model.ResidentCardInfo;
import com.smartresident.cards.service.PinPolicy;
import com.smartresident.cards.service.ResidentCardService;
import com.smartresident.cards.service.ResidentCardView;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.photo.ResidentPhotoService;
import com.smartresident.resident.service.ResidentService;
import com.smartresident.testsupport.CardFixtures;
import com.smartresident.testsupport.IssueTestKit;
import com.smartresident.testsupport.PgTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.UUID;

import static com.smartresident.testsupport.CardFixtures.count;
import static com.smartresident.testsupport.CardFixtures.exec;
import static com.smartresident.testsupport.CardFixtures.scalarString;
import static org.junit.jupiter.api.Assertions.*;

/** Tab "Xác thực thẻ" của cư dân: xem thẻ, xác thực RSA không cần PIN, đổi PIN bắt buộc lần đầu, đọc dữ liệu thẻ bằng PIN. */
@ExtendWith({PgTestSupport.class, PgTestSupport.ResetEach.class})
class ResidentCardServiceTest {

    private final CardTestKit kit = new CardTestKit();
    private final ResidentCardService rcs = new ResidentCardService(() -> kit.svc);
    private UUID resident;
    private byte[] expectedPhoto;

    @BeforeEach
    void setUp() {
        IssueTestKit.installRecoveryKey();
        PgTestSupport.loginAdmin();
        resident = UUID.fromString(scalarString("SELECT resident_id::text FROM resident WHERE resident_code='CD-0001'"));
    }

    /** Cấp thẻ thật cho CD-0001 (thu hồi thẻ seed v1 trước) rồi đăng nhập resident01. */
    private IssueResult issueForResident01() throws Exception {
        exec("UPDATE card_key SET status='REVOKED', revoked_at=now() WHERE card_id=(SELECT card_id FROM resident_card WHERE card_number='SRC-000101')");
        exec("UPDATE resident_card SET status='REVOKED', revoked_at=now() WHERE card_number='SRC-000101'");
        BufferedImage img = new BufferedImage(120, 150, BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < 120; x++) for (int y = 0; y < 150; y++) img.setRGB(x, y, (x * 2) << 16 | (y) << 8 | 0x30);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        ImageIO.write(img, "png", bo);
        new ResidentPhotoService().save(resident, bo.toByteArray());
        expectedPhoto = new ResidentPhotoService().get(resident).cardData();
        IssueResult r = kit.issueFull(resident);
        PgTestSupport.loginAs("resident01", "Demo@123");
        return r;
    }

    @Test
    void viewShowsCardStatusAndForcedPinChange() throws Exception {
        IssueResult card = issueForResident01();
        ResidentCardView v = rcs.view();
        assertEquals(card.cardNumber(), v.cardNumber());
        assertEquals("ACTIVE", v.status());
        assertEquals("RSA2048-PSS-SHA256", v.keyAlgorithm());
        assertEquals(card.fingerprint(), v.keyFingerprint());
        assertTrue(v.chipPresent());
        assertTrue(v.chipMatches());
        assertTrue(v.pinChangeRequired());
        assertNull(v.pinChangedAt());
        assertNotNull(v.chip());
    }

    @Test
    void cardAuthenticationNeedsPinThenRsa_evenWithDefaultPin() throws Exception {
        IssueResult card = issueForResident01();
        long challengesBefore = count("SELECT count(*) FROM card_challenge WHERE card_id=?::uuid", card.cardId().toString());   // 1: challenge cấp thẻ
        // PIN sai: PIN_INVALID, không phát challenge, thẻ trừ một lượt
        AppException bad = assertThrows(AppException.class, () -> rcs.authenticateCard("000111".toCharArray()));
        assertEquals(ErrorCode.PIN_INVALID, bad.code());
        assertEquals(2, bad.retriesLeft());
        assertEquals(challengesBefore, count("SELECT count(*) FROM card_challenge WHERE card_id=?::uuid", card.cardId().toString()));
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='PIN_INVALID' AND entity_id=?", card.cardNumber()));
        // không nhập PIN: bị từ chối ở service, không đụng tới thẻ
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class, () -> rcs.authenticateCard(null)).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class, () -> rcs.authenticateCard(new char[0])).code());
        // PIN đúng (kể cả PIN mặc định, CARD_AUTH được phép khi PIN_MUST_CHANGE): RSA thành công, PIN bị xóa
        char[] pin = PinPolicy.defaultPin();
        CardAuthResult r = rcs.authenticateCard(pin);
        for (char c : pin) assertEquals('\0', c);
        assertEquals(card.cardId(), r.cardId());
        assertEquals(3, kit.svc.getCardInfo().pinTriesLeft());
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action LIKE 'CARD_AUTH%' AND actor_username='resident01'"), "một lần xác thực = một dòng audit");
        // phiên PIN đã hủy sau khi xác thực xong
        assertEquals(ErrorCode.INVALID_STATE, assertThrows(AppException.class, () -> kit.svc.signChallenge(new byte[]{1, 1, 2, 0, 1})).code());
    }

    @Test
    void readCardDataBlockedUntilPinChangedThenWorks() throws Exception {
        IssueResult card = issueForResident01();
        AppException e = assertThrows(AppException.class, () -> rcs.readCardData(PinPolicy.defaultPin()));
        assertEquals(ErrorCode.PIN_CHANGE_REQUIRED, e.code());
        assertEquals(3, kit.svc.getCardInfo().pinTriesLeft(), "không gửi PIN cho thẻ khi chưa đổi PIN");

        rcs.changePin(PinPolicy.defaultPin(), "739204".toCharArray());
        ResidentCardView v = rcs.view();
        assertFalse(v.pinChangeRequired());
        assertNotNull(v.pinChangedAt());
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='CARD_PIN_CHANGED' AND entity_id=?", card.cardNumber()));
        assertEquals(0, count("SELECT count(*) FROM audit_log WHERE details::text LIKE '%739204%'"));

        ResidentCardInfo info = rcs.readCardData("739204".toCharArray());
        assertEquals("CD-0001", info.data().code());
        assertTrue(info.hasPhoto());
        assertArrayEquals(expectedPhoto, info.photoJpeg());
    }

    @Test
    void changePinPolicyAndWrongPinRetries() throws Exception {
        issueForResident01();
        char[] def = PinPolicy.defaultPin();
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class, () -> rcs.changePin(def.clone(), "654321".toCharArray())).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class, () -> rcs.changePin(def.clone(), def.clone())).code());
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(AppException.class, () -> rcs.changePin(def.clone(), "12ab56".toCharArray())).code());
        assertEquals(3, kit.svc.getCardInfo().pinTriesLeft(), "PIN mới sai chính sách thì không tốn lượt thử");
        AppException bad = assertThrows(AppException.class, () -> rcs.changePin("000111".toCharArray(), "739204".toCharArray()));
        assertEquals(ErrorCode.PIN_INVALID, bad.code());
        assertEquals(2, bad.retriesLeft());
        assertNull(scalarString("SELECT pin_changed_at FROM resident_card WHERE card_number=(SELECT card_number FROM resident_card WHERE resident_id=? AND status='ACTIVE')", resident));
        rcs.changePin(def.clone(), "739204".toCharArray());
        AppException again = assertThrows(AppException.class, () -> rcs.changePin("000111".toCharArray(), "905317".toCharArray()));
        assertEquals(ErrorCode.PIN_INVALID, again.code());
        assertEquals(2, again.retriesLeft());
        rcs.changePin("739204".toCharArray(), "905317".toCharArray());
    }

    @Test
    void otherResidentsCardOrMissingCardIsRefused() {
        // chip chứa thẻ của cư dân KHÁC; resident01 vẫn có thẻ seed (không ở trong đầu đọc)
        UUID other = new ResidentService().eligibleForCard().stream().filter(l -> !l.code().equals("CD-0001")).findFirst().orElseThrow().id();
        kit.issueFull(other);
        PgTestSupport.loginAs("resident01", "Demo@123");
        ResidentCardView v = rcs.view();
        assertEquals("SRC-000101", v.cardNumber());
        assertTrue(v.chipPresent());
        assertFalse(v.chipMatches());
        assertEquals(ErrorCode.CARD_MISMATCH, assertThrows(AppException.class, () -> rcs.authenticateCard(PinPolicy.defaultPin())).code());
        assertEquals(ErrorCode.CARD_MISMATCH, assertThrows(AppException.class,
                () -> rcs.changePin(PinPolicy.defaultPin(), "739204".toCharArray())).code());
        assertEquals(3, kit.svc.getCardInfo().pinTriesLeft(), "không gửi PIN tới thẻ của người khác");
        kit.sim.removeCard();
        ResidentCardView none = rcs.view();
        assertFalse(none.chipPresent());
        assertNotNull(none.chipMessage());
    }

    @Test
    void onlyCardSelfRoleCanUse() {
        PgTestSupport.loginAs("manager", "Demo@123");
        assertEquals(ErrorCode.PERMISSION_DENIED, assertThrows(AppException.class, rcs::view).code());
        assertEquals(ErrorCode.PERMISSION_DENIED, assertThrows(AppException.class, () -> rcs.authenticateCard(PinPolicy.defaultPin())).code());
    }
}
