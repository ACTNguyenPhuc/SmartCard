package com.smartresident.cards.service;

import com.smartresident.audit.Audit;
import com.smartresident.card.Apdu;
import com.smartresident.card.CardInfo;
import com.smartresident.card.CardManager;
import com.smartresident.card.CardService;
import com.smartresident.card.Escrow;
import com.smartresident.card.KeyInfo;
import com.smartresident.card.ObjectBackup;
import com.smartresident.cards.model.BlockReason;
import com.smartresident.cards.model.CardRecord;
import com.smartresident.cards.model.InitialSecrets;
import com.smartresident.cards.model.IssueProgress;
import com.smartresident.cards.model.RestoreResult;
import com.smartresident.cards.repo.CardRepository;
import com.smartresident.crypto.CanonicalPayload;
import com.smartresident.crypto.Operation;
import com.smartresident.crypto.PublicKeys;
import com.smartresident.crypto.SignatureVerifier;
import com.smartresident.db.Db;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.recovery.EscrowService;
import com.smartresident.recovery.MasterKeyHandle;
import com.smartresident.recovery.RecoveryKeyService;
import com.smartresident.recovery.RecoveryRequest;
import com.smartresident.recovery.RecoveryRequestService;
import com.smartresident.recovery.RecoveryService;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.security.Session;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Khôi phục THẺ MẤT sang thẻ mới (quyền RECOVERY_EXECUTE, thường là ADMIN) từ một yêu cầu đã được phê duyệt (docs/KEY_MANAGEMENT.md §5,
 * docs/APDU_SPEC.md §4 "Mất thẻ"). Giữ nguyên MK/DEK nên dữ liệu mã hóa cũ vẫn giải được; khóa RSA xác thực của thẻ mới là khóa MỚI.
 *
 * <pre>
 *  CHECK_CHIP     thẻ trong đầu đọc phải BLANK; có khóa Recovery ACTIVE; cấu hình kdfIter đạt ngưỡng
 *  OPEN_MK        RecoveryService.openMasterKey (yêu cầu APPROVED, chưa hết hạn, khóa Recovery trong kho + mật khẩu) - MK chỉ nằm trong handle
 *  BEGIN_RESTORE  RESTORE_BEGIN + GET_TRANSPORT_KEY; mkT = OAEP(TransportPub, MK) (handle.encryptFor) - MK không rời handle
 *  PERSONALIZE    PERSONALIZE_RESTORE(card_id, key_id MỚI, kdfIter, PIN mặc định, PUK mới 12 số, RecoveryPub, mkT, W_DEK cũ); handle đóng (MK bị xóa)
 *  READ_KEY       GET_PUBLIC_KEY/GET_KEY_INFO/EXPORT_ESCROW của thẻ mới; đối chiếu fingerprint
 *  VERIFY_KEY     VERIFY_PIN(PIN mặc định: thẻ giải mã khóa RSA mới) + SET_CARD_STATE ACTIVE (PUK) + SIGN_CHALLENGE (CARD_AUTH) kiểm RSASSA-PSS bằng public key mới
 *  RESTORE_DATA   (cùng phiên PIN mặc định, chỉ-ghi) OBJ_RAW_BEGIN/WRITE/COMMIT các bản mã sao lưu của thẻ CŨ; kiểm len/tag trên thẻ
 *  FINALIZE       MỘT transaction DB: thu hồi thẻ cũ (LOST), tạo thẻ mới ACTIVE + khóa mới + ký quỹ mới + sao chép bản sao lưu bản mã,
 *                 đóng yêu cầu (EXECUTED, ký quỹ cũ CONSUMED), audit CARD_RESTORED
 * </pre>
 *
 * <h3>Tất cả hoặc không gì</h3>
 * DB chỉ được ghi ở bước cuối trong MỘT transaction, nên lỗi ở bất kỳ bước nào trước đó để thẻ cũ/yêu cầu nguyên vẹn (yêu cầu vẫn APPROVED,
 * thực hiện lại được với thẻ trống khác). Nếu chip đã được cá thể hóa (sau PERSONALIZE) mà quy trình lỗi, chip bị đặt BLOCKED bằng PUK vừa sinh
 * (không để thẻ ACTIVE mà DB không biết). Lỗi trước PERSONALIZE_RESTORE để chip còn BLANK. MK bị xóa khỏi RAM ngay sau PERSONALIZE_RESTORE
 * (và khi lỗi) nhờ try-with-resources. PIN mặc định/PUK/MK/mật khẩu kho khóa không bao giờ vào audit hoặc log.
 *
 * <p>Thẻ trong DB mới KHÔNG có {@code pin_changed_at}: cư dân phải đổi PIN mặc định ở lần đăng nhập đầu. Tài khoản RESIDENT của cư dân giữ nguyên.
 */
