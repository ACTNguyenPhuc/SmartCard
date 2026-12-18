package com.smartresident.cards;

import com.smartresident.card.CardInfo;
import com.smartresident.card.CardResidentData;
import com.smartresident.card.CardService;
import com.smartresident.card.SimulatedCardTransport;
import com.smartresident.carddata.CardResidentDataService;
import com.smartresident.cards.model.IssueResult;
import com.smartresident.cards.model.RestoreResult;
import com.smartresident.cards.service.CardRestoreService;
import com.smartresident.cards.service.PinPolicy;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.photo.CardPhotoService;
import com.smartresident.photo.ResidentPhotoService;
import com.smartresident.recovery.RecoveryCrypto;
import com.smartresident.recovery.RecoveryKeyService;
import com.smartresident.recovery.RecoveryKeyStore;
import com.smartresident.recovery.RecoveryRequest;
import com.smartresident.recovery.RecoveryRequestService;
import com.smartresident.recovery.RecoveryService;
import com.smartresident.admin.UserService;
import com.smartresident.resident.service.ResidentService;
import com.smartresident.security.Role;
import com.smartresident.testsupport.CardFixtures;
import com.smartresident.testsupport.IssueTestKit;
import com.smartresident.testsupport.PgTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static com.smartresident.testsupport.CardFixtures.count;
import static com.smartresident.testsupport.CardFixtures.exec;
import static com.smartresident.testsupport.CardFixtures.scalarString;
import static org.junit.jupiter.api.Assertions.*;

/** Khôi phục thẻ mất: yêu cầu (lễ tân) -> phê duyệt (ADMIN khác) -> thực hiện lên thẻ trống thứ hai, giữ nguyên MK/DEK/dữ liệu. */
@ExtendWith({PgTestSupport.class, PgTestSupport.ResetEach.class})
class CardRestoreServiceTest {

    @TempDir Path dir;
    private final CardTestKit kit = new CardTestKit();
    private final SimulatedCardTransport sim2 = new SimulatedCardTransport(null);
    private final CardService svc2 = new CardService(sim2);
    private RecoveryKeyStore store;
    private CardRestoreService restore;
    private UUID resident;
    private IssueResult oldCard;
    private final char[] pin = "482916".toCharArray();
    private byte[] photoBytes;

    @BeforeEach
    void setUp() throws Exception {
        store = IssueTestKit.installRealRecoveryKey(dir);          // đăng nhập admin
        new UserService().create("admin2", "Quản trị viên 2", null, null, Role.ADMIN, "Admin2@12345".toCharArray());
        resident = new ResidentService().eligibleForCard().get(0).id();
        BufferedImage img = new BufferedImage(160, 200, BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < 160; x++) for (int y = 0; y < 200; y++) img.setRGB(x, y, (x * 255 / 160) << 16 | (y * 255 / 200) << 8 | 0x40);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        ImageIO.write(img, "png", bo);
        photoBytes = bo.toByteArray();
        new ResidentPhotoService().save(resident, photoBytes);
        kit.pin = pin;
        oldCard = kit.issueAndChangePin(resident);
        sim2.insertBlankCard();
        restore = new CardRestoreService(() -> svc2, new RecoveryService(store), new RecoveryKeyService(store));
    }

    private RecoveryRequest approvedRequest() {
        PgTestSupport.loginAs("reception", "Demo@123");
        RecoveryRequest r = new RecoveryRequestService().create(oldCard.cardId(), "Cư dân báo mất thẻ", true, "Đã đối chiếu CCCD bản gốc");
        PgTestSupport.loginAs("admin2", "Admin2@12345");
        new RecoveryRequestService().approve(r.id(), "Đồng ý");
        PgTestSupport.loginAdmin();
        return r;
    }

    private char[] pass() { return IssueTestKit.STORE_PASSPHRASE.toCharArray(); }

