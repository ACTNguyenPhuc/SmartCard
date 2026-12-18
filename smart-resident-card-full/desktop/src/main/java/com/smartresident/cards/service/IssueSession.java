package com.smartresident.cards.service;

import com.smartresident.admin.ConfigService;
import com.smartresident.audit.Audit;
import com.smartresident.card.Apdu;
import com.smartresident.card.CardApduException;
import com.smartresident.card.CardInfo;
import com.smartresident.card.CardManager;
import com.smartresident.card.CardService;
import com.smartresident.card.Escrow;
import com.smartresident.card.KeyInfo;
import com.smartresident.cardauth.CardAuthService;
import com.smartresident.cards.model.CardRecord;
import com.smartresident.cards.model.DataWriteResult;
import com.smartresident.cards.model.InitialSecrets;
import com.smartresident.cards.model.IssueResult;
import com.smartresident.cards.model.IssueStep;
import com.smartresident.cards.model.KeyRecord;
import com.smartresident.cards.model.LifecycleResult;
import com.smartresident.cards.model.PublicKeyInfo;
import com.smartresident.carddata.CardResidentDataService;
import com.smartresident.crypto.CanonicalPayload;
import com.smartresident.crypto.Operation;
import com.smartresident.crypto.PublicKeys;
import com.smartresident.crypto.SignatureVerifier;
import com.smartresident.db.Db;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.photo.CardPhotoService;
import com.smartresident.recovery.RecoveryKeyService;
import com.smartresident.resident.service.ResidentAccountService.AccountResult;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.security.Session;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.Savepoint;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Một phiên cấp phát thẻ v2 (wizard 10 bước, Figma "Cấp phát &amp; cá thể hóa thẻ"). Đối tượng CÓ TRẠNG THÁI: {@link #step()}
 * là bước kế tiếp phải gọi; gọi sai thứ tự -> INVALID_STATE. Bước 1 (chọn cư dân) đã hoàn tất khi {@code begin()}.
 * Mỗi lệnh chặn (APDU/DB) — gọi từ thread nền, tuần tự (các phương thức synchronized).
 *
 * <pre>
 *  2 connectCard()            kết nối reader + thẻ                                   -> tên reader
 *  3 confirmApplet()          SELECT AID + GET_CARD_INFO, phải BLANK                 -> CardInfo
 *  4 createRecord()           INSERT resident_card PREPARING (card_number do DB sinh) -> "SRC-000152"
 *  5 prepareInitialSecrets()  PIN = PIN MẶC ĐỊNH (card.default_pin, không ngẫu nhiên, nhân viên không chọn);
 *                             PUK = 12 chữ số ngẫu nhiên (SecureRandom) hoặc nhập tay 8–16 chữ số  -> InitialSecrets (KHÔNG lưu DB/log)
 *  6 generateKey()            cần khóa Recovery ACTIVE; PERSONALIZE (STAGE_WRITE khóa Recovery + kdfIter): thẻ tự sinh RSA xác thực,
 *                             MK, DEK, W_PIN/W_PUK/W_DEK/W_recovery; state INITIALIZED + PIN_MUST_CHANGE
 *  7 registerPublicKey()      GET_PUBLIC_KEY/GET_KEY_INFO/EXPORT_ESCROW, đối chiếu fingerprint; MỘT transaction: INSERT card_key REGISTERED
 *                             + card_key_escrow ACTIVE + thẻ PENDING                  -> PublicKeyInfo
 *  8 verifyKeyOwnership()     VERIFY_PIN(PIN mặc định: thẻ giải mã khóa riêng RSA) -> SET_CARD_STATE ACTIVE (PUK) -> challenge một lần ở DB
 *                             -> SIGN_CHALLENGE -> kiểm RSASSA-PSS bằng public key trong DB (phiên PIN giữ lại cho bước 9)
 *  9 writeCardData()          (VERIFY_PIN(PIN mặc định) chỉ khi phiên PIN của bước 8 đã mất; chỉ-ghi) -> thông tin cư dân + ảnh lên thẻ
 *                             -> OBJ_RAW_READ -> card_data_backup
 * 10 activate()               MỘT transaction: thẻ ACTIVE + khóa ACTIVE + issued_by + tài khoản RESIDENT + audit CARD_ISSUED
 *                             (resident_card.pin_changed_at VẪN NULL: cư dân phải đổi PIN ở lần đăng nhập đầu)    -> IssueResult
 * </pre>
 *
 * <h3>Xử lý lỗi và bất biến an toàn</h3>
 * <ul>
 *   <li>Lỗi tạm thời (không có thẻ/reader, mất kết nối DB, thẻ khác trong reader, chưa có khóa Recovery/cấu hình kdfIter sai) CHỈ ném
 *       lại, phiên ở nguyên bước để thử lại.</li>
 *   <li>Lỗi khác ở bước 6–10 là lỗi CHẾT: phiên chuyển {@link State#FAILED}, thẻ trong DB được ghi {@code PERSONALIZATION_FAILED}
 *       (kèm lý do, card_status_history, audit), khóa đã đăng ký bị REVOKED, và nếu chip đã cá thể hóa thì chip được khóa lại
 *       (BLOCKED) bằng PUK của phiên.</li>
 *   <li>{@link #cancel(String)} làm như trên theo yêu cầu nhân viên; nếu chưa tạo hồ sơ (trước bước 4) chỉ đóng phiên.</li>
 *   <li>DB chỉ được đặt ACTIVE ở bước 10, SAU khi chip đã ACTIVE và đã chứng minh sở hữu khóa. Nếu DB lỗi ở bước 10 mà chip đã ACTIVE
 *       thì chip bị đặt lại BLOCKED (PUK) — không bao giờ để chip ACTIVE khi DB không có bản ghi ACTIVE.</li>
 *   <li>PIN mặc định là hằng số CÔNG KHAI: chip chặn đọc dữ liệu và ký giao dịch (PIN_MUST_CHANGE) cho tới khi cư dân đổi PIN.
 *       PUK chỉ nằm trong bộ nhớ phiên (và bản sao trong IssueResult cho UI hiển thị một lần), không vào DB, log hay audit.</li>
 *   <li>Bước 8 KHÔNG dùng CardAuthService: dịch vụ đó chủ ý từ chối thẻ chưa ACTIVE trong DB, mà DB chỉ được ACTIVE sau bước này.
 *       Vì vậy phiên tự ghi một challenge CARD_AUTH một lần vào {@code card_challenge} (nonce 32 B từ SecureRandom, chỉ lưu SHA-256,
 *       TTL cấu hình, đánh dấu đã dùng ngay khi kiểm chữ ký) và kiểm bằng cùng SignatureVerifier.</li>
 * </ul>
 */
public final class IssueSession {

    public enum State { IN_PROGRESS, COMPLETED, FAILED, CANCELLED }

    private static final SecureRandom RNG = new SecureRandom();

    /** Số vòng PBKDF2 mặc định khi app_setting card.kdf_iterations thiếu (docs/KEY_MANAGEMENT.md §3). */
    static final int DEFAULT_KDF_ITER = 50_000;
    static final int DEFAULT_KDF_ITER_MIN = 20_000;

    private static volatile int kdfIterForTests;

    /**
     * CHỈ DÙNG CHO TEST: ép số vòng PBKDF2 (1000–65535) và bỏ qua ngưỡng {@code card.kdf_iterations_min} để test chạy nhanh trên
     * thẻ ảo. Giá trị &lt;= 0 gỡ bỏ (quay về cấu hình thật). Ứng dụng KHÔNG BAO GIỜ gọi hàm này: cấp thẻ production luôn dùng
     * {@code card.kdf_iterations} và từ chối nếu thấp hơn {@code card.kdf_iterations_min}.
     */
    public static void setKdfIterationsForTests(int iterations) { kdfIterForTests = Math.max(0, iterations); }

    private final CardIssueService owner;
    private final UUID residentId;
    private final String residentCode;
    private final String residentName;
    private final UUID cardId = UUID.randomUUID();
    private final UUID keyId = UUID.randomUUID();

    private String cardNumber;
    private String keyLabel;
    private String appletVersion;
    private IssueStep next = IssueStep.CONNECT_CARD;
    private State state = State.IN_PROGRESS;
    private String failureMessage;
    private boolean recordCreated;
    private boolean keyRegistered;
    private boolean secretsIssued;
    private boolean secretsCustom;
    private char[] pinDefault;
    private char[] pukChars;
    private byte[] puk;
    private RecoveryKeyService.ActiveKey recoveryKey;
    private int kdfIter;
    private final List<String> warnings = new ArrayList<>();
    private LifecycleResult previousRevocation;
    private IssueResult result;
    /** Phiên PIN (mặc định) mở ở bước 8 còn dùng được cho bước 9 (cùng đầu đọc/thẻ, chưa reset). */
    private boolean pinSessionOpen;
    private long pinSessionEpoch;

    IssueSession(CardIssueService owner, UUID residentId, String residentCode, String residentName) {
        this.owner = owner;
        this.residentId = residentId;
        this.residentCode = residentCode;
        this.residentName = residentName;
    }

    // ---- trạng thái --------------------------------------------------------------------------

    /** Bước kế tiếp cần gọi (DONE khi đã xong cả 10 bước). */
    public synchronized IssueStep step() { return next; }
    public synchronized State state() { return state; }
    /** Thông báo lỗi cuối cùng khi phiên FAILED/CANCELLED. */
    public synchronized String failureMessage() { return failureMessage; }
    public UUID residentId() { return residentId; }
    public String residentCode() { return residentCode; }
    public String residentName() { return residentName; }
    /** card_id mới (sinh ở phía desktop, ghi lên chip ở bước 6). */
    public UUID cardId() { return cardId; }
    public UUID keyId() { return keyId; }
    /** Null trước bước 4. */
    public synchronized String cardNumber() { return cardNumber; }
    /** Null trước bước 7. */
    public synchronized String keyLabel() { return keyLabel; }
    public synchronized IssueResult result() { return result; }
    /** Cảnh báo tích lũy trong phiên (vd cư dân chưa có ảnh). */
    public synchronized List<String> warnings() { return List.copyOf(warnings); }
    /** Kết quả thu hồi thẻ cũ nếu phiên tạo bởi {@code reissue}, ngược lại null. */
    public synchronized LifecycleResult previousRevocation() { return previousRevocation; }
    synchronized void previousRevocation(LifecycleResult r) { this.previousRevocation = r; }

    // ---- bước 2 ------------------------------------------------------------------------------

    /** Bước 2: kết nối reader/thẻ. @return tên reader. */
    public synchronized String connectCard() {
        begin(IssueStep.CONNECT_CARD);
        CardService svc = owner.cards.get();
        String reader = svc.transport().readerName();
        next = IssueStep.CONFIRM_APPLET;
        return reader;
    }

    // ---- bước 3 ------------------------------------------------------------------------------

    /** Bước 3: SELECT AID + GET_CARD_INFO; thẻ phải BLANK, nếu không INVALID_STATE (phiên vẫn ở bước 3 để đổi thẻ). */
    public synchronized CardInfo confirmApplet() {
        begin(IssueStep.CONFIRM_APPLET);
        CardService svc = owner.cards.get();
        svc.selectApplet();
        CardInfo info = svc.getCardInfo();
        if (!info.isBlank()) {
            throw new AppException(ErrorCode.INVALID_STATE, "Thẻ không phải thẻ trống (trạng thái " + info.stateName()
                    + "). Hãy đặt một thẻ trống khác vào đầu đọc.");
        }
        appletVersion = "v" + info.appletVersion();
        next = IssueStep.CREATE_RECORD;
        return info;
    }

    // ---- bước 4 ------------------------------------------------------------------------------

    /** Bước 4: tạo hồ sơ thẻ PREPARING (card_number do DB sinh) + card_status_history. @return số thẻ. */
    public synchronized String createRecord() {
        Session s = begin(IssueStep.CREATE_RECORD);
        String number = Db.tx(c -> {
            owner.checkEligible(c, residentId, null);   // kiểm lại trong transaction
            String n = owner.repo.insertPreparing(c, cardId, residentId, s.userId());
            owner.repo.addHistory(c, cardId, null, "PREPARING", "Tạo hồ sơ thẻ", s.userId());
            return n;
        });
        cardNumber = number;
        recordCreated = true;
        next = IssueStep.PREPARE_SECRETS;
        return number;
    }

    // ---- bước 5 ------------------------------------------------------------------------------

    /** Bước 5 với PUK sinh ngẫu nhiên (12 chữ số). */
    public synchronized InitialSecrets prepareInitialSecrets() { return prepareInitialSecrets(null); }

    /**
     * Bước 5: PIN ban đầu = PIN MẶC ĐỊNH ({@link PinPolicy#defaultPin()}), KHÔNG sinh ngẫu nhiên và nhân viên không chọn được.
     * {@code customPuk} = null thì sinh PUK 12 chữ số bằng SecureRandom; nếu có thì kiểm theo {@link PinPolicy#validatePuk}
     * (8–16 chữ số, không dễ đoán; sai: VALIDATION_ERROR, phiên không đổi bước).
     * Mảng truyền vào KHÔNG bị xóa ở đây (người gọi tự xóa). Trả bản sao cho UI hiển thị MỘT LẦN (UI phải gọi {@code wipe()});
     * bản gốc chỉ nằm trong bộ nhớ phiên để cá thể hóa/khóa lại thẻ. Không lưu DB/log.
     */
    public synchronized InitialSecrets prepareInitialSecrets(char[] customPuk) {
        begin(IssueStep.PREPARE_SECRETS);
        if (secretsIssued) throw new AppException(ErrorCode.INVALID_STATE, "PIN/PUK ban đầu đã được cấp một lần, không thể xem lại.");
        char[] p;
        if (customPuk != null) {
            PinPolicy.validatePuk(customPuk);
            p = customPuk.clone();
        } else {
            p = PinPolicy.randomPuk();
        }
        pinDefault = PinPolicy.defaultPin();
        pukChars = p;
        puk = PinPolicy.pukBytes(p);
        secretsCustom = customPuk != null;
        secretsIssued = true;
        next = IssueStep.GENERATE_KEY;
        return new InitialSecrets(pinDefault.clone(), p.clone());
    }

    /** Ghi audit việc nhân viên xuất PIN/PUK ra file (chỉ ghi sự kiện, không bao giờ ghi giá trị PIN/PUK). */
    public synchronized void auditSecretsExported() {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("resident", residentCode);
        d.put("customPuk", secretsCustom);
        Audit.log("CARD_SECRETS_EXPORTED", "CARD", cardNumber, Audit.SUCCESS, d);
    }

    // ---- bước 6 ------------------------------------------------------------------------------

    /**
     * Bước 6: nạp khóa Recovery ACTIVE (STAGE_WRITE) rồi PERSONALIZE (card_id, key_id, kdfIter, PIN mặc định, PUK; thẻ tự sinh RSA
     * xác thực + MK + DEK). Chưa có khóa Recovery ACTIVE hoặc cấu hình kdfIter thấp hơn ngưỡng: ném lỗi rõ ràng, phiên giữ nguyên
     * để thử lại sau khi Quản trị viên xử lý. Lỗi cá thể hóa khác (trừ mất thẻ/reader tạm thời) =&gt; phiên FAILED +
     * PERSONALIZATION_FAILED. Gọi lại sau lỗi tạm thời là an toàn: nếu chip đã mang đúng card_id thì coi như đã cá thể hóa.
     */
    public synchronized void generateKey() {
        begin(IssueStep.GENERATE_KEY);
        // Điều kiện cấu hình/khóa tổ chức: kiểm TRƯỚC khi đụng chip, lỗi không giết phiên
        if (recoveryKey == null) recoveryKey = owner.recovery.activeKey();   // INVALID_STATE kèm hướng dẫn cho Quản trị viên
        if (kdfIter == 0) kdfIter = resolveKdfIterations();
        try {
            CardService svc = owner.cards.get();
            CardInfo info = svc.getCardInfo();
            if (info.isBlank()) {
                svc.personalize(cardId, keyId, kdfIter, pinDefault, puk, recoveryKey.publicKeyRaw());
            } else if (!cardId.equals(info.cardId())) {
                throw new AppException(ErrorCode.INVALID_STATE, "Thẻ trong đầu đọc không còn trống hoặc đã bị thay.");
            }
            next = IssueStep.REGISTER_KEY;
        } catch (AppException e) {
            throw handle(e, "Cá thể hóa thẻ thất bại");
        }
    }

    /** Số vòng PBKDF2 cho thẻ mới: cấu hình thật (từ chối nếu dưới ngưỡng) hoặc giá trị của hook test. */
    static int resolveKdfIterations() {
        int forced = kdfIterForTests;
        if (forced > 0) return forced;
        ConfigService cfg = new ConfigService();
        int iter = cfg.getInt("card.kdf_iterations", DEFAULT_KDF_ITER);
        int min = cfg.getInt("card.kdf_iterations_min", DEFAULT_KDF_ITER_MIN);
        if (iter < min) {
            throw new AppException(ErrorCode.INVALID_STATE, "Cấu hình card.kdf_iterations (" + iter + ") thấp hơn ngưỡng tối thiểu card.kdf_iterations_min ("
                    + min + "), nên không cấp thẻ để tránh PIN bị dò ngoại tuyến quá dễ. Quản trị viên cần tăng số vòng dẫn xuất khóa trong Cấu hình.");
        }
        return iter;
    }

    // ---- bước 7 ------------------------------------------------------------------------------

    /**
     * Bước 7: đọc public key + key_info + bản mã khóa (EXPORT_ESCROW), đối chiếu (key_id, fingerprint = SHA-256 khóa), rồi trong MỘT
     * transaction: lưu SPKI vào card_key (REGISTERED, RSA2048-PSS-SHA256), lưu ký quỹ {@code W_recovery/W_DEK} (card_key_escrow ACTIVE)
     * và đặt thẻ PENDING. Đối chiếu sai hoặc DB từ chối =&gt; PERSONALIZATION_FAILED.
     */
    public synchronized PublicKeyInfo registerPublicKey() {
        Session s = begin(IssueStep.REGISTER_KEY);
        try {
            CardService svc = chip();
            byte[] raw = svc.getPublicKey();
            KeyInfo ki = svc.getKeyInfo();
            Escrow esc = svc.exportEscrow();
            CardInfo info = svc.getCardInfo();
            byte[] fp = PublicKeys.fingerprint(raw);
            if (!keyId.equals(ki.keyId()) || ki.algorithm() != Apdu.ALG_RSA2048_PSS_SHA256 || !MessageDigest.isEqual(fp, ki.fingerprint())) {
                throw new AppException(ErrorCode.CARD_MISMATCH, "Khóa công khai trên thẻ không khớp key_id/fingerprint dự kiến.");
            }
            if (!info.escrowPresent()) {
                throw new AppException(ErrorCode.CARD_ERROR, "Thẻ không báo có bản mã khóa cho Recovery (ESCROW_PRESENT); không cấp thẻ không khôi phục được.");
            }
            byte[] spki = PublicKeys.rawToSpki(raw);
            String label = Db.tx(c -> {
                CardRecord rec = owner.repo.find(c, cardId, true);
                if (rec == null || !rec.status().equals("PREPARING")) {
                    throw new AppException(ErrorCode.INVALID_STATE, "Hồ sơ thẻ không còn ở trạng thái PREPARING.");
                }
                String l = owner.repo.insertKey(c, keyId, cardId, spki, PublicKeys.hex(fp).toLowerCase(), "REGISTERED");
                owner.escrow.saveEscrow(c, cardId, recoveryKey.keyId(), esc.wRecovery(), esc.wDek());   // cùng transaction với card_key
                owner.repo.markPending(c, cardId, appletVersion);
                owner.repo.addHistory(c, cardId, "PREPARING", "PENDING", "Đăng ký public key và ký quỹ khóa", s.userId());
                return l;
            });
            keyLabel = label;
            keyRegistered = true;
            next = IssueStep.VERIFY_KEY;
            return new PublicKeyInfo(keyId, label, PublicKeys.format(raw), PublicKeys.format(fp));
        } catch (AppException e) {
            throw handle(e, "Đăng ký public key thất bại");
        }
    }

    // ---- bước 8 ------------------------------------------------------------------------------

    /**
     * Bước 8: VERIFY_PIN bằng PIN mặc định (khóa riêng RSA trên thẻ được bọc bằng MK nên chỉ giải mã được sau khi nhập PIN; SIGN_CHALLENGE
     * vẫn dùng được khi PIN_MUST_CHANGE), đặt chip ACTIVE bằng PUK (applet chỉ ký CARD_AUTH khi ACTIVE), phát challenge một lần (ghi
     * {@code card_challenge}), thẻ ký {@code SIGN_CHALLENGE}, rồi kiểm RSASSA-PSS bằng public key đã đăng ký trong DB. Chữ ký sai/challenge
     * hết hạn =&gt; PERSONALIZATION_FAILED và chip bị khóa lại. Phiên PIN được giữ để bước 9 ghi dữ liệu không phải nhập PIN lần hai.
     */
    public synchronized void verifyKeyOwnership() {
        Session s = begin(IssueStep.VERIFY_KEY);
        try {
            CardService svc = chip();
            CardInfo info = svc.getCardInfo();
            pinSessionOpen = false;
            svc.verifyPin(pinDefault.clone());   // PIN trước: mở MK/DEK và khóa riêng RSA (W_AUTH) trên thẻ
            if (info.state() != Apdu.STATE_ACTIVE) svc.setCardState(Apdu.STATE_ACTIVE, puk);
            KeyRecord[] key = new KeyRecord[1];
            Db.txVoid(c -> key[0] = owner.repo.findKey(c, keyId));
            if (key[0] == null || !key[0].status().equals("REGISTERED")) {
                throw new AppException(ErrorCode.INVALID_STATE, "Khóa công khai chưa được đăng ký.");
            }
            byte[] nonce = new byte[CardAuthService.NONCE_BYTES];
            RNG.nextBytes(nonce);
            int ttl = Math.max(10, Math.min(300, new ConfigService().getInt("card.challenge_ttl_seconds", 45)));
            UUID challengeId = Db.tx(c -> owner.repo.insertEnrollmentChallenge(c, cardId, keyId, sha256(nonce), ttl, s.userId()));
            byte[] payload = new CanonicalPayload().operation(Operation.CARD_AUTH).cardId(cardId).keyId(keyId)
                    .challengeId(challengeId).nonce(nonce).timestampMillis(System.currentTimeMillis()).build();
            byte[] sig = svc.signChallenge(payload);
            boolean valid = SignatureVerifier.verify(key[0].publicKey(), payload, sig);
            boolean fresh = Db.tx(c -> {
                boolean ok = owner.repo.consumeChallenge(c, challengeId, valid ? "CARD_AUTHENTICATED" : "SIGNATURE_INVALID");
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("valid", valid);
                d.put("fresh", ok);
                Audit.log(c, "CARD_ISSUE_KEY_VERIFIED", "CARD", cardNumber, valid && ok ? Audit.SUCCESS : Audit.FAILURE, d);
                return ok;
            });
            if (!valid) throw new AppException(ErrorCode.SIGNATURE_INVALID, "Chữ ký của thẻ không khớp public key đã đăng ký.");
            if (!fresh) throw new AppException(ErrorCode.CHALLENGE_EXPIRED);
            pinSessionOpen = true;
            pinSessionEpoch = svc.sessionEpoch();
            next = IssueStep.WRITE_DATA;
        } catch (AppException e) {
            try { owner.cards.get().resetSessionQuietly(); } catch (RuntimeException ignored) { /* thẻ đã rút */ }
            pinSessionOpen = false;
            throw handle(e, "Xác minh khóa riêng bằng challenge thất bại");
        }
    }

    // ---- bước 9 ------------------------------------------------------------------------------

    /**
     * Bước 9: dùng phiên PIN mặc định của bước 8 (chỉ VERIFY_PIN lại nếu phiên đã mất; chip cho GHI dữ liệu khi còn PIN_MUST_CHANGE, nhưng
     * chặn ĐỌC), ghi thông tin cư dân và ảnh
     * (nếu cư dân có ảnh) lên thẻ qua {@link CardResidentDataService}/{@link CardPhotoService}, rồi lưu bản sao BẢN MÃ
     * (OBJ_RAW_READ -&gt; card_data_backup) để khôi phục khi mất thẻ. Cư dân chưa có ảnh: chỉ là cảnh báo. Lưu bản sao lưu lỗi =&gt; lỗi chết
     * (thẻ cấp ra sẽ không khôi phục được dữ liệu).
     */
    public synchronized DataWriteResult writeCardData() {
        begin(IssueStep.WRITE_DATA);
        List<String> local = new ArrayList<>();
        try {
            CardService svc = chip();
            boolean photoWritten = false;
            boolean backupOk;
            boolean reuse = pinSessionOpen && svc.sessionEpoch() == pinSessionEpoch;
            try {
                if (!reuse) svc.verifyPin(pinDefault.clone());
                boolean[] res;
                try {
                    res = writeAll(local);
                } catch (CardApduException e) {
                    if (!reuse || e.sw() != Apdu.SW_SECURITY_NOT_SATISFIED) throw e;
                    local.clear();                       // phiên PIN đã mất ngầm (hết hạn/reset): nhập lại PIN mặc định rồi ghi lại
                    svc.verifyPin(pinDefault.clone());
                    res = writeAll(local);
                }
                photoWritten = res[0];
                backupOk = res[1];
            } finally {
                pinSessionOpen = false;
                svc.resetSessionQuietly();
            }
            warnings.addAll(local);
            next = IssueStep.ACTIVATE;
            return new DataWriteResult(true, photoWritten, backupOk, local);
        } catch (AppException e) {
            throw handle(e, "Ghi dữ liệu lên thẻ thất bại");
        }
    }

    /** Ghi thông tin + ảnh lên thẻ khi phiên PIN đã mở; trả {photoWritten, backupOk}. */
    private boolean[] writeAll(List<String> local) {
        boolean photoWritten = false;
        CardResidentDataService.SyncResult ir = owner.data.syncToCard(residentId, null);
        if (!ir.backupSaved()) throw new AppException(ErrorCode.CARD_ERROR, "Không lưu được bản sao lưu bản mã thông tin cư dân: " + ir.warnings());
        try {
            CardPhotoService.SyncResult pr = owner.photos.syncToCard(residentId, null);
            photoWritten = true;
            if (!pr.backupSaved()) throw new AppException(ErrorCode.CARD_ERROR, "Không lưu được bản sao lưu bản mã ảnh: " + pr.warnings());
        } catch (AppException e) {
            if (e.code() != ErrorCode.NOT_FOUND) throw e;
            local.add("Cư dân chưa có ảnh trong hệ thống nên chưa ghi ảnh lên thẻ. Hãy cập nhật ảnh ở hồ sơ cư dân rồi ghi lại.");
        }
        return new boolean[] {photoWritten, ir.backupSaved()};
    }

    // ---- bước 10 -----------------------------------------------------------------------------

    /**
     * Bước 10: một transaction DB đặt thẻ ACTIVE (activated_at, issued_by), khóa ACTIVE, đảm bảo tài khoản RESIDENT (tạo mới + mật khẩu
     * tạm trả MỘT lần trong kết quả, hoặc chỉ gán role nếu đã có tài khoản), ghi lịch sử và audit CARD_ISSUED (fail-closed).
     * {@code resident_card.pin_changed_at} giữ NULL tới khi cư dân đổi PIN. Việc tạo tài khoản lỗi chỉ là cảnh báo (savepoint), không
     * hủy việc cấp thẻ. Lỗi khác =&gt; chip đặt lại BLOCKED, thẻ PERSONALIZATION_FAILED, khóa REVOKED, ném AppException.
     */
    public synchronized IssueResult activate() {
        Session s = begin(IssueStep.ACTIVATE);
        LocalDateTime[] at = new LocalDateTime[1];
        AccountResult[] account = new AccountResult[1];
        List<String> local = new ArrayList<>();
        try {
            Db.txVoid(c -> {
                CardRecord rec = owner.repo.find(c, cardId, true);
                if (rec == null || !rec.status().equals("PENDING")) {
                    throw new AppException(ErrorCode.INVALID_STATE, "Thẻ không ở trạng thái PENDING.");
                }
                KeyRecord key = owner.repo.findKey(c, keyId);
                if (key == null || !key.status().equals("REGISTERED")) {
                    throw new AppException(ErrorCode.INVALID_STATE, "Khóa công khai chưa ở trạng thái REGISTERED.");
                }
                owner.repo.markActive(c, cardId, s.userId());
                owner.repo.setKeyStatus(c, keyId, "ACTIVE");
                owner.repo.addHistory(c, cardId, "PENDING", "ACTIVE", "Kích hoạt thẻ", s.userId());
                account[0] = ensureAccount(c, s, local);
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("resident", residentCode);
                d.put("keyLabel", keyLabel);
                d.put("fingerprint", key.fingerprint());
                d.put("appletVersion", appletVersion);
                d.put("kdfIter", kdfIter);
                d.put("defaultPin", true);
                if (account[0] != null) {
                    d.put("residentAccount", account[0].username());
                    d.put("accountCreated", account[0].created());
                }
                if (previousRevocation != null) d.put("reissueOf", previousRevocation.cardNumber());
                Audit.logCritical(c, "CARD_ISSUED", "CARD", cardNumber, Audit.SUCCESS, d);
                at[0] = owner.repo.find(c, cardId, false).activatedAt();
            });
        } catch (RuntimeException e) {
            if (account[0] != null) account[0].wipe();
            AppException ae = e instanceof AppException a ? a : new AppException(ErrorCode.TRANSACTION_FAILED, ErrorCode.TRANSACTION_FAILED.defaultMessage(), e);
            terminate(State.FAILED, "Không lưu được kích hoạt thẻ: " + ae.getMessage(), true);
            throw new AppException(ae.code(), "Không kích hoạt được thẻ " + cardNumber + ": " + ae.getMessage()
                    + " Thẻ chưa được kích hoạt và chip đã được khóa lại; vui lòng cấp lại.", ae);
        }
        warnings.addAll(local);
        KeyRecord[] key = new KeyRecord[1];
        Db.txVoid(c -> key[0] = owner.repo.findKey(c, keyId));
        InitialSecrets secrets = new InitialSecrets(pinDefault.clone(), pukChars.clone());   // bản của kết quả: UI wipe
        result = new IssueResult(cardId, cardNumber, keyId, keyLabel, key[0] == null ? null : key[0].fingerprint(),
                residentCode, residentName, at[0], secrets, account[0], List.copyOf(warnings));
        state = State.COMPLETED;
        next = IssueStep.DONE;
        wipeSecrets();
        try {
            owner.serverState.accept(CardManager.ServerSideState.NONE);
        } catch (RuntimeException ignored) {
            // chỉ là thông báo cho CardManager
        }
        return result;
    }

    /** Tài khoản RESIDENT trong transaction kích hoạt, nhưng lỗi chỉ thành cảnh báo (savepoint để không làm hỏng transaction). */
    private AccountResult ensureAccount(Connection c, Session s, List<String> local) throws java.sql.SQLException {
        Savepoint sp = c.setSavepoint();
        try {
            return owner.accounts.ensureResidentAccount(c, residentId, s.userId());
        } catch (RuntimeException e) {
            c.rollback(sp);
            String why = e instanceof AppException a ? a.getMessage() : ErrorCode.INTERNAL_ERROR.defaultMessage();
            local.add("Thẻ đã cấp nhưng chưa tạo được tài khoản đăng nhập cho cư dân (" + why
                    + "). Hãy tạo tài khoản vai trò RESIDENT trong mục Người dùng & phân quyền.");
            return null;
        }
    }

    // ---- hủy ---------------------------------------------------------------------------------

    /**
     * Hủy phiên (nút "Hủy quy trình"). Chưa tạo hồ sơ (trước bước 4): chỉ đóng phiên. Đã tạo hồ sơ: thẻ ghi
     * PERSONALIZATION_FAILED ("hủy bởi nhân viên"), khóa REVOKED, chip (nếu đã cá thể hóa và đang trong reader) bị khóa bằng PUK.
     * Gọi trên phiên đã kết thúc là no-op.
     */
    public synchronized void cancel(String reason) {
        Guard.require(Permission.CARD_ISSUE);
        if (state != State.IN_PROGRESS) return;
        String r = reason == null || reason.isBlank() ? "Nhân viên hủy quy trình" : reason.trim();
        terminate(State.CANCELLED, "Hủy bởi nhân viên: " + r, false);
    }

    // ---- nội bộ ------------------------------------------------------------------------------

    private Session begin(IssueStep expected) {
        Session s = Guard.require(Permission.CARD_ISSUE);
        if (state != State.IN_PROGRESS) {
            throw new AppException(ErrorCode.INVALID_STATE, "Phiên cấp phát đã kết thúc (" + state + ").");
        }
        if (next != expected) {
            throw new AppException(ErrorCode.INVALID_STATE, "Sai thứ tự: đang ở bước " + next.number() + " (" + next.label()
                    + "), không phải bước " + expected.number() + ".");
        }
        return s;
    }

    /** Lấy CardService và bảo đảm thẻ trong reader chính là thẻ đang cấp (card_id khớp). */
    private CardService chip() {
        CardService svc = owner.cards.get();
        CardInfo info = svc.getCardInfo();
        if (!cardId.equals(info.cardId())) {
            throw new AppException(ErrorCode.CARD_MISMATCH, "Thẻ trong đầu đọc không phải thẻ đang cấp phát. Hãy đặt lại đúng thẻ.");
        }
        return svc;
    }

    private static boolean retryable(AppException e) {
        return switch (e.code()) {
            case CARD_NOT_PRESENT, READER_NOT_FOUND, DB_CONNECTION_ERROR, TRANSACTION_FAILED, CARD_MISMATCH -> true;
            default -> false;
        };
    }

    /** Lỗi tạm thời: giữ nguyên bước; lỗi chết: kết thúc phiên FAILED với bù trừ. Trả ngoại lệ để ném. */
    private AppException handle(AppException e, String stage) {
        if (retryable(e)) return e;
        terminate(State.FAILED, stage + ": " + e.getMessage(), true);
        return e;
    }

    /** Bù trừ: khóa chip (nếu đã cá thể hóa), đánh dấu thẻ PERSONALIZATION_FAILED, thu hồi khóa, audit, xóa bí mật. */
    private void terminate(State finalState, String message, boolean failure) {
        // 1) chip: chỉ khóa nếu đúng thẻ này đang trong reader (tránh đốt lượt PUK của thẻ khác)
        if (recordCreated && puk != null) {
            try {
                CardService svc = owner.cards.get();
                CardInfo info = svc.getCardInfo();
                if (cardId.equals(info.cardId()) && info.state() != Apdu.STATE_BLOCKED) {
                    svc.setCardState(Apdu.STATE_BLOCKED, puk);
                }
            } catch (RuntimeException ignored) {
                // thẻ đã rút/lỗi: DB vẫn bị đánh dấu hỏng nên thẻ không dùng được online
            }
        }
        // 2) DB
        if (recordCreated) {
            try {
                Session s = Session.current();
                UUID actor = s == null ? null : s.userId();
                Db.txVoid(c -> {
                    CardRecord rec = owner.repo.find(c, cardId, true);
                    if (rec == null || rec.status().equals("PERSONALIZATION_FAILED") || rec.status().equals("REVOKED")) return;
                    owner.repo.markFailed(c, cardId, truncate(message));
                    owner.repo.revokeKeys(c, cardId);
                    owner.repo.addHistory(c, cardId, rec.status(), "PERSONALIZATION_FAILED", truncate(message), actor);
                    Map<String, Object> d = new LinkedHashMap<>();
                    d.put("from", rec.status());
                    d.put("resident", residentCode);
                    d.put("reason", truncate(message));
                    d.put("keyRegistered", keyRegistered);
                    Audit.log(c, failure ? "CARD_PERSONALIZATION_FAILED" : "CARD_ISSUE_CANCELLED", "CARD", rec.cardNumber(),
                            failure ? Audit.FAILURE : Audit.SUCCESS, d);
                });
            } catch (RuntimeException e) {
                System.err.println("[ISSUE] Không đánh dấu được thẻ " + cardNumber + " là thất bại (DB lỗi); thẻ không ở trạng thái ACTIVE.");
            }
        }
        state = finalState;
        failureMessage = message;
        wipeSecrets();
        try {
            owner.serverState.accept(CardManager.ServerSideState.NONE);
        } catch (RuntimeException ignored) {
            // nothing
        }
    }

    private void wipeSecrets() {
        if (pinDefault != null) Arrays.fill(pinDefault, '\0');
        if (pukChars != null) Arrays.fill(pukChars, '\0');
        if (puk != null) Arrays.fill(puk, (byte) 0);
    }

    private static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new AppException(ErrorCode.INTERNAL_ERROR, ErrorCode.INTERNAL_ERROR.defaultMessage(), e);
        }
    }

    private static String truncate(String s) { return s.length() > 240 ? s.substring(0, 240) : s; }
}
