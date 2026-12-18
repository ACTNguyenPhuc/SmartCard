package com.smartresident.carddata;

import com.smartresident.card.Apdu;
import com.smartresident.card.CardManager;
import com.smartresident.card.CardResidentData;
import com.smartresident.card.CardService;
import com.smartresident.card.SimulatedCardTransport;
import com.smartresident.cards.model.IssueResult;
import com.smartresident.cards.service.CardIssueService;
import com.smartresident.cards.service.IssueSession;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.resident.model.ResidentLookup;
import com.smartresident.resident.service.ResidentService;
import com.smartresident.testsupport.CardFixtures;
import com.smartresident.testsupport.IssueTestKit;
import com.smartresident.testsupport.PgTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Thông tin cư dân trên thẻ: lấy từ PostgreSQL, mã hóa AES-256-GCM theo khối 192 B trong chip, chỉ đọc ra được khi có PIN (đã đổi PIN mặc định). */
@ExtendWith({PgTestSupport.class, PgTestSupport.ResetEach.class})
class ResidentInfoCardTest {

    private final IssueTestKit kit = new IssueTestKit();
    private final SimulatedCardTransport sim = kit.sim;
    private final CardService svc = kit.svc;
    private final CardIssueService issue = kit.issue;
    private final CardResidentDataService data = new CardResidentDataService(() -> svc);
    private final char[] pin = "482916".toCharArray();
    private UUID owner, other;

    @BeforeEach
    void setUp() {
        IssueTestKit.installRecoveryKey();
        PgTestSupport.loginAs("manager", "Demo@123");
        sim.insertBlankCard();
        List<ResidentLookup> el = new ResidentService().eligibleForCard();
        owner = el.get(0).id();
        other = el.get(1).id();
    }

    private void issueCard(UUID resident) {
        kit.pin = pin;
         kit.issueAndChangePin(resident);
    }

    private static AppException fails(Runnable r, ErrorCode code) {
        AppException e = assertThrows(AppException.class, r::run);
        assertEquals(code, e.code(), e.getMessage());
        return e;
    }

