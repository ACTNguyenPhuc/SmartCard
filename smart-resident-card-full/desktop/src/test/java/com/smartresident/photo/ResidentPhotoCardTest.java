package com.smartresident.photo;

import com.smartresident.card.Apdu;
import com.smartresident.card.CardManager;
import com.smartresident.card.CardService;
import com.smartresident.card.PhotoCardInfo;
import com.smartresident.card.SimulatedCardTransport;
import com.smartresident.cards.model.IssueResult;
import com.smartresident.cards.service.CardIssueService;
import com.smartresident.cards.service.IssueSession;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.resident.model.ResidentLookup;
import com.smartresident.resident.service.ResidentService;
import com.smartresident.testsupport.IssueTestKit;
import com.smartresident.testsupport.PgTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static com.smartresident.testsupport.CardFixtures.count;
import static org.junit.jupiter.api.Assertions.*;

/** Ảnh cư dân: lưu PostgreSQL + đồng bộ lên thẻ ảo (nhiều APDU khối 192 B, AES-256-GCM, kiểm tra bộ nhớ, PIN, đúng chủ thẻ). */
@ExtendWith({PgTestSupport.class, PgTestSupport.ResetEach.class})
class ResidentPhotoCardTest {

    private final IssueTestKit kit = new IssueTestKit();
    private final SimulatedCardTransport sim = kit.sim;
    private final CardService svc = kit.svc;
    private final CardIssueService issue = kit.issue;
    private final ResidentPhotoService photos = new ResidentPhotoService();
    private final CardPhotoService cardPhotos = new CardPhotoService(() -> svc);
    private final char[] pin = "482916".toCharArray();
    private UUID owner, other;
    private byte[] fileA, fileB;

    @BeforeEach
    void setUp() {
        IssueTestKit.installRecoveryKey();
        PgTestSupport.loginAs("manager", "Demo@123");
        sim.insertBlankCard();
        List<ResidentLookup> el = new ResidentService().eligibleForCard();
        owner = el.get(0).id();
        other = el.get(1).id();
        fileA = PhotoCodecTest.encode(PhotoCodecTest.sample(480, 360), "png");
        BufferedImage b = PhotoCodecTest.sample(300, 400);
        Graphics2D g = b.createGraphics();
        g.setColor(Color.BLACK);
        g.fillRect(0, 0, 300, 120);
        g.dispose();
        fileB = PhotoCodecTest.encode(b, "jpg");
    }

    private IssueResult issueCard(UUID resident) {
        kit.pin = pin;
        return kit.issueAndChangePin(resident);
    }

    static AppException fails(Runnable r, ErrorCode code) {
        AppException e = assertThrows(AppException.class, r::run);
        assertEquals(code, e.code(), e.getMessage());
        return e;
    }

    @Test
    void saveReplaceRemoveInDatabase() {
        assertNull(photos.get(owner));
        ResidentPhoto.Meta m = photos.save(owner, fileA);
        assertEquals(480, m.width());
        ResidentPhoto p = photos.get(owner);
        assertArrayEquals(fileA, p.fullData());                 // ảnh đầy đủ lưu nguyên vẹn
        assertTrue(p.cardData().length <= PhotoCodec.CARD_MAX_BYTES);
        assertEquals(1, count("SELECT count(*) FROM resident_photo WHERE resident_id=?::uuid", owner.toString()));
        // thay ảnh: vẫn 1 hàng, nội dung mới
        photos.save(owner, fileB);
        assertEquals(1, count("SELECT count(*) FROM resident_photo WHERE resident_id=?::uuid", owner.toString()));
        assertEquals(300, photos.meta(owner).width());
        assertEquals(2, count("SELECT count(*) FROM audit_log WHERE action='RESIDENT_PHOTO_SET'"));
        assertTrue(photos.remove(owner));
        assertFalse(photos.remove(owner));
        assertNull(photos.meta(owner));
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='RESIDENT_PHOTO_REMOVE'"));
        // cư dân không tồn tại / tệp hỏng
        fails(() -> photos.save(UUID.randomUUID(), fileA), ErrorCode.NOT_FOUND);
        fails(() -> photos.save(owner, "rac".getBytes()), ErrorCode.VALIDATION_ERROR);
    }

    @Test
    void permissionRequiredToWrite() {
        PgTestSupport.loginAs("reception", "Demo@123");
        fails(() -> photos.save(owner, fileA), ErrorCode.PERMISSION_DENIED);
        fails(() -> photos.remove(owner), ErrorCode.PERMISSION_DENIED);
        fails(() -> photos.get(owner), ErrorCode.PERMISSION_DENIED);
    }

