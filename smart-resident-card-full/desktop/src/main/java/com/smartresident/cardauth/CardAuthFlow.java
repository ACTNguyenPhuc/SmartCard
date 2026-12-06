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
 * <p>Thứ tự bắt buộc (FR-12): đọc thẻ -> tìm thẻ trong DB, kiểm trạng thái -> VERIFY_PIN -> phát challenge ->
 * SIGN_CHALLENGE -> verify trên server. PIN sai/khóa thì dừng, KHÔNG yêu cầu ký.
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

    /** Xác thực chủ thẻ: PIN + chữ ký số (CARD_AUTHENTICATED có hạn ngắn cho operation đã nêu). */
    public CardAuthResult authenticate(Operation op, char[] pin) {
        try {
            Guard.require(Permission.CARD_VERIFY);
            if (op == null || op == Operation.CARD_PRESENCE) {
                throw new AppException(ErrorCode.VALIDATION_ERROR, "Operation không hợp lệ cho xác thực chủ thẻ.");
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
                    byte[] sig = svc.signChallenge(payload);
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