    private static boolean contains(byte[] hay, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= hay.length; i++) {
            for (int j = 0; j < needle.length; j++) if (hay[i + j] != needle[j]) continue outer;
            return true;
        }
        return false;
    }

    @Test
    void encodeDecodeRoundTripAndLimits() {
        CardResidentData d = new CardResidentData("CD-0001", "Nguyễn Văn An", "1990-05-17", "001090012345", "0901234567",
                "an@example.com", "CHU_HO", "A-1203");
        CardResidentData back = CardResidentData.decode(d.encode());
        assertEquals(d, back);
        assertEquals("Nguyễn Văn An", back.fullName());
        assertEquals(8, d.rows().length);

        CardResidentData minimal = CardResidentData.decode(new CardResidentData("CD-2", "B", null, null, null, null, null, null).encode());
        assertNull(minimal.phone());
        assertEquals("—", new CardResidentData("CD-2", "B", null, null, null, null, null, null).rows()[4][1]);

        fails(() -> new CardResidentData("CD-1", "x".repeat(121), null, null, null, null, null, null).encode(), ErrorCode.VALIDATION_ERROR);
        fails(() -> new CardResidentData(null, "A", null, null, null, null, null, null).encode(), ErrorCode.VALIDATION_ERROR);
        fails(() -> CardResidentData.decode(new byte[] {1, 2, 3}), ErrorCode.CARD_ERROR);
    }

    @Test
    void syncWritesEncryptedInfoThatOnlyThePinOpens() {
        issueCard(owner);
        assertTrue(data.status().present(), "luồng cấp thẻ đã ghi thông tin cư dân (bước 9)");
        CardFixtures.exec("UPDATE resident SET phone = '0911222333' WHERE resident_id = ?", owner);
        CardResidentData db = data.load(owner);

        CardResidentDataService.SyncResult r = data.syncToCard(owner, pin.clone());
        assertTrue(r.written());
        assertTrue(r.backupSaved(), "đồng bộ xong phải làm mới bản sao bản mã ở backend");
        assertTrue(r.warnings().isEmpty());
        assertTrue(data.status().present());
        assertEquals(db.encode().length, data.status().length());

        // dữ liệu thô trên thẻ là bản mã: không chứa họ tên / mã cư dân dạng rõ
        byte[] cipher = data.readCiphertext();
        assertEquals(r.cipherBytes(), cipher.length);
        assertFalse(contains(cipher, db.fullName().getBytes(StandardCharsets.UTF_8)));
        assertFalse(contains(cipher, db.code().getBytes(StandardCharsets.UTF_8)));

        // không có PIN thì chip từ chối trả bản rõ
        svc.resetSessionQuietly();
        assertThrows(AppException.class, svc::readInfo);

        // có PIN thì giải mã ra đúng thông tin trong CSDL
        assertEquals(db, data.readFromCard(pin.clone()));

        // sai PIN: không đọc được
        svc.resetSessionQuietly();
        fails(() -> data.readFromCard("000000".toCharArray()), ErrorCode.PIN_INVALID);
        assertThrows(AppException.class, svc::readInfo);
    }

    @Test
    void infoWrittenWithDefaultPinIsOnlyReadableAfterPinChange() {
        IssueSession s = kit.runUntilActivate(owner);          // luồng cấp thẻ đã ghi thông tin bằng PIN mặc định
        char[] defaultPin = kit.pinInitial.clone();
        CardResidentData db = data.load(owner);
        assertTrue(data.status().present());
        svc.resetSessionQuietly();
        // chưa kích hoạt trong DB: quy tắc "PIN luôn đi kèm xác thực RSA" từ chối ngay, PIN không được gửi lên thẻ
        fails(() -> data.readFromCard(defaultPin.clone()), ErrorCode.INVALID_STATE);
        svc.resetSessionQuietly();
        IssueResult res = s.activate();
        // đã ACTIVE nhưng chưa đổi PIN mặc định: RSA qua, PIN đúng, thẻ vẫn chặn đọc
        fails(() -> data.readFromCard(defaultPin.clone()), ErrorCode.PIN_CHANGE_REQUIRED);
        svc.resetSessionQuietly();
        kit.changePinOnChip(res.cardId(), pin);
        assertEquals(db, data.readFromCard(pin.clone()));
    }

    @Test
    void ciphertextIsRandomizedAndSameContentIsNotRewritten() {
        issueCard(owner);
        assertFalse(data.syncToCard(owner, pin.clone()).written(), "đã ghi lúc cấp thẻ, nội dung chưa đổi");
        byte[] first = data.readCiphertext();
        svc.resetSessionQuietly();
        assertFalse(data.syncToCard(owner, pin.clone()).written(), "nội dung không đổi thì không ghi lại EEPROM");
        assertArrayEquals(first, data.readCiphertext());

        // đổi hồ sơ trong CSDL -> ghi lại, bản mã đổi (prefix IV ngẫu nhiên) và đọc ra nội dung mới
        CardFixtures.exec("UPDATE resident SET phone = '0987654321' WHERE resident_id = ?", owner);
        svc.resetSessionQuietly();
        assertTrue(data.syncToCard(owner, pin.clone()).written());
        assertFalse(Arrays.equals(first, data.readCiphertext()));
        assertEquals("0987654321", data.readFromCard(pin.clone()).phone());
    }

    @Test
    void dataSurvivesPinChangeAndBlockedPinIsRefused() {
        issueCard(owner);
        data.syncToCard(owner, pin.clone());
        CardResidentData expected = data.load(owner);

        // đổi PIN: khóa dữ liệu được bọc lại, không mất dữ liệu
        svc.resetSessionQuietly();
        svc.verifyPin(pin.clone());
        svc.changePin("739204".toCharArray());
        svc.resetSessionQuietly();
        assertEquals(expected, data.readFromCard("739204".toCharArray()));

        // 3 lần sai thì PIN bị khóa (mở bằng PUK giữ nguyên dữ liệu: đã kiểm trong applet/tools/sim-test)
        svc.resetSessionQuietly();
        for (int i = 0; i < 3; i++) {
            try { svc.verifyPin("000000".toCharArray()); } catch (AppException ignored) { /* đếm ngược */ }
        }
        fails(() -> svc.verifyPin("739204".toCharArray()), ErrorCode.PIN_BLOCKED);
    }

    @Test
    void onlyTheOwnersCardAcceptsTheirInfo() {
        issueCard(owner);
        fails(() -> data.syncToCard(other, pin.clone()), ErrorCode.CARD_MISMATCH);
        fails(() -> data.checkCard(other), ErrorCode.CARD_MISMATCH);
        assertTrue(data.status().present());   // chỉ có thông tin của chủ thẻ (ghi lúc cấp), không có của cư dân khác
        assertEquals(owner, data.checkCard(owner) == null ? null : owner);
    }

    @Test
    void deletingInfoClearsIt() {
        issueCard(owner);
        data.syncToCard(owner, pin.clone());
        svc.deleteInfo();
        assertFalse(data.status().present());
        assertThrows(AppException.class, data::readCiphertext);
        assertTrue(Apdu.INFO_MAX >= data.load(owner).encode().length);
    }
}
