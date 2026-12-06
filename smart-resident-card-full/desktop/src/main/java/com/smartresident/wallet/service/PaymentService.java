package com.smartresident.wallet.service;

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
import com.smartresident.wallet.model.PaymentDisplay;
import com.smartresident.wallet.model.PaymentRequest;
import com.smartresident.wallet.model.PaymentResult;
import com.smartresident.wallet.model.TransactionRow;
import com.smartresident.wallet.model.WalletRow;
import com.smartresident.wallet.repo.Sql;
import com.smartresident.wallet.repo.TransactionRepository;
import com.smartresident.wallet.repo.WalletRepository;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Thanh toán bằng thẻ (FR-19, đặc tả 5.3). WALLET_PAY.
 *
 * <ol>
 *   <li>{@link #createPaymentRequest}: kiểm ví/thẻ, cấp transaction_id + mã GD, dựng payload ký từ CHÍNH dữ liệu sẽ ghi sổ;
 *       {@link #display} cho UI hiển thị merchant/nội dung/số tiền trước khi ký.</li>
 *   <li>{@link #confirmPayment(PaymentRequest, char[])}: PIN -> SIGN_TRANSACTION trên thẻ -> verify + lưu signature_record
 *       -> ghi sổ trong MỘT transaction (khóa ví, kiểm số dư, DEBIT + cập nhật balance, audit).</li>
 * </ol>
 * Kết quả: APPROVED (đã commit) | DECLINED (không đủ số dư/ví không hoạt động; sổ ghi DECLINED, số dư không đổi) |
 * REJECTED (chữ ký/khóa/thẻ không hợp lệ; sổ ghi REJECTED, số dư không đổi). Lỗi hạ tầng giữa chừng -> rollback toàn bộ và
 * ném AppException(TRANSACTION_FAILED) (không bao giờ báo thành công khi chưa commit). Cùng idempotencyKey -> trả kết quả gốc
 * (duplicate=true), không trừ tiền lần hai và không cần ký lại. Lưu ý: DECLINED/REJECTED cũng giữ khóa idempotency; thử lại
 * thanh toán khác phải dùng yêu cầu/khóa mới. Cấu hình wallet.payment_requires_signature hiện KHÔNG được nới lỏng (luôn cần chữ ký).
 */
public class PaymentService {

    /** Hook chỉ dùng cho test (AT-18): được gọi trong transaction ghi sổ tại các giai đoạn AFTER_LEDGER_INSERT / AFTER_BALANCE_UPDATE. */
    @FunctionalInterface
    public interface FaultHook { void at(String stage) throws SQLException; }

    private static volatile FaultHook faultHook;

    public static void setFaultHook(FaultHook hook) { faultHook = hook; }

    private static void fault(String stage) throws SQLException {
        FaultHook h = faultHook;
        if (h != null) h.at(stage);
    }

    private static final int REQUEST_TTL_SECONDS = 300;
    private static final Set<ErrorCode> CARD_REJECTIONS = Set.of(ErrorCode.SIGNATURE_INVALID, ErrorCode.CARD_BLOCKED,
            ErrorCode.CARD_REVOKED, ErrorCode.REPLAY_DETECTED, ErrorCode.INVALID_STATE);
    private static final Set<ErrorCode> EXTERNAL_REJECTIONS = Set.of(ErrorCode.SIGNATURE_INVALID, ErrorCode.CARD_BLOCKED,
            ErrorCode.CARD_REVOKED, ErrorCode.REPLAY_DETECTED, ErrorCode.INVALID_STATE, ErrorCode.CHALLENGE_EXPIRED,
            ErrorCode.CARD_MISMATCH);

    private final Supplier<CardAuthFlow> flow;
    private final CardAuthService auth = new CardAuthService();

    public PaymentService() { this(CardAuthFlow::new); }

    public PaymentService(Supplier<CardAuthFlow> flow) { this.flow = flow; }

    public static String newIdempotencyKey() { return "PAY-" + UUID.randomUUID(); }

    // ---- bước 1: yêu cầu ------------------------------------------------------------------------

    /**
     * @param merchantRef  mã merchant/dịch vụ (vào payload tag 0A, UTF-8 tối đa 32 byte)
     * @param description  nội dung (lưu đầy đủ ở ledger.note; 48 byte UTF-8 đầu vào payload tag 0B và ledger.reference_id)
     */
    public PaymentRequest createPaymentRequest(UUID walletId, String merchantRef, String merchantName, String description,
                                               BigDecimal amount, String idempotencyKey) {
        Guard.require(Permission.WALLET_PAY);
        if (Sql.blank(idempotencyKey) || idempotencyKey.length() > 100) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Thiếu khóa chống trùng (idempotencyKey, tối đa 100 ký tự).");
        }
        if (Sql.blank(merchantRef)) throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng nhập mã merchant/dịch vụ.");
        if (Sql.blank(merchantName) || merchantName.trim().length() > 100) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Tên merchant/dịch vụ bắt buộc, tối đa 100 ký tự.");
        }
        if (Sql.blank(description) || description.trim().length() > 200) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Nội dung thanh toán bắt buộc, tối đa 200 ký tự.");
        }
        String mref = merchantRef.trim();
        int mlen = mref.getBytes(StandardCharsets.UTF_8).length;
        if (mlen > 32) throw new AppException(ErrorCode.VALIDATION_ERROR, "Mã merchant/dịch vụ tối đa 32 byte.");
        if (mlen == 16) mref = mref + "~";   // 16 byte bị nhầm với UUID trong payload; chuẩn hóa dùng cho cả ký lẫn ghi sổ
        String desc = description.trim();
        String reference = truncateUtf8(desc, CanonicalPayload.REFERENCE_MAX);
        String key = idempotencyKey.trim();
        String mname = merchantName.trim();
        String mrefFinal = mref;

        record Pre(WalletRow wallet, UUID cardId, UUID keyId, String cardNumber, BigDecimal amount, String txCode) {}
        Pre pre = Db.tx(c -> {
            WalletRow w = WalletService.require(c, walletId, false);
            if (!w.active()) throw new AppException(ErrorCode.INVALID_STATE, "Ví " + w.walletCode() + " không ở trạng thái ACTIVE (" + w.status() + ").");
            BigDecimal amt = Money.normalize(amount, w.currency());
            Money.toMinor(amt, w.currency());
            String rs = null;
            try (PreparedStatement ps = c.prepareStatement("SELECT status FROM resident WHERE resident_id = ?")) {
                ps.setObject(1, w.residentId());
                try (ResultSet r = ps.executeQuery()) { if (r.next()) rs = r.getString(1); }
            }
            if (!"ACTIVE".equals(rs)) throw new AppException(ErrorCode.INVALID_STATE, "Chủ ví " + w.residentName() + " không ở trạng thái ACTIVE.");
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
            if (cardStatus == null) throw new AppException(ErrorCode.INVALID_STATE, "Chủ ví chưa có thẻ để thanh toán.");
            if ("BLOCKED".equals(cardStatus)) throw new AppException(ErrorCode.CARD_BLOCKED, "Thẻ của chủ ví đang bị khóa. Không thể thanh toán.");
            if ("REVOKED".equals(cardStatus)) throw new AppException(ErrorCode.CARD_REVOKED, "Thẻ của chủ ví đã bị thu hồi. Không thể thanh toán.");
            if (!"ACTIVE".equals(cardStatus)) throw new AppException(ErrorCode.INVALID_STATE, "Thẻ của chủ ví chưa ACTIVE (" + cardStatus + ").");
            try (PreparedStatement ps = c.prepareStatement("SELECT key_id FROM card_key WHERE card_id = ? AND status = 'ACTIVE'")) {
                ps.setObject(1, cardId);
                try (ResultSet r = ps.executeQuery()) { if (r.next()) keyId = Sql.uuid(r, 1); }
            }
            if (keyId == null) throw new AppException(ErrorCode.INVALID_STATE, "Thẻ không có khóa số ACTIVE.");
            return new Pre(w, cardId, keyId, number, amt, TransactionRepository.nextTxCode(c));
        });

        UUID txId = UUID.randomUUID();
        long minor = Money.toMinor(pre.amount(), pre.wallet().currency());
        Challenge ch = auth.issueChallenge(pre.cardId(), Operation.PAYMENT, pre.keyId());
        byte[] payload = new CanonicalPayload().operation(Operation.PAYMENT).cardId(pre.cardId()).keyId(pre.keyId())
                .challengeId(ch.challengeId()).nonce(ch.nonce()).timestampMillis(System.currentTimeMillis())
                .transactionId(txId).amountMinor(minor).currency(pre.wallet().currency()).merchantOrServiceId(mrefFinal)
                .reference(reference).build();
        Instant now = Instant.now();
        return new PaymentRequest(txId, pre.txCode(), key, pre.wallet().walletId(), pre.wallet().walletCode(), pre.wallet().residentId(),
                pre.wallet().residentName(), pre.cardId(), pre.keyId(), pre.cardNumber(), mrefFinal, mname, desc, reference, pre.amount(),
                minor, pre.wallet().currency(), ch.challengeId(), payload, now, now.plusSeconds(REQUEST_TTL_SECONDS));
    }

    /** Dữ liệu hộp thoại "Xác nhận giao dịch trước khi ký" (số dư hiện tại đọc mới từ DB). */
    public PaymentDisplay display(PaymentRequest req) {
        Guard.require(Permission.WALLET_PAY);
        if (req == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Thiếu yêu cầu thanh toán.");
        WalletRow w = Db.tx(c -> WalletService.require(c, req.walletId(), false));
        BigDecimal after = w.balance().subtract(req.amount());
        return new PaymentDisplay(req.txCode(), req.merchantName(), req.merchantRef(), req.description(), req.amount(),
                Money.format(req.amount(), req.currency()), req.currency(), req.cardNumber(), req.residentName(), req.walletCode(),
                w.balance(), after.signum() >= 0 ? after : w.balance(), after.signum() >= 0, sha256Hex(req.payloadToSign()));
    }

    /** Kết quả đã ghi sổ của một idempotencyKey, hoặc null nếu chưa có. */
    public PaymentResult lookup(String idempotencyKey) {
        Guard.requireAny(Permission.WALLET_PAY, Permission.WALLET_VIEW);
        if (Sql.blank(idempotencyKey)) return null;
        return Db.tx(c -> {
            TransactionRow t = TransactionRepository.findByKey(c, idempotencyKey.trim());
            return t == null ? null : toResult(t, true, "Giao dịch đã được xử lý trước đó (" + t.txCode() + ").");
        });
    }

    // ---- bước 2: xác nhận -----------------------------------------------------------------------

    /** Thẻ thật/ảo: PIN -> CardAuthFlow.signTransaction -> ghi sổ. Chạy ở thread nền. PIN bị xóa sau khi dùng. */
    public PaymentResult confirmPayment(PaymentRequest req, char[] pin) {
        try {
            Guard.require(Permission.WALLET_PAY);
            requireRequest(req);
            PaymentResult dup = duplicate(req);
            if (dup != null) return dup;
            checkNotExpired(req);
            cancelQuietly(req.challengeId());   // flow tự phát challenge mới cho cùng nội dung nghiệp vụ
            SignedPayment sp;
            try {
                sp = flow.get().signTransaction(Operation.PAYMENT, expected(req), pin);
            } catch (AppException e) {
                if (CARD_REJECTIONS.contains(e.code())) return recordRejected(req, null, e.code().name(), e.getMessage());
                throw e;
            }
            return finish(req, sp.payload(), sp.signatureId());
        } finally {
            if (pin != null) Arrays.fill(pin, '\0');
        }
    }

    /**
     * Đường ký ngoài (test/JCA): {@code signedPayload} là payload do bên ký nhận (thường chính {@link PaymentRequest#payloadToSign()}),
     * {@code signature} là chữ ký DER SHA256withECDSA trên đúng payload đó. Payload bị sửa (vd đổi số tiền) hoặc chữ ký sai
     * -> REJECTED, không ghi nợ.
     */
    public PaymentResult confirmPayment(PaymentRequest req, byte[] signedPayload, byte[] signature) {
        Guard.require(Permission.WALLET_PAY);
        requireRequest(req);
        if (signedPayload == null || signature == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Thiếu payload hoặc chữ ký.");
        PaymentResult dup = duplicate(req);
        if (dup != null) return dup;
        checkNotExpired(req);
        SignatureResult sr;
        try {
            sr = auth.verifyTransactionSignature(req.cardId(), signedPayload, signature, req.transactionId(), expected(req));
        } catch (AppException e) {
            if (EXTERNAL_REJECTIONS.contains(e.code())) return recordRejected(req, null, e.code().name(), e.getMessage());
            throw e;
        }
        return finish(req, signedPayload, sr.signatureId());
    }

    // ---- ghi sổ ---------------------------------------------------------------------------------

    private PaymentResult finish(PaymentRequest req, byte[] signedPayload, UUID signatureId) {
        // AT-09: nội dung đã ký phải khớp từng trường với dữ liệu sẽ ghi sổ
        String mismatch = mismatch(req, signedPayload);
        if (mismatch != null) return recordRejected(req, signatureId, "PAYLOAD_MISMATCH", "Nội dung đã ký không khớp giao dịch (" + mismatch + ").");
        try {
            return Db.tx(c -> ledger(c, req, signatureId));
        } catch (AppException e) {
            audit(req, "PAYMENT_FAILED", Audit.FAILURE, e.code().name());
            throw e;
        } catch (RuntimeException e) {
            audit(req, "PAYMENT_FAILED", Audit.FAILURE, e.getClass().getSimpleName());
            throw new AppException(ErrorCode.TRANSACTION_FAILED, ErrorCode.TRANSACTION_FAILED.defaultMessage(), e);
        }
    }

    private PaymentResult ledger(Connection c, PaymentRequest req, UUID signatureId) throws SQLException {
        WalletRow w = WalletService.require(c, req.walletId(), true);          // khóa ví
        TransactionRow old = TransactionRepository.findByKey(c, req.idempotencyKey());
        if (old != null) return sameOrConflict(old, req);
        Session s = Session.current();
        UUID by = s == null ? null : s.userId();
        String reject = cardProblem(c, req, w);
        if (reject != null) {
            TransactionRow t = insertRow(c, req, "REJECTED", w.balance(), signatureId, by);
            Audit.logCritical(c, "PAYMENT_REJECTED", "WALLET", w.walletCode(), Audit.DENIED,
                    Sql.details("txCode", t.txCode(), "amount", req.amount(), "reason", reject));
            return toResult(t, false, "Thanh toán bị từ chối: " + reject);
        }
        if (!w.active()) {
            TransactionRow t = insertRow(c, req, "DECLINED", w.balance(), signatureId, by);
            Audit.logCritical(c, "PAYMENT_DECLINED", "WALLET", w.walletCode(), Audit.DENIED,
                    Sql.details("txCode", t.txCode(), "amount", req.amount(), "reason", "WALLET_" + w.status()));
            return toResult(t, false, "Ví không ở trạng thái ACTIVE (" + w.status() + ").");
        }
        if (w.balance().compareTo(req.amount()) < 0) {
            TransactionRow t = insertRow(c, req, "DECLINED", w.balance(), signatureId, by);
            Audit.logCritical(c, "PAYMENT_DECLINED", "WALLET", w.walletCode(), Audit.DENIED,
                    Sql.details("txCode", t.txCode(), "amount", req.amount(), "reason", "INSUFFICIENT_BALANCE", "balance", w.balance()));
            return toResult(t, false, "Số dư không đủ (cần " + Money.format(req.amount(), req.currency()) + ", hiện có "
                    + Money.format(w.balance(), req.currency()) + ").");
        }
        BigDecimal after = w.balance().subtract(req.amount());
        TransactionRow t = insertRow(c, req, "APPROVED", after, signatureId, by);
        fault("AFTER_LEDGER_INSERT");
        WalletRepository.setBalance(c, w.walletId(), after);
        fault("AFTER_BALANCE_UPDATE");
        Audit.logCritical(c, "PAYMENT_APPROVED", "WALLET", w.walletCode(), Audit.SUCCESS,
                Sql.details("txCode", t.txCode(), "amount", req.amount(), "currency", req.currency(), "merchant", req.merchantRef(),
                        "card", req.cardNumber(), "signatureId", signatureId == null ? null : signatureId.toString(), "balanceAfter", after));
        return toResult(t, false, "Thanh toán thành công " + Money.format(req.amount(), req.currency()) + ".");
    }

    private PaymentResult recordRejected(PaymentRequest req, UUID signatureId, String code, String message) {
        try {
            return Db.tx(c -> {
                WalletRow w = WalletService.require(c, req.walletId(), true);
                TransactionRow old = TransactionRepository.findByKey(c, req.idempotencyKey());
                if (old != null) return sameOrConflict(old, req);
                UUID sig = signatureId != null ? signatureId : latestSignature(c, req.transactionId());
                Session s = Session.current();
                TransactionRow t = insertRow(c, req, "REJECTED", w.balance(), sig, s == null ? null : s.userId());
                Audit.logCritical(c, "PAYMENT_REJECTED", "WALLET", w.walletCode(), Audit.DENIED,
                        Sql.details("txCode", t.txCode(), "amount", req.amount(), "reason", code));
                return toResult(t, false, "Thanh toán bị từ chối: " + message);
            });
        } catch (RuntimeException e) {
            if (e instanceof AppException ae) throw ae;
            throw new AppException(ErrorCode.TRANSACTION_FAILED, ErrorCode.TRANSACTION_FAILED.defaultMessage(), e);
        }
    }

    private static TransactionRow insertRow(Connection c, PaymentRequest req, String status, BigDecimal balanceAfter,
                                            UUID signatureId, UUID by) throws SQLException {
        return TransactionRepository.insert(c, req.transactionId(), req.txCode(), req.walletId(), "PAYMENT", "DEBIT", status,
                req.amount(), balanceAfter, req.idempotencyKey(), req.reference(), signatureId, req.cardId(), req.merchantRef(),
                null, req.description(), null, by);
    }

    /** Thẻ phải còn ACTIVE, đúng chủ ví, key ACTIVE tại thời điểm ghi sổ; trả lý do từ chối hoặc null. */
    private static String cardProblem(Connection c, PaymentRequest req, WalletRow w) throws SQLException {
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

    private static UUID latestSignature(Connection c, UUID txId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT signature_id FROM signature_record WHERE transaction_id = ? ORDER BY created_at DESC LIMIT 1")) {
            ps.setObject(1, txId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? Sql.uuid(rs, 1) : null; }
        }
    }

    // ---- nội bộ ---------------------------------------------------------------------------------

    private PaymentResult duplicate(PaymentRequest req) {
        return Db.tx(c -> {
            TransactionRow old = TransactionRepository.findByKey(c, req.idempotencyKey());
            return old == null ? null : sameOrConflict(old, req);
        });
    }

    private static PaymentResult sameOrConflict(TransactionRow old, PaymentRequest req) {
        if (!old.walletId().equals(req.walletId()) || !"PAYMENT".equals(old.type()) || old.amount().compareTo(req.amount()) != 0) {
            throw new AppException(ErrorCode.CONFLICT, "Khóa chống trùng này đã được dùng cho một giao dịch khác.");
        }
        return toResult(old, true, "Giao dịch đã được xử lý trước đó (" + old.txCode() + "); trả về kết quả gốc, không trừ tiền lần hai.");
    }

    private static PaymentResult toResult(TransactionRow t, boolean duplicate, String message) {
        return new PaymentResult(t.status(), t.transactionId(), t.txCode(), t.amount(), t.currency(), t.balanceAfter(), message,
                duplicate, t.signatureId());
    }

    private static void requireRequest(PaymentRequest req) {
        if (req == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Thiếu yêu cầu thanh toán.");
    }

    private static void checkNotExpired(PaymentRequest req) {
        if (req.expired()) throw new AppException(ErrorCode.VALIDATION_ERROR, "Yêu cầu thanh toán đã hết hạn. Vui lòng tạo yêu cầu mới.");
    }

    private void cancelQuietly(UUID challengeId) {
        try { if (challengeId != null) auth.cancelChallenge(challengeId); } catch (RuntimeException ignored) { /* best effort */ }
    }

    /** Payload mong đợi (trường nghiệp vụ) — cùng nguồn với dữ liệu ghi sổ. */
    private static CanonicalPayload expected(PaymentRequest req) {
        return new CanonicalPayload().operation(Operation.PAYMENT).cardId(req.cardId()).keyId(req.keyId())
                .transactionId(req.transactionId()).amountMinor(req.amountMinor()).currency(req.currency())
                .merchantOrServiceId(req.merchantRef()).reference(req.reference());
    }

    /** Trả về mô tả trường lệch giữa payload đã ký và yêu cầu, hoặc null nếu khớp. */
    private static String mismatch(PaymentRequest req, byte[] signed) {
        CanonicalPayload p;
        try { p = CanonicalPayload.parse(signed); } catch (AppException e) { return "payload không hợp lệ"; }
        if (p.getOperation() != Operation.PAYMENT) return "operation";
        if (!req.transactionId().equals(p.getTransactionId())) return "transaction_id";
        if (!req.cardId().equals(p.getCardId())) return "card_id";
        if (p.getAmountMinor() == null || p.getAmountMinor() != req.amountMinor()) return "số tiền";
        if (!req.currency().equals(p.getCurrency())) return "tiền tệ";
        if (!req.merchantRef().equals(p.getMerchantString())) return "merchant";
        if (!req.reference().equals(p.getReference())) return "nội dung";
        return null;
    }

    private void audit(PaymentRequest req, String action, String outcome, String reason) {
        Audit.log(action, "WALLET", req.walletCode(), outcome, Sql.details("txCode", req.txCode(), "amount", req.amount(), "reason", reason));
    }

    static String truncateUtf8(String s, int maxBytes) {
        if (s.getBytes(StandardCharsets.UTF_8).length <= maxBytes) return s;
        StringBuilder sb = new StringBuilder();
        int bytes = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            int n = new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8).length;
            if (bytes + n > maxBytes) break;
            sb.appendCodePoint(cp);
            bytes += n;
            i += Character.charCount(cp);
        }
        return sb.toString().stripTrailing();
    }

    private static String sha256Hex(byte[] b) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