public class CardRestoreService {

    public static final String STEP_CHECK_CHIP = "CHECK_CHIP", STEP_OPEN_MK = "OPEN_MK", STEP_BEGIN_RESTORE = "BEGIN_RESTORE",
            STEP_PERSONALIZE = "PERSONALIZE", STEP_READ_KEY = "READ_KEY", STEP_VERIFY_KEY = "VERIFY_KEY",
            STEP_RESTORE_DATA = "RESTORE_DATA", STEP_FINALIZE = "FINALIZE", STEP_DONE = "DONE";

    private static final SecureRandom RNG = new SecureRandom();

    private final CardRepository repo = new CardRepository();
    private final Supplier<CardService> cards;
    private final Consumer<CardManager.ServerSideState> serverState;
    private final RecoveryService recovery;
    private final RecoveryKeyService recoveryKeys;
    private final RecoveryRequestService requests = new RecoveryRequestService();
    private final EscrowService escrow = new EscrowService();
    private final CardLifecycleService lifecycle;

    /** Dùng CardManager.get() (reader đang chọn) và kho khóa Recovery đã cấu hình. */
    public CardRestoreService() {
        this(() -> CardManager.get().service(), s -> CardManager.get().setServerSideState(s), new RecoveryService(), new RecoveryKeyService());
    }

    /** Cho test: CardService cố định, kho khóa Recovery chỉ định. */
    public CardRestoreService(Supplier<CardService> cards, RecoveryService recovery, RecoveryKeyService recoveryKeys) {
        this(cards, s -> { }, recovery, recoveryKeys);
    }

    public CardRestoreService(Supplier<CardService> cards, Consumer<CardManager.ServerSideState> serverState,
                              RecoveryService recovery, RecoveryKeyService recoveryKeys) {
        this.cards = cards;
        this.serverState = serverState;
        this.recovery = recovery;
        this.recoveryKeys = recoveryKeys;
        this.lifecycle = new CardLifecycleService(cards, serverState);
    }

