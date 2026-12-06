package com.smartresident.cards.service;

import com.smartresident.audit.Audit;
import com.smartresident.card.Apdu;
import com.smartresident.card.CardInfo;
import com.smartresident.card.CardManager;
import com.smartresident.card.CardService;
import com.smartresident.card.KeyInfo;
import com.smartresident.cards.model.CardRecord;
import com.smartresident.cards.model.InitialSecrets;
import com.smartresident.cards.model.IssueResult;
import com.smartresident.cards.model.IssueStep;
import com.smartresident.cards.model.KeyRecord;
import com.smartresident.cards.model.LifecycleResult;
import com.smartresident.cards.model.PublicKeyInfo;
import com.smartresident.crypto.CanonicalPayload;
import com.smartresident.crypto.Operation;
import com.smartresident.crypto.PublicKeys;
import com.smartresident.crypto.SignatureVerifier;
import com.smartresident.db.Db;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.security.Session;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Một phiên cấp phát thẻ (wizard 10 bước, Figma "Cấp phát &amp; cá thể hóa thẻ"). Đối tượng CÓ TRẠNG THÁI: {@link #step()}
 * là bước kế tiếp phải gọi; gọi sai thứ tự -> INVALID_STATE. Bước 1 (chọn cư dân) đã hoàn tất khi {@code begin()}.
 * Mỗi lệnh chặn (APDU/DB) — gọi từ thread nền, tuần tự (các phương thức synchronized).
 *
 * <pre>
 *  2 connectCard()            kết nối reader + thẻ              -> tên reader
 *  3 confirmApplet()          SELECT AID + GET_CARD_INFO, phải BLANK -> CardInfo
 *  4 createRecord()           INSERT resident_card PREPARING (card_number do DB sinh) -> "SRC-000152"
 *  5 prepareInitialSecrets()  PIN 6 số + PUK 8 số ngẫu nhiên (SecureRandom) -> InitialSecrets, hiển thị MỘT LẦN, KHÔNG lưu DB/log
 *  6 generateKey()            PERSONALIZE: thẻ tự sinh cặp khóa (private key không rời thẻ)
 *  7 registerPublicKey()      GET_PUBLIC_KEY/GET_KEY_INFO, đối chiếu, INSERT card_key REGISTERED, thẻ -> PENDING
 *  8 changeInitialPin(pin)    cư dân đặt PIN mới (VERIFY_PIN ban đầu rồi CHANGE_PIN)
 *  9 verifyKeyOwnership()     đặt chip ACTIVE bằng PUK, challenge-response ECDSA kiểm bằng public key vừa đăng ký
 * 10 activate()               DB: thẻ ACTIVE + khóa ACTIVE + issued_by + audit CARD_ISSUED
 * </pre>
 *
 * <h3>Xử lý lỗi và bất biến an toàn</h3>
 * <ul>
 *   <li>Lỗi tạm thời (không có thẻ/reader, mất kết nối DB, thẻ khác trong reader) CHỈ ném lại, phiên ở nguyên bước để thử lại.</li>
 *   <li>Lỗi khác ở bước 6–10 (cá thể hóa lỗi, sai khóa, chữ ký sai, DB lỗi khi kích hoạt...) là lỗi CHẾT: phiên chuyển
 *       {@link State#FAILED}, thẻ trong DB được ghi {@code PERSONALIZATION_FAILED} (kèm lý do, card_status_history, audit),
 *       khóa đã đăng ký bị REVOKED, và nếu chip đã cá thể hóa thì chip được khóa lại (BLOCKED) bằng PUK của phiên.</li>
 *   <li>{@link #cancel(String)} làm như trên theo yêu cầu nhân viên; nếu chưa tạo hồ sơ (trước bước 4) chỉ đóng phiên. Không có
 *       trạng thái "CANCELLED" trong schema nên thẻ hủy giữa chừng cũng mang PERSONALIZATION_FAILED (failure_reason ghi rõ "hủy").</li>
 *   <li>DB chỉ được đặt ACTIVE ở bước 10, SAU khi chip đã ACTIVE và đã chứng minh sở hữu khóa. Nếu DB lỗi ở bước 10 mà chip đã ACTIVE
 *       thì chip bị đặt lại BLOCKED (PUK) — không bao giờ để chip ACTIVE khi DB không có bản ghi ACTIVE.
 *       Trong khoảng bước 9→10, chip ACTIVE nhưng DB còn PENDING nên mọi xác thực online vẫn bị CardAuthService từ chối.</li>
 *   <li>PIN/PUK chỉ nằm trong bộ nhớ phiên (char[]/byte[]), bị xóa khi phiên kết thúc; không vào DB, log hay audit.</li>
 *   <li>Bước 9 tự kiểm chứng (challenge ngẫu nhiên + chữ ký + SignatureVerifier với public key đọc từ DB) thay vì dùng
 *       CardAuthFlow vì CardAuthService chỉ phát challenge cho thẻ ACTIVE trong DB, trong khi DB chỉ được ACTIVE sau bước này.</li>
 * </ul>
 */
public final class IssueSession {

    public enum State { IN_PROGRESS, COMPLETED, FAILED, CANCELLED }

    private static final SecureRandom RNG = new SecureRandom();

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
    private char[] pinInitial;
    private byte[] puk;
    private char[] pinNew;
    private LifecycleResult previousRevocation;
    private IssueResult result;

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
        next = IssueStep.INITIAL_PIN;
        return number;
    }

    // ---- bước 5 ------------------------------------------------------------------------------

    /** Bước 5 với PIN/PUK sinh ngẫu nhiên. */
    public synchronized InitialSecrets prepareInitialSecrets() { return prepareInitialSecrets(null, null); }

    /**
     * Bước 5: đặt PIN ban đầu (6–8 chữ số) và PUK (8 chữ số). {@code customPin}/{@code customPuk} = null thì sinh ngẫu nhiên
     * bằng SecureRandom (PIN 6 số); nếu có thì kiểm tra theo {@link PinPolicy} (sai: VALIDATION_ERROR, phiên không đổi bước).
     * Mảng truyền vào KHÔNG bị xóa ở đây (người gọi tự xóa). Trả bản sao cho UI hiển thị MỘT LẦN (UI phải gọi {@code wipe()});
     * bản gốc chỉ nằm trong bộ nhớ phiên để cá thể hóa/khóa lại thẻ. Không lưu DB/log.
     */
    public synchronized InitialSecrets prepareInitialSecrets(char[] customPin, char[] customPuk) {
        begin(IssueStep.INITIAL_PIN);
        if (secretsIssued) throw new AppException(ErrorCode.INVALID_STATE, "PIN/PUK ban đầu đã được cấp một lần, không thể xem lại.");
        char[] pin;
        if (customPin != null) {
            PinPolicy.validate(customPin);
            pin = customPin.clone();
        } else {
            do {
                pin = digits(6);
                try {
                    PinPolicy.validate(pin);
                    break;
                } catch (AppException e) {
                    Arrays.fill(pin, ' ');   // dãy quá dễ đoán: sinh lại
                }
            } while (true);
        }
        char[] pukChars;
        if (customPuk != null) {
            PinPolicy.validatePuk(customPuk);
            pukChars = customPuk.clone();
        } else {
            pukChars = digits(Apdu.PUK_LEN);
        }
        pinInitial = pin;
        puk = new byte[pukChars.length];
        for (int i = 0; i < pukChars.length; i++) puk[i] = (byte) pukChars[i];
        secretsCustom = customPin != null || customPuk != null;
        secretsIssued = true;
        next = IssueStep.GENERATE_KEY;
        return new InitialSecrets(pin.clone(), pukChars);
    }

    /** Ghi audit việc nhân viên xuất PIN/PUK ra file (chỉ ghi sự kiện, không bao giờ ghi giá trị PIN/PUK). */
    public synchronized void auditSecretsExported() {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("resident", residentCode);
        d.put("custom", secretsCustom);
        Audit.log("CARD_SECRETS_EXPORTED", "CARD", cardNumber, Audit.SUCCESS, d);
    }

    // ---- bước 6 ------------------------------------------------------------------------------

    /**
     * Bước 6: PERSONALIZE (ghi card_id/key_id, PIN, PUK; thẻ tự sinh cặp khóa). Lỗi (trừ mất thẻ/reader tạm thời) =&gt; phiên FAILED +
     * PERSONALIZATION_FAILED. Gọi lại sau lỗi tạm thời là an toàn: nếu chip đã mang đúng card_id thì coi như đã cá thể hóa.
     */
    public synchronized void generateKey() {
        begin(IssueStep.GENERATE_KEY);
        try {
            CardService svc = owner.cards.get();
            CardInfo info = svc.getCardInfo();
            if (info.isBlank()) {
                svc.personalize(cardId, keyId, pinInitial, puk);
            } else if (!cardId.equals(info.cardId())) {
                throw new AppException(ErrorCode.INVALID_STATE, "Thẻ trong đầu đọc không còn trống hoặc đã bị thay.");
            }
            next = IssueStep.REGISTER_KEY;
        } catch (AppException e) {
            throw handle(e, "Cá thể hóa thẻ thất bại");
        }
    }

    // ---- bước 7 ------------------------------------------------------------------------------

    /**
     * Bước 7: đọc public key + key_info, đối chiếu (key_id, fingerprint = SHA-256 khóa), lưu SPKI vào card_key (REGISTERED)
     * và đặt thẻ PENDING. Đối chiếu sai hoặc DB từ chối (vd trùng khóa) =&gt; PERSONALIZATION_FAILED.
     */
    public synchronized PublicKeyInfo registerPublicKey() {
        Session s = begin(IssueStep.REGISTER_KEY);
        try {
            CardService svc = chip();
            byte[] raw = svc.getPublicKey();
            KeyInfo ki = svc.getKeyInfo();
            byte[] fp = PublicKeys.fingerprint(raw);
            if (!keyId.equals(ki.keyId()) || ki.algorithm() != Apdu.ALG_ECDSA_P256_SHA256 || !MessageDigest.isEqual(fp, ki.fingerprint())) {
                throw new AppException(ErrorCode.CARD_MISMATCH, "Khóa công khai trên thẻ không khớp key_id/fingerprint dự kiến.");
            }
            byte[] spki = PublicKeys.rawPointToSpki(raw);
            String label = Db.tx(c -> {
                CardRecord rec = owner.repo.find(c, cardId, true);
                if (rec == null || !rec.status().equals("PREPARING")) {
                    throw new AppException(ErrorCode.INVALID_STATE, "Hồ sơ thẻ không còn ở trạng thái PREPARING.");
                }
                String l = owner.repo.insertKey(c, keyId, cardId, spki, PublicKeys.hex(fp).toLowerCase(), "REGISTERED");
                owner.repo.markPending(c, cardId, appletVersion);
                owner.repo.addHistory(c, cardId, "PREPARING", "PENDING", "Đăng ký public key", s.userId());
                return l;
            });
            keyLabel = label;
            keyRegistered = true;
            next = IssueStep.CHANGE_PIN;
            return new PublicKeyInfo(keyId, label, PublicKeys.format(raw), PublicKeys.format(fp));
        } catch (AppException e) {
            throw handle(e, "Đăng ký public key thất bại");
        }
    }

    // ---- bước 8 ------------------------------------------------------------------------------

    /**
     * Bước 8: cư dân đặt PIN mới (theo {@link PinPolicy}, khác PIN ban đầu): VERIFY_PIN(PIN ban đầu) rồi CHANGE_PIN.
     * Chính sách sai =&gt; VALIDATION_ERROR, phiên giữ nguyên để nhập lại. {@code pinNew} bị xóa khi thành công.
     */
    public synchronized void changeInitialPin(char[] pinNew) {
        Session s = begin(IssueStep.CHANGE_PIN);
        PinPolicy.validate(pinNew);
        if (Arrays.equals(pinNew, pinInitial)) throw new AppException(ErrorCode.VALIDATION_ERROR, "PIN mới phải khác PIN ban đầu.");
        try {
            CardService svc = chip();
            try {
                svc.verifyPin(pinInitial);
                svc.changePin(pinNew);
            } finally {
                svc.resetSessionQuietly();
            }
        } catch (AppException e) {
            throw handle(e, "Đổi PIN lần đầu thất bại");
        }
        this.pinNew = pinNew.clone();
        Arrays.fill(pinNew, '\0');
        try {   // ghi lịch sử là bổ sung: PIN đã đổi trên chip nên không được làm hỏng bước này
            Db.txVoid(c -> owner.repo.addHistory(c, cardId, "PENDING", "PENDING", "Đổi PIN lần đầu", s.userId()));
        } catch (AppException e) {
            System.err.println("[ISSUE] Không ghi được lịch sử 'Đổi PIN lần đầu' cho " + cardNumber);
        }
        next = IssueStep.CHALLENGE;
    }

    // ---- bước 9 ------------------------------------------------------------------------------

    /**
     * Bước 9: đặt chip ACTIVE bằng PUK (applet chỉ ký khi ACTIVE), VERIFY_PIN bằng PIN mới, ký một challenge ngẫu nhiên
     * (payload CARD_AUTH canonical) và kiểm chữ ký bằng public key ĐÃ đăng ký trong DB. Chữ ký sai =&gt; PERSONALIZATION_FAILED
     * và chip bị khóa lại.
     */
    public synchronized void verifyKeyOwnership() {
        begin(IssueStep.CHALLENGE);
        try {
            CardService svc = chip();
            CardInfo info = svc.getCardInfo();
            if (info.state() != Apdu.STATE_ACTIVE) svc.setCardState(Apdu.STATE_ACTIVE, puk);
            KeyRecord[] key = new KeyRecord[1];
            Db.txVoid(c -> key[0] = owner.repo.findKey(c, keyId));
            if (key[0] == null || !key[0].status().equals("REGISTERED")) {
                throw new AppException(ErrorCode.INVALID_STATE, "Khóa công khai chưa được đăng ký.");
            }
            byte[] nonce = new byte[32];
            RNG.nextBytes(nonce);
            byte[] payload = new CanonicalPayload().operation(Operation.CARD_AUTH).cardId(cardId).keyId(keyId)
                    .challengeId(UUID.randomUUID()).nonce(nonce).timestampMillis(System.currentTimeMillis()).build();
            byte[] sig;
            try {
                svc.verifyPin(pinNew);
                sig = svc.signChallenge(payload);
            } finally {
                svc.resetSessionQuietly();
            }
            if (!SignatureVerifier.verify(key[0].publicKey(), payload, sig)) {
                throw new AppException(ErrorCode.SIGNATURE_INVALID, "Chữ ký của thẻ không khớp public key đã đăng ký.");
            }
            next = IssueStep.ACTIVATE;
        } catch (AppException e) {
            throw handle(e, "Xác minh khóa riêng bằng challenge thất bại");
        }
    }

    // ---- bước 10 -----------------------------------------------------------------------------

    /**
     * Bước 10: một transaction DB đặt thẻ ACTIVE (activated_at, issued_by), khóa ACTIVE, ghi lịch sử và audit CARD_ISSUED
     * (fail-closed). Lỗi bất kỳ =&gt; chip đặt lại BLOCKED, thẻ PERSONALIZATION_FAILED, khóa REVOKED, ném AppException.
     */
    public synchronized IssueResult activate() {
        Session s = begin(IssueStep.ACTIVATE);
        LocalDateTime[] at = new LocalDateTime[1];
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
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("resident", residentCode);
                d.put("keyLabel", keyLabel);
                d.put("fingerprint", key.fingerprint());
                d.put("appletVersion", appletVersion);
                if (previousRevocation != null) d.put("reissueOf", previousRevocation.cardNumber());
                Audit.logCritical(c, "CARD_ISSUED", "CARD", cardNumber, Audit.SUCCESS, d);
                at[0] = owner.repo.find(c, cardId, false).activatedAt();
            });
        } catch (RuntimeException e) {
            AppException ae = e instanceof AppException a ? a : new AppException(ErrorCode.TRANSACTION_FAILED, ErrorCode.TRANSACTION_FAILED.defaultMessage(), e);
            terminate(State.FAILED, "Không lưu được kích hoạt thẻ: " + ae.getMessage(), true);
            throw new AppException(ae.code(), "Không kích hoạt được thẻ " + cardNumber + ": " + ae.getMessage()
                    + " Thẻ chưa được kích hoạt và chip đã được khóa lại; vui lòng cấp lại.", ae);
        }
        KeyRecord[] key = new KeyRecord[1];
        Db.txVoid(c -> key[0] = owner.repo.findKey(c, keyId));
        result = new IssueResult(cardId, cardNumber, keyId, keyLabel, key[0] == null ? null : key[0].fingerprint(),
                residentCode, residentName, at[0]);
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
        if (pinInitial != null) Arrays.fill(pinInitial, '\0');
        if (pinNew != null) Arrays.fill(pinNew, '\0');
        if (puk != null) Arrays.fill(puk, (byte) 0);
    }

    private static char[] digits(int n) {
        char[] d = new char[n];
        for (int i = 0; i < n; i++) d[i] = (char) ('0' + RNG.nextInt(10));
        return d;
    }

    private static String truncate(String s) { return s.length() > 240 ? s.substring(0, 240) : s; }
}
