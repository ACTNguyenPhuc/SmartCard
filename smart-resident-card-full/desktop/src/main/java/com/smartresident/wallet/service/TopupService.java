package com.smartresident.wallet.service;

import com.smartresident.admin.ConfigService;
import com.smartresident.audit.Audit;
import com.smartresident.cardauth.CardAuthFlow;
import com.smartresident.cardauth.CardAuthService;
import com.smartresident.cardauth.Challenge;
import com.smartresident.cardauth.SignatureResult;
import com.smartresident.cardauth.SignedPayment;
import com.smartresident.crypto.CanonicalPayload;
import com.smartresident.crypto.Operation;
import com.smartresident.db.Db;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.security.Session;
import com.smartresident.wallet.model.Money;
import com.smartresident.wallet.model.Receipt;
import com.smartresident.wallet.model.TopupRequest;
import com.smartresident.wallet.model.TopupResult;
import com.smartresident.wallet.model.TransactionRow;
import com.smartresident.wallet.model.WalletRow;
import com.smartresident.wallet.repo.Sql;
import com.smartresident.wallet.repo.TransactionRepository;
import com.smartresident.wallet.repo.WalletRepository;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Nạp tiền ví (FR-18). WALLET_TOPUP + <b>xác thực chủ thẻ: PIN + chữ ký RSA của thẻ</b> (giống thanh toán, operation {@code TOPUP}):
 * <ol>
 *   <li>{@link #createTopupRequest}: kiểm ví/thẻ, dựng payload ký từ CHÍNH dữ liệu sẽ ghi sổ (ví, số tiền, tiền tệ, phương thức);</li>
 *   <li>{@link #confirmTopup(TopupRequest, char[])}: PIN -> SIGN_TRANSACTION trên thẻ -> verify + lưu signature_record -> ghi sổ trong
 *       MỘT transaction (khóa ví, TOPUP CREDIT kèm signature_id, cập nhật số dư, audit).</li>
 * </ol>
 * Không có chữ ký hợp lệ thì KHÔNG ghi sổ (không có đường nạp tiền không cần thẻ). Cùng idempotencyKey -> trả kết quả cũ
 * (duplicate=true), không nạp hai lần và không cần ký lại.
 */
public class TopupService {

    public static final String DEFAULT_METHOD = "Tiền mặt tại quầy";
    /** Mã dịch vụ trong payload (tag 0A). */
    public static final String SERVICE_ID = "TOPUP";
    private static final long DEFAULT_MAX = 50_000_000L;
    private static final int REQUEST_TTL_SECONDS = 300;

    private final Supplier<CardAuthFlow> flow;
    private final CardAuthService auth = new CardAuthService();

    public TopupService() { this(CardAuthFlow::new); }

    public TopupService(Supplier<CardAuthFlow> flow) { this.flow = flow; }

    /** Khóa idempotency mới cho một lần mở hộp thoại nạp tiền. */
    public static String newIdempotencyKey() { return "TOPUP-" + UUID.randomUUID(); }

    // ---- bước 1: yêu cầu ------------------------------------------------------------------------

    /** @param idempotencyKey bắt buộc (tối đa 100 ký tự). */
    public TopupRequest createTopupRequest(UUID walletId, BigDecimal amount, String method, String idempotencyKey) {
        Guard.require(Permission.WALLET_TOPUP);
        if (Sql.blank(idempotencyKey) || idempotencyKey.length() > 100) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Thiếu khóa chống trùng (idempotencyKey, tối đa 100 ký tự).");
        }
        String m = Sql.blank(method) ? DEFAULT_METHOD : method.trim();
        if (m.length() > 30) throw new AppException(ErrorCode.VALIDATION_ERROR, "Phương thức nạp tối đa 30 ký tự.");
        if (m.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > CanonicalPayload.REFERENCE_MAX) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Phương thức nạp quá dài (tối đa " + CanonicalPayload.REFERENCE_MAX + " byte UTF-8).");
        }
        String key = idempotencyKey.trim();

        record Pre(WalletRow wallet, BigDecimal amount, UUID cardId, UUID keyId, String cardNumber) {}
        Pre pre = Db.tx(c -> {
            WalletRow w = WalletService.require(c, walletId, false);
            BigDecimal amt = Money.normalize(amount, w.currency());
            checkLimit(c, w, amt);
            if (!w.active()) {
                throw new AppException(ErrorCode.INVALID_STATE, "Ví " + w.walletCode() + " không ở trạng thái ACTIVE (" + w.status() + ").");
            }
            UUID cardId = null, keyId = null;
            String number = null, cardStatus = null;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT card_id, card_number, status FROM resident_card WHERE resident_id = ? ORDER BY CASE status WHEN 'ACTIVE' THEN 0 "
                            + "WHEN 'BLOCKED' THEN 1 WHEN 'REVOKED' THEN 2 ELSE 3 END, created_at DESC LIMIT 1")) {
                ps.setObject(1, w.residentId());
                try (ResultSet r = ps.executeQuery()) {
                    if (r.next()) { cardId = Sql.uuid(r, 1); number = r.getString(2); cardStatus = r.getString(3); }
                }
            }
            if (cardStatus == null) {
                throw new AppException(ErrorCode.INVALID_STATE, "Chủ ví chưa có thẻ nên không thể xác nhận nạp tiền (cần PIN + chữ ký của thẻ).");
            }
            if ("BLOCKED".equals(cardStatus)) throw new AppException(ErrorCode.CARD_BLOCKED, "Thẻ của chủ ví đang bị khóa. Không thể nạp tiền.");
            if ("REVOKED".equals(cardStatus)) throw new AppException(ErrorCode.CARD_REVOKED, "Thẻ của chủ ví đã bị thu hồi. Không thể nạp tiền.");
            if (!"ACTIVE".equals(cardStatus)) throw new AppException(ErrorCode.INVALID_STATE, "Thẻ của chủ ví chưa ACTIVE (" + cardStatus + ").");
            try (PreparedStatement ps = c.prepareStatement("SELECT key_id FROM card_key WHERE card_id = ? AND status = 'ACTIVE'")) {
                ps.setObject(1, cardId);
                try (ResultSet r = ps.executeQuery()) { if (r.next()) keyId = Sql.uuid(r, 1); }
            }
            if (keyId == null) throw new AppException(ErrorCode.INVALID_STATE, "Thẻ không có khóa số ACTIVE.");
            return new Pre(w, amt, cardId, keyId, number);
        });

        UUID txId = UUID.randomUUID();
        long minor = Money.toMinor(pre.amount(), pre.wallet().currency());
        Challenge ch = auth.issueChallenge(pre.cardId(), Operation.TOPUP, pre.keyId());
        byte[] payload = new CanonicalPayload().operation(Operation.TOPUP).cardId(pre.cardId()).keyId(pre.keyId())
                .challengeId(ch.challengeId()).nonce(ch.nonce()).timestampMillis(System.currentTimeMillis())
                .transactionId(txId).amountMinor(minor).currency(pre.wallet().currency()).merchantOrServiceId(SERVICE_ID)
                .reference(m).build();
        return new TopupRequest(txId, key, pre.wallet().walletId(), pre.wallet().walletCode(), pre.wallet().residentId(),
                pre.wallet().residentName(), pre.cardId(), pre.keyId(), pre.cardNumber(), m, pre.amount(), minor,
                pre.wallet().currency(), ch.challengeId(), payload, Instant.now().plusSeconds(REQUEST_TTL_SECONDS));
    }

    // ---- bước 2: xác nhận -----------------------------------------------------------------------

    /** Thẻ thật/ảo: PIN -> CardAuthFlow.signTransaction -> ghi sổ. Chạy ở thread nền. PIN bị xóa sau khi dùng. */
    public TopupResult confirmTopup(TopupRequest req, char[] pin) {
        try {
            Guard.require(Permission.WALLET_TOPUP);
            if (req == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Thiếu yêu cầu nạp tiền.");
            TopupResult dup = duplicate(req);
            if (dup != null) return dup;
            checkNotExpired(req);
            cancelQuietly(req.challengeId());   // flow tự phát challenge mới cho cùng nội dung nghiệp vụ
            SignedPayment sp;
            try {
                sp = flow.get().signTransaction(Operation.TOPUP, expected(req), pin);
            } catch (AppException e) {
                auditRejected(req, e.code().name());
                throw e;
            }
            return finish(req, sp.payload(), sp.signatureId());
        } finally {
            if (pin != null) Arrays.fill(pin, '\0');
        }
    }

    /**
     * Đường ký ngoài (test/JCA): {@code signature} là chữ ký RSA SHA256withRSA trên đúng {@code signedPayload}. Payload bị sửa
     * (vd đổi số tiền) hoặc chữ ký sai -> ném lỗi, không ghi sổ.
     */
    public TopupResult confirmTopup(TopupRequest req, byte[] signedPayload, byte[] signature) {
        Guard.require(Permission.WALLET_TOPUP);
        if (req == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Thiếu yêu cầu nạp tiền.");
        if (signedPayload == null || signature == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Thiếu payload hoặc chữ ký.");
        TopupResult dup = duplicate(req);
        if (dup != null) return dup;
        checkNotExpired(req);
        SignatureResult sr;
        try {
            sr = auth.verifyTransactionSignature(req.cardId(), signedPayload, signature, req.transactionId(), expected(req));
        } catch (AppException e) {
            auditRejected(req, e.code().name());
            throw e;
        }
        return finish(req, signedPayload, sr.signatureId());
    }

    // ---- ghi sổ ---------------------------------------------------------------------------------

    private TopupResult finish(TopupRequest req, byte[] signed, UUID signatureId) {
        String mismatch = mismatch(req, signed);
        if (mismatch != null) {
            auditRejected(req, "PAYLOAD_MISMATCH");
            throw new AppException(ErrorCode.SIGNATURE_INVALID, "Nội dung đã ký không khớp giao dịch nạp tiền (" + mismatch + ").");
        }
        try {
            return Db.tx(c -> ledger(c, req, signatureId));
        } catch (AppException e) {
            Audit.log("WALLET_TOPUP_FAILED", "WALLET", req.walletCode(), Audit.FAILURE, Sql.details("amount", req.amount(), "reason", e.code().name()));
            throw e;
        } catch (RuntimeException e) {
            Audit.log("WALLET_TOPUP_FAILED", "WALLET", req.walletCode(), Audit.FAILURE, Sql.details("amount", req.amount(), "reason", e.getClass().getSimpleName()));
            throw new AppException(ErrorCode.TRANSACTION_FAILED, ErrorCode.TRANSACTION_FAILED.defaultMessage(), e);
        }
    }

    private TopupResult ledger(Connection c, TopupRequest req, UUID signatureId) throws SQLException {
        WalletRow w = WalletService.require(c, req.walletId(), true);   // khóa ví trước: tuần tự hóa và chặn double-click
        TransactionRow old = TransactionRepository.findByKey(c, req.idempotencyKey());
        if (old != null) return sameOrConflict(old, req);
        checkLimit(c, w, req.amount());
        if (!w.active()) {
            throw new AppException(ErrorCode.INVALID_STATE, "Ví " + w.walletCode() + " không ở trạng thái ACTIVE (" + w.status() + ").");
        }
        String problem = cardProblem(c, req, w);
        if (problem != null) throw new AppException(ErrorCode.INVALID_STATE, "Không thể nạp tiền: " + problem + ".");
        BigDecimal after = w.balance().add(req.amount());
        Session s = Session.current();
        TransactionRow tx = TransactionRepository.insert(c, req.transactionId(), null, req.walletId(), "TOPUP", "CREDIT", "APPROVED",
                req.amount(), after, req.idempotencyKey(), null, signatureId, req.cardId(), null, req.method(), null, null,
                s == null ? null : s.userId());
        WalletRepository.setBalance(c, req.walletId(), after);
        Audit.logCritical(c, "WALLET_TOPUP", "WALLET", w.walletCode(), Audit.SUCCESS,
                Sql.details("txCode", tx.txCode(), "amount", req.amount(), "currency", w.currency(), "method", req.method(),
                        "card", req.cardNumber(), "signatureId", signatureId == null ? null : signatureId.toString(), "balanceAfter", after));
        return new TopupResult(tx, after, false, receipt(tx, s == null ? null : s.fullName()));
    }

    private static void checkLimit(Connection c, WalletRow w, BigDecimal amt) throws SQLException {
        long max = DEFAULT_MAX;
        String maxRaw = ConfigService.read(c, "wallet.max_topup_amount");
        try { if (maxRaw != null) max = Long.parseLong(maxRaw.trim()); } catch (NumberFormatException ignored) { /* mặc định */ }
        if (max > 0 && amt.compareTo(BigDecimal.valueOf(max)) > 0) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Số tiền nạp vượt hạn mức " + Money.format(BigDecimal.valueOf(max), w.currency()) + " mỗi giao dịch.");
        }
    }

    /** Thẻ phải còn ACTIVE, đúng chủ ví, key ACTIVE tại thời điểm ghi sổ; trả lý do hoặc null. */
    private static String cardProblem(Connection c, TopupRequest req, WalletRow w) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT rc.status, rc.resident_id, k.status FROM resident_card rc LEFT JOIN card_key k ON k.key_id = ? AND k.card_id = rc.card_id "
                        + "WHERE rc.card_id = ?")) {
            ps.setObject(1, req.keyId());
            ps.setObject(2, req.cardId());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return "không tìm thấy thẻ";
                if (!"ACTIVE".equals(rs.getString(1))) return "thẻ " + rs.getString(1);
                if (!w.residentId().equals(Sql.uuid(rs, 2))) return "thẻ không thuộc chủ ví";
                if (!"ACTIVE".equals(rs.getString(3))) return "khóa số của thẻ không còn hiệu lực";
            }
        }
        return null;
    }

    // ---- nội bộ ---------------------------------------------------------------------------------

    private TopupResult duplicate(TopupRequest req) {
        return Db.tx(c -> {
            TransactionRow old = TransactionRepository.findByKey(c, req.idempotencyKey());
            return old == null ? null : sameOrConflict(old, req);
        });
    }

    private static TopupResult sameOrConflict(TransactionRow old, TopupRequest req) {
        if (!old.walletId().equals(req.walletId()) || !"TOPUP".equals(old.type()) || old.amount().compareTo(req.amount()) != 0) {
            throw new AppException(ErrorCode.CONFLICT, "Khóa chống trùng này đã được dùng cho một giao dịch khác.");
        }
        return new TopupResult(old, old.balanceAfter(), true, receipt(old, null));
    }

    private static void checkNotExpired(TopupRequest req) {
        if (req.expired()) throw new AppException(ErrorCode.VALIDATION_ERROR, "Yêu cầu nạp tiền đã hết hạn. Vui lòng thử lại.");
    }

    private void cancelQuietly(UUID challengeId) {
        try { if (challengeId != null) auth.cancelChallenge(challengeId); } catch (RuntimeException ignored) { /* best effort */ }
    }

    private static void auditRejected(TopupRequest req, String reason) {
        Audit.log("WALLET_TOPUP_REJECTED", "WALLET", req.walletCode(), Audit.DENIED,
                Sql.details("amount", req.amount(), "card", req.cardNumber(), "reason", reason));
    }

    /** Payload mong đợi (trường nghiệp vụ) — cùng nguồn với dữ liệu ghi sổ. */
    private static CanonicalPayload expected(TopupRequest req) {
        return new CanonicalPayload().operation(Operation.TOPUP).cardId(req.cardId()).keyId(req.keyId())
                .transactionId(req.transactionId()).amountMinor(req.amountMinor()).currency(req.currency())
                .merchantOrServiceId(SERVICE_ID).reference(req.method());
    }

    private static String mismatch(TopupRequest req, byte[] signed) {
        CanonicalPayload p;
        try { p = CanonicalPayload.parse(signed); } catch (AppException e) { return "payload không hợp lệ"; }
        if (p.getOperation() != Operation.TOPUP) return "operation";
        if (!req.transactionId().equals(p.getTransactionId())) return "transaction_id";
        if (!req.cardId().equals(p.getCardId())) return "card_id";
        if (p.getAmountMinor() == null || p.getAmountMinor() != req.amountMinor()) return "số tiền";
        if (!req.currency().equals(p.getCurrency())) return "tiền tệ";
        if (!SERVICE_ID.equals(p.getMerchantString())) return "dịch vụ";
        if (!req.method().equals(p.getReference())) return "phương thức";
        return null;
    }

    static Receipt receipt(TransactionRow t, String operator) {
        return new Receipt(t.txCode(), t.time(), t.type(), t.status(), t.walletCode(), t.residentName(), t.amount(), t.direction(),
                t.balanceAfter(), t.currency(), t.method(), t.note(), operator != null ? operator : t.createdBy());
    }
}