    @Test
    void syncToCardWritesChunksAndMarksSynced() {
        IssueResult card = issueCard(owner);
        fails(() -> cardPhotos.syncToCard(owner, pin.clone()), ErrorCode.NOT_FOUND);   // chưa có ảnh
        photos.save(owner, fileA);
        assertFalse(photos.meta(owner).syncedToCard());

        // PIN sai -> không ghi gì
        fails(() -> cardPhotos.syncToCard(owner, "000000".toCharArray()), ErrorCode.PIN_INVALID);
        assertFalse(svc.getPhotoInfo().hasPhoto());

        CardPhotoService.SyncResult r = cardPhotos.syncToCard(owner, pin.clone());
        assertTrue(r.written());
        assertEquals(card.cardNumber(), r.cardNumber());
        assertEquals((r.photoBytes() + Apdu.PHOTO_CHUNK - 1) / Apdu.PHOTO_CHUNK, r.chunks());
        byte[] expected = photos.get(owner).cardData();
        assertArrayEquals(expected, cardPhotos.readCardPhoto());       // đọc lại từ thẻ khớp từng byte
        assertTrue(photos.meta(owner).syncedToCard());
        assertEquals(1, count("SELECT count(*) FROM audit_log WHERE action='CARD_PHOTO_WRITE'"));

        // cùng ảnh: không ghi lại
        CardPhotoService.SyncResult again = cardPhotos.syncToCard(owner, pin.clone());
        assertFalse(again.written());
        assertEquals(0, again.chunks());

        // đổi ảnh: dấu đồng bộ bị xóa, ghi lại thay thế ảnh cũ
        photos.save(owner, fileB);
        assertFalse(photos.meta(owner).syncedToCard());
        assertTrue(cardPhotos.syncToCard(owner, pin.clone()).written());
        assertArrayEquals(photos.get(owner).cardData(), cardPhotos.readCardPhoto());

        // xóa ảnh trên thẻ
        cardPhotos.clearCardPhoto(owner, pin.clone());
        assertFalse(cardPhotos.inspectCard().hasPhoto());
        assertFalse(photos.meta(owner).syncedToCard());
    }

    @Test
    void notEnoughPersistentMemoryIsReportedBeforeWriting() {
        issueCard(owner);
        photos.save(owner, fileA);
        int len = photos.get(owner).cardData().length;
        int need = Apdu.objectStorageSize(len) + Apdu.PHOTO_RESERVE;   // prefix 8 + (bản mã + tag 16) theo khối 192 + dự phòng
        sim.setPersistentMemory(need - 1);           // thiếu đúng 1 byte
        PhotoCardInfo info = cardPhotos.inspectCard();
        assertFalse(info.canStore(len));
        assertEquals(1, info.shortfall(len));
        AppException e = fails(() -> cardPhotos.syncToCard(owner, pin.clone()), ErrorCode.CARD_ERROR);
        assertTrue(e.getMessage().contains("bộ nhớ"), e.getMessage());
        assertFalse(svc.getPhotoInfo().hasPhoto());                      // chưa ghi gì
        assertFalse(photos.meta(owner).syncedToCard());
        sim.setPersistentMemory(need);                                     // vừa đủ
        assertTrue(cardPhotos.syncToCard(owner, pin.clone()).written());
    }

    @Test
    void photoWrittenWithDefaultPinIsOnlyReadableAfterPinChange() {
        photos.save(owner, fileA);                               // ảnh có sẵn trong DB -> luồng cấp thẻ ghi lên thẻ ở bước 9
        IssueSession s = kit.runUntilActivate(owner);
        assertTrue(svc.getPhotoInfo().hasPhoto());
        svc.resetSessionQuietly();
        svc.verifyPin(kit.pinInitial.clone());
        fails(cardPhotos::readCardPhoto, ErrorCode.PIN_CHANGE_REQUIRED);   // chưa đọc được cho tới khi cư dân đổi PIN
        IssueResult res = s.activate();
        kit.changePinOnChip(res.cardId(), pin);
        svc.verifyPin(pin.clone());
        assertArrayEquals(photos.get(owner).cardData(), cardPhotos.readCardPhoto());
        assertEquals(1, count("SELECT count(*) FROM card_data_backup WHERE card_id=?::uuid AND obj_type=2", res.cardId().toString()));
    }

    @Test
    void wrongResidentsCardIsRejected() {
        issueCard(owner);
        photos.save(other, fileA);
        fails(() -> cardPhotos.syncToCard(other, pin.clone()), ErrorCode.CARD_MISMATCH);
        fails(() -> cardPhotos.checkCard(other), ErrorCode.CARD_MISMATCH);
        assertFalse(svc.getPhotoInfo().hasPhoto());
        assertEquals(0, count("SELECT count(*) FROM audit_log WHERE action='CARD_PHOTO_WRITE'"));
    }
}