    @Test
    void endToEndRestoreOntoSecondChipKeepsDataReadable() {
        CardResidentData before = new CardResidentDataService(() -> kit.svc).readFromCard(pin.clone());
        RecoveryRequest req = approvedRequest();
        List<String> steps = new ArrayList<>();
        RestoreResult res = restore.execute(req.id(), pass(), (code, msg) -> steps.add(code));

        assertEquals(List.of(CardRestoreService.STEP_CHECK_CHIP, CardRestoreService.STEP_OPEN_MK, CardRestoreService.STEP_BEGIN_RESTORE,
                CardRestoreService.STEP_PERSONALIZE, CardRestoreService.STEP_READ_KEY, CardRestoreService.STEP_VERIFY_KEY,
                CardRestoreService.STEP_RESTORE_DATA, CardRestoreService.STEP_FINALIZE, CardRestoreService.STEP_DONE), steps);
        assertNotEquals(oldCard.cardId(), res.newCardId());
        assertNotEquals(oldCard.cardNumber(), res.cardNumber());
        assertArrayEquals(PinPolicy.defaultPin(), res.secrets().pin());
        assertEquals(12, res.secrets().puk().length);

        // thẻ cũ REVOKED, thẻ mới ACTIVE với public key MỚI, yêu cầu EXECUTED, ký quỹ cũ CONSUMED, ký quỹ mới ACTIVE
        assertEquals("REVOKED", scalarString("SELECT status FROM resident_card WHERE card_id=?::uuid", oldCard.cardId().toString()));
        assertEquals("ACTIVE", scalarString("SELECT status FROM resident_card WHERE card_id=?::uuid", res.newCardId().toString()));
        assertNull(scalarString("SELECT pin_changed_at FROM resident_card WHERE card_id=?::uuid", res.newCardId().toString()));
        assertEquals("ACTIVE", scalarString("SELECT status FROM card_key WHERE card_id=?::uuid", res.newCardId().toString()));
        assertEquals("REVOKED", scalarString("SELECT status FROM card_key WHERE card_id=?::uuid", oldCard.cardId().toString()));
        assertNotEquals(oldCard.fingerprint(), scalarString("SELECT fingerprint FROM card_key WHERE card_id=?::uuid", res.newCardId().toString()));
        assertEquals("EXECUTED", scalarString("SELECT status FROM recovery_request WHERE request_id=?::uuid", req.id().toString()));
        assertEquals("CONSUMED", scalarString("SELECT status FROM card_key_escrow WHERE card_id=?::uuid", oldCard.cardId().toString()));
        assertEquals(1, count("SELECT count(*) FROM card_key_escrow WHERE card_id=?::uuid AND status='ACTIVE'", res.newCardId().toString()));
        assertEquals(1, count("SELECT count(*) FROM card_data_backup WHERE card_id=?::uuid AND obj_type=1", res.newCardId().toString()));
        assertEquals(1, count("SELECT count(*) FROM card_data_backup WHERE card_id=?::uuid AND obj_type=2", res.newCardId().toString()));

        // chip mới: ACTIVE + PIN_MUST_CHANGE, đúng card_id
        CardInfo info = svc2.getCardInfo();
        assertEquals(2, info.state());
        assertEquals(res.newCardId(), info.cardId());
        assertTrue(info.pinMustChange());

        // DEK/MK liên tục: dữ liệu cũ đọc được trên thẻ mới sau khi đổi PIN, cùng bản rõ (thông tin + ảnh)
        char[] newPin = "739204".toCharArray();
        svc2.verifyPin(PinPolicy.defaultPin());
        svc2.changePin(newPin.clone());
        svc2.resetSession();
        CardResidentData after = new CardResidentDataService(() -> svc2).readFromCard(newPin.clone());
        assertEquals(before, after);
        svc2.verifyPin(newPin.clone());
        byte[] photo = new CardPhotoService(() -> svc2).readCardPhoto();
        assertArrayEquals(new ResidentPhotoService().get(resident).cardData(), photo);

        // MK / PIN / PUK không lọt vào audit
        RecoveryService rs = new RecoveryService(store);
        try (var h = rs.openMasterKey(req.id(), pass())) {
            fail("yêu cầu đã EXECUTED không được mở MK lần nữa");
        } catch (AppException e) {
            assertEquals(ErrorCode.INVALID_STATE, e.code());
        }
        String pukS = new String(res.secrets().puk());
        assertEquals(0, count("SELECT count(*) FROM audit_log WHERE details::text LIKE ?", "%" + pukS + "%"));
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='CARD_RESTORED'"));
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='RECOVERY_MK_OPENED' AND outcome='SUCCESS'"));
    }