    /**
     * Thực hiện khôi phục. Chặn (APDU/DB/RSA): gọi từ thread nền. {@code keystorePassphrase} bị xóa khi trả về.
     *
     * @param progress nhận (mã bước, thông điệp tiếng Việt) theo thứ tự các bước trên; null = bỏ qua
     * @throws AppException PERMISSION_DENIED (không có RECOVERY_EXECUTE), INVALID_STATE (thẻ không BLANK / yêu cầu chưa APPROVED / thiếu khóa
     *                      Recovery hoặc ký quỹ), RECOVERY_EXPIRED, RECOVERY_KEYSTORE_ERROR (sai mật khẩu kho), CARD_NOT_PRESENT, lỗi thẻ/DB
     */
    public RestoreResult execute(UUID requestId, char[] keystorePassphrase, IssueProgress progress) {
        IssueProgress p = progress == null ? IssueProgress.NONE : progress;
        char[] pin = null, pukChars = null;
        byte[] puk = null;
        boolean chipPersonalized = false;
        String stage = STEP_CHECK_CHIP;
        RecoveryRequest req = null;
        try {
            Session s = Guard.require(Permission.RECOVERY_EXECUTE);
            if (requestId == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Thiếu yêu cầu khôi phục.");
            req = requests.get(requestId);

            // ---- 1) thẻ trống + điều kiện khóa/cấu hình (chưa đụng tới MK)
            p.step(STEP_CHECK_CHIP, "Kiểm tra thẻ mới trong đầu đọc (phải là thẻ trống)…");
            CardService svc = cards.get();
            svc.selectApplet();
            CardInfo before = svc.getCardInfo();
            if (!before.isBlank()) {
                throw new AppException(ErrorCode.INVALID_STATE, "Thẻ trong đầu đọc không phải thẻ trống (trạng thái " + before.stateName()
                        + "). Khôi phục chỉ ghi lên thẻ mới trống; hãy đặt thẻ trống vào đầu đọc.");
            }
            RecoveryKeyService.ActiveKey rk = recoveryKeys.activeKey();     // thẻ mới cũng ký quỹ dưới khóa Recovery ACTIVE
            int kdfIter = IssueSession.resolveKdfIterations();

            final UUID newCardId = UUID.randomUUID();
            final UUID newKeyId = UUID.randomUUID();
            pin = PinPolicy.defaultPin();
            pukChars = PinPolicy.randomPuk();
            puk = PinPolicy.pukBytes(pukChars);

            // ---- 2) mở MK (chỉ trong handle), chuyển MK sang thẻ mới bằng khóa vận chuyển của thẻ mới
            stage = STEP_OPEN_MK;
            p.step(STEP_OPEN_MK, "Mở Master Key bằng khóa Recovery (kho khóa riêng, mật khẩu do quản trị viên nhập)…");
            try (MasterKeyHandle h = recovery.openMasterKey(requestId, keystorePassphrase)) {
                stage = STEP_BEGIN_RESTORE;
                p.step(STEP_BEGIN_RESTORE, "Thẻ mới sinh khóa vận chuyển; mã hóa Master Key cho thẻ mới…");
                byte[] transport = svc.beginRestore();
                byte[] mkT = h.encryptFor(transport);
                stage = STEP_PERSONALIZE;
                p.step(STEP_PERSONALIZE, "Cá thể hóa thẻ mới: khóa RSA xác thực MỚI, PIN mặc định, PUK mới, giữ nguyên khóa dữ liệu…");
                svc.personalizeRestore(newCardId, newKeyId, kdfIter, pin, puk, rk.publicKeyRaw(), mkT, h.wDek());
                chipPersonalized = true;
            }   // đóng handle: MK bị xóa khỏi RAM

            // ---- 3) đọc khóa mới + ký quỹ mới, kích hoạt chip, chứng minh sở hữu khóa
            stage = STEP_READ_KEY;
            p.step(STEP_READ_KEY, "Đọc khóa công khai mới và bản mã khóa của thẻ mới…");
            byte[] raw = svc.getPublicKey();
            KeyInfo ki = svc.getKeyInfo();
            Escrow esc = svc.exportEscrow();
            CardInfo info = svc.getCardInfo();
            byte[] fp = PublicKeys.fingerprint(raw);
            if (!newCardId.equals(info.cardId()) || !newKeyId.equals(ki.keyId()) || ki.algorithm() != Apdu.ALG_RSA2048_PSS_SHA256
                    || !MessageDigest.isEqual(fp, ki.fingerprint())) {
                throw new AppException(ErrorCode.CARD_ERROR, "Thẻ mới báo card_id/key_id/fingerprint không khớp với dự kiến sau khi khôi phục.");
            }
            if (!info.escrowPresent() || !info.pinMustChange()) {
                throw new AppException(ErrorCode.CARD_ERROR, "Thẻ mới không ở trạng thái mong đợi (cần PIN_MUST_CHANGE và ESCROW_PRESENT).");
            }
            final String appletVersion = "v" + info.appletVersion();
            final byte[] spki = PublicKeys.rawToSpki(raw);

            stage = STEP_VERIFY_KEY;
            p.step(STEP_VERIFY_KEY, "Nhập PIN mặc định (mở khóa riêng RSA trên thẻ), kích hoạt chip và xác minh khóa riêng bằng challenge RSA-PSS…");
            svc.verifyPin(pin.clone());   // PIN trước: thẻ giải mã khóa riêng RSA (W_AUTH); CARD_AUTH vẫn dùng được khi PIN_MUST_CHANGE
            svc.setCardState(Apdu.STATE_ACTIVE, puk);
            byte[] nonce = new byte[32];
            RNG.nextBytes(nonce);
            byte[] payload = new CanonicalPayload().operation(Operation.CARD_AUTH).cardId(newCardId).keyId(newKeyId)
                    .challengeId(UUID.randomUUID()).nonce(nonce).timestampMillis(System.currentTimeMillis()).build();
            byte[] sig = svc.signChallenge(payload);
            if (!SignatureVerifier.verify(spki, payload, sig)) {
                throw new AppException(ErrorCode.SIGNATURE_INVALID, "Chữ ký của thẻ mới không khớp khóa công khai vừa đọc từ thẻ.");
            }

            // ---- 4) ghi lại bản mã dữ liệu của thẻ cũ lên thẻ mới (cùng DEK nên thẻ chấp nhận)
            stage = STEP_RESTORE_DATA;
            p.step(STEP_RESTORE_DATA, "Ghi lại thông tin và ảnh (bản mã) của thẻ cũ lên thẻ mới…");
            List<String> warnings = new ArrayList<>();
            List<ObjectBackup> restored = restoreData(svc, req.cardId(), warnings);

            // ---- 5) DB: một transaction
            stage = STEP_FINALIZE;
            p.step(STEP_FINALIZE, "Ghi hệ thống: thu hồi thẻ cũ, kích hoạt thẻ mới, đóng yêu cầu khôi phục…");
            final RecoveryRequest r = req;
            final byte[] fpHex = fp;
            String number = Db.tx(c -> {
                CardRecord old = repo.find(c, r.cardId(), true);
                if (old != null && old.live()) {
                    lifecycle.changeStateInTx(c, r.cardId(), BlockReason.LOST, "Thay bằng thẻ mới (khôi phục " + r.code() + ")", true);
                }
                String n = repo.insertPreparing(c, newCardId, r.residentId(), s.userId());
                repo.addHistory(c, newCardId, null, "PREPARING", "Tạo hồ sơ thẻ khôi phục từ " + r.cardNumber(), s.userId());
                String label = repo.insertKey(c, newKeyId, newCardId, spki, PublicKeys.hex(fpHex).toLowerCase(), "REGISTERED");
                escrow.saveEscrow(c, newCardId, rk.keyId(), esc.wRecovery(), esc.wDek());
                repo.markPending(c, newCardId, appletVersion);
                repo.addHistory(c, newCardId, "PREPARING", "PENDING", "Đăng ký public key mới và ký quỹ khóa", s.userId());
                repo.markActive(c, newCardId, s.userId());
                repo.setKeyStatus(c, newKeyId, "ACTIVE");
                repo.addHistory(c, newCardId, "PENDING", "ACTIVE", "Kích hoạt thẻ (khôi phục " + r.code() + ")", s.userId());
                for (ObjectBackup b : restored) escrow.saveBackup(c, newCardId, b.type(), b.len(), b.tag8(), b.raw());
                recovery.markExecuted(c, requestId, newCardId);
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("request", r.code());
                d.put("oldCard", r.cardNumber());
                d.put("resident", r.residentCode());
                d.put("keyLabel", label);
                d.put("kdfIter", kdfIter);
                d.put("objectsRestored", restored.size());
                d.put("dekContinuity", true);
                Audit.logCritical(c, "CARD_RESTORED", "CARD", n, Audit.SUCCESS, d);
                return n;
            });
            try {
                serverState.accept(CardManager.ServerSideState.NONE);
            } catch (RuntimeException ignored) {
                // chỉ là thông báo cho CardManager
            }
            p.step(STEP_DONE, "Hoàn tất: thẻ " + number + " đã sẵn sàng; cư dân phải đổi PIN mặc định ở lần đăng nhập đầu.");
            return new RestoreResult(newCardId, number, new InitialSecrets(pin.clone(), pukChars.clone()), warnings);
        } catch (RuntimeException e) {
            if (chipPersonalized) blockChipQuietly(puk, req);
            audit(req, stage, e);
            throw e;
        } finally {
            wipe(keystorePassphrase);
            wipe(pin);
            wipe(pukChars);
            if (puk != null) Arrays.fill(puk, (byte) 0);
        }
    }

    /** Ghi các bản mã sao lưu của thẻ cũ lên thẻ mới (phiên PIN mặc định đang mở) và đối chiếu len/tag8; trả bản mã đúng như thẻ mới đang lưu. */
    private List<ObjectBackup> restoreData(CardService svc, UUID oldCardId, List<String> warnings) {
        List<EscrowService.DataBackup> backups = escrow.loadBackups(oldCardId);
        List<ObjectBackup> out = new ArrayList<>();
        if (backups.isEmpty()) {
            warnings.add("Thẻ cũ không có bản sao lưu dữ liệu ở hệ thống: thẻ mới chưa có thông tin/ảnh. Hãy ghi lại ở hồ sơ cư dân sau khi cư dân đổi PIN.");
            svc.resetSessionQuietly();
            return out;
        }
        // phiên PIN mặc định đã mở ở bước VERIFY_KEY (chip cho GHI khi còn PIN_MUST_CHANGE): không nhập PIN lần hai
        try {
            for (EscrowService.DataBackup b : backups) {
                ObjectBackup ob;
                try {
                    ob = new ObjectBackup(b.type(), b.len(), b.tag8(), b.raw());
                } catch (IllegalArgumentException e) {
                    throw new AppException(ErrorCode.CARD_ERROR, "Bản sao lưu dữ liệu (loại " + b.type() + ") của thẻ cũ bị hỏng, không ghi lên thẻ mới được.", e);
                }
                svc.writeObjectRaw(ob);   // thẻ giải mã toàn bộ khối bằng DEK hiện có và kiểm tag GCM trước khi nhận
                ObjectBackup now = svc.readObjectRaw(b.type());
                if (now.len() != ob.len() || !Arrays.equals(now.tag8(), ob.tag8())) {
                    throw new AppException(ErrorCode.CARD_ERROR, "Dữ liệu (loại " + b.type() + ") trên thẻ mới không khớp bản sao lưu sau khi ghi.");
                }
                out.add(now);
            }
        } finally {
            svc.resetSessionQuietly();
        }
        return out;
    }

    /** Chip đã cá thể hóa mà quy trình lỗi: khóa chip bằng PUK vừa sinh để không có thẻ ACTIVE mà DB không biết. */
    private void blockChipQuietly(byte[] puk, RecoveryRequest req) {
        if (puk == null) return;
        try {
            CardService svc = cards.get();
            CardInfo info = svc.getCardInfo();
            if (!info.isBlank() && info.state() != Apdu.STATE_BLOCKED) svc.setCardState(Apdu.STATE_BLOCKED, puk);
        } catch (RuntimeException ignored) {
            // thẻ đã rút/lỗi: DB chưa ghi gì nên thẻ này không dùng được online
        }
    }

    private static void audit(RecoveryRequest req, String stage, RuntimeException e) {
        try {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("stage", stage);
            d.put("errorCode", e instanceof AppException a ? a.code().name() : "INTERNAL_ERROR");
            if (req != null) d.put("oldCard", req.cardNumber());
            Audit.log("CARD_RESTORE_FAILED", "RECOVERY_REQUEST", req == null ? null : req.code(), Audit.FAILURE, d);
        } catch (RuntimeException ignored) {
            // audit best-effort khi đang xử lý lỗi
        }
    }

    private static void wipe(char[] c) { if (c != null) Arrays.fill(c, '\0'); }
}
