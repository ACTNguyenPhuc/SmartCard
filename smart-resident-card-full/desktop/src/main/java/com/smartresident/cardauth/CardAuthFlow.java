package com.smartresident.cardauth;

import com.smartresident.audit.Audit;
import com.smartresident.card.CardInfo;
import com.smartresident.card.CardManager;
import com.smartresident.card.CardService;
import com.smartresident.card.KeyInfo;
import com.smartresident.crypto.CanonicalPayload;
import com.smartresident.crypto.Operation;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Điều phối thẻ (CardService) + verifier server (CardAuthService) cho UI/nghiệp vụ. Chạy ĐỒNG BỘ, có APDU/DB:
 * gọi từ thread nền (Async), không phải EDT. PIN (char[]) được xóa ngay sau dùng.
 *
 * <p>Mọi thao tác ký trên thẻ đều cần PIN trước: khóa riêng RSA nằm trên thẻ ở dạng đã bọc bằng MK và chỉ được giải mã sau
 * VERIFY_PIN. {@link #authenticateCard(char[])}/{@link #verifyPinThenCardAuth} = PIN rồi SIGN_CHALLENGE (chứng minh THẺ thật);
 * {@link #signTransaction}/{@link #authenticate} với operation giao dịch = PIN rồi SIGN_TRANSACTION (chứng minh CHỦ THẺ + ký giao dịch).
 * Thứ tự bắt buộc (FR-12): đọc thẻ -> tìm thẻ trong DB, kiểm trạng thái -> VERIFY_PIN -> phát challenge -> ký -> verify trên server.
 * PIN sai/khóa thì dừng, KHÔNG phát challenge, KHÔNG yêu cầu ký.
 */
public class CardAuthFlow {

    private final Supplier<CardService> cards;
    private final CardAuthService auth;

    /** Dùng CardManager.get().service() (reader đang chọn) và CardAuthService mặc định. */
    public CardAuthFlow() { this(() -> CardManager.get().service(), new CardAuthService()); }

    /** Dùng một CardService cố định (test / thẻ ảo). */
    public CardAuthFlow(CardService service) { this(() -> service, new CardAuthService()); }

    public CardAuthFlow(Supplier<CardService> cards, CardAuthService auth) {
        this.cards = cards;
        this.auth = auth;
    }

    /**
     * Xác thực THẺ (CARD_AUTH): nhập PIN rồi RSA. Khóa riêng RSA trên thẻ được bọc bằng MK nên chỉ giải mã được sau VERIFY_PIN
     * ({@link #verifyPinThenCardAuth}); sau đó thẻ ký challenge (RSASSA-PSS) và server verify. Chứng minh thẻ vật lý nắm khóa riêng
     * đã đăng ký + người cầm biết PIN. Xong thì hủy phiên PIN trên thẻ; PIN (char[]) bị xóa dù thành công hay lỗi.
     */
    public CardAuthResult authenticateCard(char[] pin) {
        try {
            Guard.requireAny(Permission.CARD_VERIFY, Permission.CARD_SELF);   // CARD_SELF: cư dân tự xác thực thẻ của mình (ResidentCardService kiểm đúng thẻ)
            CardService svc = cards.get();
            try {
                return pinThenRsa(svc, pin);
            } finally {
                svc.resetSessionQuietly();
            }
        } finally {
            if (pin != null) Arrays.fill(pin, '\0');
        }
    }

    /**
     * QUY TẮC: nhập PIN xong mới xác thực RSA. Thứ tự: đọc thẻ -> kiểm trạng thái chip + DB -> VERIFY_PIN (thẻ giải mã MK, DEK và khóa
     * riêng RSA) -> phát challenge -> SIGN_CHALLENGE (RSASSA-PSS) -> verify trên server. PIN sai/khóa: ném PIN_INVALID/PIN_BLOCKED,
     * chưa phát challenge nào. RSA thất bại: hủy phiên PIN trên thẻ ({@code resetSessionQuietly}) rồi ném lỗi để người gọi không đọc
     * được dữ liệu. Thành công: phiên PIN còn mở trên thẻ cho người gọi đọc/ghi dữ liệu (người gọi tự reset). Không xóa {@code pin}.
     */
    public CardAuthResult verifyPinThenCardAuth(char[] pin) {
        return pinThenRsa(cards.get(), pin);
    }

    /** Dạng tĩnh cho service dùng chung chip: PIN rồi RSA trên cùng {@code svc}. */
    public static CardAuthResult verifyPinThenCardAuth(CardService svc, char[] pin) {
        return new CardAuthFlow(() -> svc, new CardAuthService()).pinThenRsa(svc, pin);
    }

    private CardAuthResult pinThenRsa(CardService svc, char[] pin) {
        Ready r = prepare(svc);
        verifyPin(svc, r, pin);          // PIN sai/khóa: dừng, chưa có challenge nào
        try {
            return authenticateCardCore(svc, r);
        } catch (RuntimeException e) {
            svc.resetSessionQuietly();   // RSA lỗi: bỏ phiên PIN, không cho đọc dữ liệu
            throw e;
        }
    }

    /** Challenge–response RSA-PSS (CARD_AUTH) sau khi PIN đã được thẻ chấp nhận trên {@code svc}. */
    private CardAuthResult authenticateCardCore(CardService svc, Ready r) {
        Challenge ch = auth.issueChallenge(r.cardId, Operation.CARD_AUTH, r.key.keyId());
        boolean toVerify = false;
        try {
            byte[] payload = new CanonicalPayload().operation(Operation.CARD_AUTH).cardId(r.cardId).keyId(ch.keyId())
                    .challengeId(ch.challengeId()).nonce(ch.nonce()).timestampMillis(System.currentTimeMillis()).build();
            byte[] sig = svc.signChallenge(payload);
            toVerify = true;
            return auth.verifyChallenge(ch.challengeId(), payload, sig);
        } catch (AppException e) {
            if (!toVerify) cancelQuietly(ch);
            throw e;
        }
    }

    /**
     * Tương thích API cũ. {@link Operation#CARD_AUTH}: ủy quyền cho {@link #authenticateCard(char[])} (PIN rồi RSA-PSS).
     * Các operation khác (PAYMENT, PARCEL_HANDOVER, FACILITY_CHECKIN/OUT, TOPUP): xác thực CHỦ THẺ — VERIFY_PIN rồi ký challenge bằng
     * SIGN_TRANSACTION (thẻ chỉ cho ký khi đã đổi PIN mặc định; chưa đổi: PIN_CHANGE_REQUIRED) và verify trên server.
     */
    public CardAuthResult authenticate(Operation op, char[] pin) {
        try {
            Guard.require(Permission.CARD_VERIFY);
            if (op == null || op == Operation.CARD_PRESENCE) {
                throw new AppException(ErrorCode.VALIDATION_ERROR, "Operation không hợp lệ cho xác thực chủ thẻ.");
            }
            if (op == Operation.CARD_AUTH) {
                return authenticateCard(pin);
            }
            CardService svc = cards.get();
            try {
                Ready r = prepare(svc);
                verifyPin(svc, r, pin);
                Challenge ch = auth.issueChallenge(r.cardId, op, r.key.keyId());
                boolean toVerify = false;
                try {
                    byte[] payload = new CanonicalPayload().operation(op).cardId(r.cardId).keyId(ch.keyId())
                            .challengeId(ch.challengeId()).nonce(ch.nonce()).timestampMillis(System.currentTimeMillis()).build();
                    byte[] sig = svc.signTransaction(payload);
                    toVerify = true;
                    return auth.verifyChallenge(ch.challengeId(), payload, sig);
                } catch (AppException e) {
                    if (!toVerify) cancelQuietly(ch);
                    throw e;
                }
            } finally {
                svc.resetSessionQuietly();
            }
        } finally {
            if (pin != null) Arrays.fill(pin, '\0');
        }
    }

    /**
     * Chỉ kiểm tra thẻ HIỆN DIỆN và còn hiệu lực (không PIN, không chữ ký). Kết quả có operation CARD_PRESENCE
     * ({@link CardAuthResult#resultName()} = CARD_PRESENCE_CHECK): không khẳng định đã xác thực chủ thẻ.
     */
    public CardAuthResult presenceCheck() {
        Guard.require(Permission.CARD_VERIFY);
        CardService svc = cards.get();
        Ready r = prepare(svc);
        return auth.recordPresence(r.cardId, r.key.keyId());
    }

    /**
     * FR-13: PIN -> challenge -> ký payload giao dịch (SIGN_TRANSACTION) -> verify + lưu signature_record.
     * {@code payload} do người gọi dựng (transaction_id BẮT BUỘC, amount_minor/currency/merchant/reference theo nghiệp vụ);
     * hàm này điền operation, card_id, key_id, challenge_id, nonce, timestamp lên chính đối tượng đó rồi ký đúng
     * mảng byte canonical. Nếu payload đã có card_id thì phải trùng thẻ đang cắm (CARD_MISMATCH).
     */
    public SignedPayment signTransaction(Operation op, CanonicalPayload payload, char[] pin) {
        try {
            Guard.require(Permission.CARD_VERIFY);
            if (op == null || op == Operation.CARD_PRESENCE || op == Operation.CARD_AUTH) {
                throw new AppException(ErrorCode.VALIDATION_ERROR, "Operation không hợp lệ cho ký giao dịch.");
            }
            if (payload == null || payload.getTransactionId() == null) {
                throw new AppException(ErrorCode.VALIDATION_ERROR, "Payload giao dịch thiếu transaction_id.");
            }
            CardService svc = cards.get();
            try {
                Ready r = prepare(svc);
                if (payload.getCardId() != null && !payload.getCardId().equals(r.cardId)) {
                    throw new AppException(ErrorCode.CARD_MISMATCH, "Thẻ trong đầu đọc không phải thẻ của giao dịch này.");
                }
                verifyPin(svc, r, pin);
                Challenge ch = auth.issueChallenge(r.cardId, op, r.key.keyId());
                boolean toVerify = false;
                try {
                    payload.operation(op).cardId(r.cardId).keyId(ch.keyId()).challengeId(ch.challengeId())
                            .nonce(ch.nonce()).timestampMillis(System.currentTimeMillis());
                    byte[] bytes = payload.build();
                    byte[] sig = svc.signTransaction(bytes);
                    toVerify = true;
                    SignatureResult res = auth.verifyTransactionSignature(r.cardId, bytes, sig, payload.getTransactionId(), payload);
                    return new SignedPayment(res.signatureId(), res.cardId(), res.keyId(), res.transactionId(), op,
                            bytes, res.payloadHash(), sig, res.verifiedAt());
                } catch (AppException e) {
                    if (!toVerify) cancelQuietly(ch);
                    throw e;
                }
            } finally {
                svc.resetSessionQuietly();
            }
        } finally {
            if (pin != null) Arrays.fill(pin, '\0');
        }
    }

    // ------------------------------------------------------------------------------ nội bộ

    private record Ready(UUID cardId, CardInfo info, KeyInfo key) {}

    /** Đọc thẻ, kiểm trạng thái trên chip + DB. Không gửi PIN. */
    private Ready prepare(CardService svc) {
        CardInfo info = svc.getCardInfo();
        if (info.isBlank()) throw new AppException(ErrorCode.CARD_ERROR, "Thẻ chưa được cá thể hóa.");
        if (info.state() == com.smartresident.card.Apdu.STATE_BLOCKED) throw new AppException(ErrorCode.CARD_BLOCKED);
        if (info.state() != com.smartresident.card.Apdu.STATE_ACTIVE) {
            throw new AppException(ErrorCode.INVALID_STATE, "Thẻ chưa được kích hoạt (cần đổi PIN lần đầu / kích hoạt).");
        }
        KeyInfo key = svc.getKeyInfo();
        auth.ensureCardUsable(info.cardId(), key.keyId());   // DB: thẻ ACTIVE (BLOCKED/REVOKED bị từ chối), key khớp
        return new Ready(info.cardId(), info, key);
    }

    private void verifyPin(CardService svc, Ready r, char[] pin) {
        if (r.info.pinTriesLeft() <= 0) throw new AppException(ErrorCode.PIN_BLOCKED);
        try {
            svc.verifyPin(pin);
        } catch (AppException e) {
            if (e.code() == ErrorCode.PIN_INVALID || e.code() == ErrorCode.PIN_BLOCKED) {
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("errorCode", e.code().name());
                d.put("retriesLeft", e.retriesLeft());
                Audit.log("CARD_PIN_FAILED", "CARD", r.cardId.toString(), Audit.DENIED, d);
            }
            throw e;   // PIN sai/khóa: dừng, không yêu cầu ký
        }
    }

    private void cancelQuietly(Challenge ch) {
        try { auth.cancelChallenge(ch.challengeId()); } catch (RuntimeException ignored) { /* best effort */ }
    }
}