    @Test
    void masterKeyNeverAppearsInAudit() {
        RecoveryRequest req = approvedRequest();
        restore.execute(req.id(), pass(), null);
        // giải MK từ ký quỹ của thẻ cũ bằng khóa Recovery trong kho để so khớp với audit
        String hexW = scalarString("SELECT encode(w_recovery,'hex') FROM card_key_escrow WHERE card_id=?::uuid", oldCard.cardId().toString());
        byte[] mk = RecoveryCrypto.decryptMk(store.loadPrivateKey(
                scalarString("SELECT alias FROM recovery_key WHERE status='ACTIVE'"), pass()), HexFormat.of().parseHex(hexW));
        assertEquals(32, mk.length);
        String mkHex = HexFormat.of().formatHex(mk);
        String mkB64 = java.util.Base64.getEncoder().encodeToString(mk);
        assertEquals(0, count("SELECT count(*) FROM audit_log WHERE details::text ILIKE ? OR details::text LIKE ?", "%" + mkHex + "%", "%" + mkB64 + "%"));
    }

    @Test
    void sameUserCannotApproveOwnRequest() {
        PgTestSupport.loginAdmin();
        RecoveryRequest r = new RecoveryRequestService().create(oldCard.cardId(), "Mất thẻ", true, "Đã đối chiếu CCCD");
        AppException e = assertThrows(AppException.class, () -> new RecoveryRequestService().approve(r.id(), "tự duyệt"));
        assertEquals(ErrorCode.SEPARATION_OF_DUTIES, e.code());
        AppException ex = assertThrows(AppException.class, () -> restore.execute(r.id(), pass(), null));
        assertEquals(ErrorCode.INVALID_STATE, ex.code());
        assertTrue(svc2.getCardInfo().isBlank(), "chip mới vẫn trống");
    }

    @Test
    void unapprovedAndExpiredRequestsRefused() {
        PgTestSupport.loginAs("reception", "Demo@123");
        RecoveryRequest r = new RecoveryRequestService().create(oldCard.cardId(), "Mất thẻ", true, "Đã đối chiếu CCCD");
        PgTestSupport.loginAdmin();
        assertEquals(ErrorCode.INVALID_STATE, assertThrows(AppException.class, () -> restore.execute(r.id(), pass(), null)).code());
        PgTestSupport.loginAs("admin2", "Admin2@12345");
        new RecoveryRequestService().approve(r.id(), "ok");
        exec("UPDATE recovery_request SET requested_at = now() - interval '3 days', expires_at = now() - interval '1 hour' WHERE request_id=?", r.id());
        PgTestSupport.loginAdmin();
        assertEquals(ErrorCode.RECOVERY_EXPIRED, assertThrows(AppException.class, () -> restore.execute(r.id(), pass(), null)).code());
        assertEquals("ACTIVE", scalarString("SELECT status FROM resident_card WHERE card_id=?::uuid", oldCard.cardId().toString()), "thẻ cũ không bị đụng tới");
    }

    @Test
    void nonBlankChipRefusedAndWrongPassphraseLeavesNoTrace() {
        RecoveryRequest req = approvedRequest();
        // chip thứ nhất (đang chứa thẻ cũ ACTIVE) không phải thẻ trống
        CardRestoreService onUsed = new CardRestoreService(() -> kit.svc, new RecoveryService(store), new RecoveryKeyService(store));
        AppException e = assertThrows(AppException.class, () -> onUsed.execute(req.id(), pass(), null));
        assertEquals(ErrorCode.INVALID_STATE, e.code());
        assertEquals("ACTIVE", scalarString("SELECT status FROM resident_card WHERE card_id=?::uuid", oldCard.cardId().toString()));
        // sai mật khẩu kho khóa: không ghi gì lên thẻ trống, không tạo thẻ mới
        assertEquals(ErrorCode.RECOVERY_KEYSTORE_ERROR, assertThrows(AppException.class,
                () -> restore.execute(req.id(), "sai-mat-khau-kho-1".toCharArray(), null)).code());
        assertTrue(svc2.getCardInfo().isBlank(), "thẻ trống vẫn trống");
        assertEquals(1, count("SELECT count(*) FROM resident_card WHERE resident_id=?", resident));
        assertEquals("APPROVED", scalarString("SELECT status FROM recovery_request WHERE request_id=?::uuid", req.id().toString()));
        // thử lại với mật khẩu đúng thành công
        assertNotNull(restore.execute(req.id(), pass(), null).newCardId());
    }

    @Test
    void permissionRecoveryExecuteRequired() {
        RecoveryRequest req = approvedRequest();
        PgTestSupport.loginAs("manager", "Demo@123");
        assertEquals(ErrorCode.PERMISSION_DENIED, assertThrows(AppException.class, () -> restore.execute(req.id(), pass(), null)).code());
    }
}
