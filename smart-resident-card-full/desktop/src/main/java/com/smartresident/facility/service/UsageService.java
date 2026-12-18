package com.smartresident.facility.service;

import com.smartresident.admin.ConfigService;
import com.smartresident.audit.Audit;
import com.smartresident.cardauth.CardAuthFlow;
import com.smartresident.cardauth.CardAuthResult;
import com.smartresident.cardauth.CardAuthService;
import com.smartresident.cardauth.SignedPayment;
import com.smartresident.crypto.CanonicalPayload;
import com.smartresident.crypto.Operation;
import com.smartresident.db.Db;
import com.smartresident.db.Page;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.facility.model.CheckInDeniedException;
import com.smartresident.facility.model.CheckInProof;
import com.smartresident.facility.model.Facility;
import com.smartresident.facility.model.FeeQuote;
import com.smartresident.facility.model.UsageFilter;
import com.smartresident.facility.model.UsageRow;
import com.smartresident.facility.repo.BookingRepository;
import com.smartresident.facility.repo.Sql;
import com.smartresident.facility.repo.UsageRepository;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.security.Session;
import com.smartresident.wallet.model.Money;
import com.smartresident.wallet.model.TransactionRow;
import com.smartresident.wallet.model.WalletRow;
import com.smartresident.wallet.service.PaymentService;
import com.smartresident.wallet.service.WalletCharge;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Xác nhận sử dụng tiện ích bằng thẻ (FR-16): check-in / check-out / nhật ký. FACILITY_CHECKIN; override cần thêm FACILITY_OVERRIDE.
 *
 * <p>Tiện ích MIỄN PHÍ: check-in nhận {@link CardAuthResult} (Operation.FACILITY_CHECKIN) do {@code CardAuthFlow.authenticate}
 * trả về; mỗi xác thực chỉ dùng cho MỘT check-in (bằng chứng signature_record được gắn vào facility_usage).
 *
 * <p>Tiện ích CÓ PHÍ (fee &gt; 0): PER_USE = fee một lần; PER_HOUR = fee x số giờ đặt trước (làm tròn lên; không có booking = 1 giờ).
 * {@link #quoteCheckIn} báo giá + số dư trước khi nhập PIN; {@link #authorizeCheckIn} ký GIAO DỊCH (PIN rồi SIGN_TRANSACTION)
 * với payload mang amount_minor/currency/facility nên số tiền bị ràng vào chữ ký; {@code checkIn} ghi sổ trong MỘT DB transaction:
 * khóa ví -> kiểm số dư -> DEBIT sổ cái -> cập nhật số dư -> ghi lượt sử dụng (fee_charged, wallet_transaction_id) -> audit.
 * Không đủ số dư: CHẶN HẲN (INSUFFICIENT_BALANCE kèm số tiền thiếu; không ghi lượt, không trừ, không nợ, không override tiền).
 * Gửi lại cùng bằng chứng chữ ký trả lại lượt đã ghi, không trừ tiền lần hai. Hoàn phí khi hủy booking/check-out: NGOÀI phạm vi.
 *
 * <p>Vi phạm quy tắc lịch (ngoài giờ, không booking, ngoài khung booking...) -> {@link CheckInDeniedException} (overridable=true);
 * gọi lại với lý do để override (override không miễn phí).
 */
public class UsageService {

    /** Hook chỉ dùng cho test: AFTER_LEDGER_INSERT / AFTER_BALANCE_UPDATE (trong ví) và AFTER_USAGE_INSERT; ném SQLException để mô phỏng lỗi. */
    private static volatile PaymentService.FaultHook faultHook;

    public static void setFaultHook(PaymentService.FaultHook hook) { faultHook = hook; }

    private static void fault(String stage) throws SQLException {
        PaymentService.FaultHook h = faultHook;
        if (h != null) h.at(stage);
    }

    private static final int REFERENCE_MAX_BYTES = CanonicalPayload.REFERENCE_MAX;

    private final Supplier<CardAuthFlow> flow;

    public UsageService() { this(CardAuthFlow::new); }

    public UsageService(Supplier<CardAuthFlow> flow) { this.flow = flow; }

    // ---- báo giá --------------------------------------------------------------------------------

    /**
     * Báo phí check-in TRƯỚC khi nhập PIN. Cư dân xác định theo booking (nếu có) hoặc {@code residentIdOrNull}; khi cư dân chưa biết
     * thì không có số dư (balanceKnown=false, sufficient=true). Không có booking (hoặc cư dân có booking CONFIRMED đang trong cửa
     * sổ check-in thì dùng booking đó): PER_HOUR tính tối thiểu 1 giờ.
     */
    public FeeQuote quoteCheckIn(UUID facilityId, UUID bookingIdOrNull, UUID residentIdOrNull) {
        Guard.requireAny(Permission.FACILITY_CHECKIN, Permission.FACILITY_VIEW);
        if (facilityId == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng chọn tiện ích.");
        return Db.tx(c -> {
            Facility f = FacilityService.require(c, facilityId, false);
            BookingRepository.Raw b = null;
            if (bookingIdOrNull != null) {
                b = BookingRepository.findRaw(c, bookingIdOrNull, false);
                if (b == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy booking.");
                if (!b.facilityId().equals(facilityId)) {
                    throw new AppException(ErrorCode.VALIDATION_ERROR, "Booking " + b.code() + " không thuộc tiện ích " + f.name() + ".");
                }
            } else if (residentIdOrNull != null) {
                int early = Math.max(0, ConfigService.readInt(c, "booking.checkin_early_minutes", 15));
                b = findMatchingBooking(c, residentIdOrNull, facilityId, LocalDateTime.now(), early);
            }
            return quote(c, f, b, residentIdOrNull);
        });
    }

    private record Fee(BigDecimal total, int hours, String currency) {}

    /** Số giờ tính phí: PER_HOUR = thời lượng booking làm tròn lên (tối thiểu 1); còn lại 1. */
    static int billableHours(Facility f, BookingRepository.Raw b) {
        if (!"PER_HOUR".equals(f.feeUnit()) || b == null) return 1;
        long seconds = Math.max(0, Duration.between(b.start(), b.end()).getSeconds());
        return (int) Math.max(1, (seconds + 3599) / 3600);
    }

    private static Fee feeOf(Connection c, Facility f, BookingRepository.Raw b) throws SQLException {
        String cur = WalletCharge.currency(c);
        int hours = billableHours(f, b);
        if (f.fee() == null || f.fee().signum() <= 0) return new Fee(BigDecimal.ZERO, hours, cur);
        BigDecimal raw = "PER_HOUR".equals(f.feeUnit()) ? f.fee().multiply(BigDecimal.valueOf(hours)) : f.fee();
        return new Fee(Money.normalize(raw, cur), hours, cur);
    }

    private static FeeQuote quote(Connection c, Facility f, BookingRepository.Raw b, UUID residentIdOrNull) throws SQLException {
        Fee fee = feeOf(c, f, b);
        UUID rid = b != null ? b.residentId() : residentIdOrNull;
        WalletRow w = null;
        boolean ok = true;
        String reason = null;
        if (fee.total().signum() > 0 && rid != null) {
            w = WalletCharge.findActive(c, rid);
            if (w == null) {
                ok = false;
                reason = "Cư dân chưa có ví đang hoạt động nên không thể thu phí " + Money.format(fee.total(), fee.currency())
                        + ". Vui lòng tạo ví và nạp tiền trước.";
            } else if (w.balance().compareTo(fee.total()) < 0) {
                ok = false;
            }
        }
        return new FeeQuote(f.facilityId(), f.code(), f.name(), f.fee(), f.feeUnit(), fee.hours(), fee.total(), fee.currency(),
                b == null ? null : b.bookingId(), b == null ? null : b.code(), rid, w == null ? null : w.walletId(),
                w == null ? null : w.walletCode(), w == null ? null : w.balance(), w != null, ok, reason);
    }

    // ---- check-in -------------------------------------------------------------------------------

    /** Xác thực thẻ (PIN + chữ ký) rồi check-in. Chạy ở thread nền. Có phí: ký giao dịch mang số tiền, trừ ví cùng transaction. */
    public UsageRow checkInWithCard(UUID facilityId, UUID bookingIdOrNull, char[] pin) {
        return checkInWithCard(facilityId, bookingIdOrNull, pin, null);
    }

    public UsageRow checkInWithCard(UUID facilityId, UUID bookingIdOrNull, char[] pin, String overrideReason) {
        CheckInProof proof = authorizeCheckIn(facilityId, bookingIdOrNull, pin);
        return checkIn(proof, bookingIdOrNull, facilityId, overrideReason);
    }

    /**
     * Bước 1 của check-in bằng thẻ (chạy ở thread nền; PIN bị xóa): báo giá -> (có phí và chưa biết cư dân: đọc thẻ để biết cư dân)
     * -> CHẶN nếu không đủ tiền (trước khi gửi PIN) -> PIN rồi RSA. Miễn phí: {@code CardAuthFlow.authenticate(FACILITY_CHECKIN)};
     * có phí: {@code CardAuthFlow.signTransaction(FACILITY_CHECKIN, payload có amount_minor/currency/merchant=facilityId)}.
     * Kết quả giữ lại để override mà không hỏi PIN lần hai (còn hạn {@code card.authenticated_ttl_seconds}).
     */
    public CheckInProof authorizeCheckIn(UUID facilityId, UUID bookingIdOrNull, char[] pin) {
        try {
            Guard.require(Permission.FACILITY_CHECKIN);
            if (facilityId == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng chọn tiện ích.");
            FeeQuote q = quoteCheckIn(facilityId, bookingIdOrNull, null);
            CardAuthFlow f = flow.get();
            if (q.free()) {
                CardAuthResult a = f.authenticate(Operation.FACILITY_CHECKIN, pin);
                return new CheckInProof(a, null, q, a.validUntil());
            }
            if (q.residentId() == null) {   // không booking: đọc thẻ (chưa PIN) để biết cư dân/số dư rồi báo giá lại
                CardAuthResult seen = f.presenceCheck();
                q = quoteCheckIn(facilityId, bookingIdOrNull, seen.residentId());
            }
            if (!q.sufficient()) {
                AppException e = new AppException(ErrorCode.INSUFFICIENT_BALANCE, q.blockMessage());
                auditFeeBlocked(q);
                throw e;
            }
            CanonicalPayload payload = new CanonicalPayload().transactionId(UUID.randomUUID())
                    .amountMinor(Money.toMinor(q.total(), q.currency())).currency(q.currency())
                    .merchantOrServiceId(q.facilityId()).reference(truncateUtf8("Phí " + q.facilityName(), REFERENCE_MAX_BYTES));
            SignedPayment sp = f.signTransaction(Operation.FACILITY_CHECKIN, payload, pin);
            return new CheckInProof(null, sp, q, sp.verifiedAt().plusSeconds(authTtlSeconds()));
        } finally {
            if (pin != null) Arrays.fill(pin, '\0');
        }
    }

    private static int authTtlSeconds() {
        int v = Db.tx(c -> ConfigService.readInt(c, "card.authenticated_ttl_seconds", CardAuthService.DEFAULT_VALID_SECONDS));
        return Math.max(10, Math.min(600, v));
    }

    /** Check-in bằng bằng chứng đã có (miễn phí: auth; có phí: chữ ký giao dịch). */
    public UsageRow checkIn(CheckInProof proof, UUID bookingIdOrNull, UUID facilityId, String overrideReason) {
        Guard.require(Permission.FACILITY_CHECKIN);
        if (facilityId == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng chọn tiện ích.");
        if (proof == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Cần xác thực chủ thẻ trước khi check-in.");
        if (!proof.isValidNow()) {
            throw new AppException(ErrorCode.CHALLENGE_EXPIRED, "Phiên xác thực thẻ đã hết hạn. Vui lòng xác thực lại.");
        }
        return proof.signed() != null ? checkInSigned(proof.signed(), bookingIdOrNull, facilityId, overrideReason)
                : checkIn(proof.auth(), bookingIdOrNull, facilityId, overrideReason);
    }

    public UsageRow checkIn(CardAuthResult auth, UUID bookingIdOrNull, UUID facilityId) {
        return checkIn(auth, bookingIdOrNull, facilityId, null);
    }

    /**
     * Tiện ích miễn phí với xác thực challenge (không có số tiền trong chữ ký). Tiện ích có phí bị từ chối ở đây
     * (cần chữ ký giao dịch: dùng {@link #authorizeCheckIn}/{@link #checkInSigned}).
     *
     * @param overrideReason null = không override. Có lý do + có vi phạm quy tắc lịch => cần FACILITY_OVERRIDE
     *                       (thiếu quyền: PERMISSION_DENIED); không có vi phạm thì lý do bị bỏ qua.
     */
    public UsageRow checkIn(CardAuthResult auth, UUID bookingIdOrNull, UUID facilityId, String overrideReason) {
        Guard.require(Permission.FACILITY_CHECKIN);
        if (facilityId == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng chọn tiện ích.");
        if (auth == null || !auth.holderAuthenticated() || auth.operation() != Operation.FACILITY_CHECKIN) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Cần xác thực chủ thẻ (FACILITY_CHECKIN) trước khi check-in.");
        }
        if (!auth.isValidNow()) {
            throw new AppException(ErrorCode.CHALLENGE_EXPIRED, "Phiên xác thực thẻ đã hết hạn. Vui lòng xác thực lại.");
        }
        return run(auth, null, bookingIdOrNull, facilityId, overrideReason);
    }

    /**
     * Check-in bằng chữ ký giao dịch FACILITY_CHECKIN (signature_record VERIFIED, payload có transaction_id; có phí thì
     * amount_minor/currency/merchant=facilityId phải KHỚP phí tính lại trong transaction). Nội dung đã ký được đọc lại từ DB.
     */
    public UsageRow checkInSigned(SignedPayment signed, UUID bookingIdOrNull, UUID facilityId, String overrideReason) {
        Guard.require(Permission.FACILITY_CHECKIN);
        if (facilityId == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng chọn tiện ích.");
        if (signed == null || signed.operation() != Operation.FACILITY_CHECKIN) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Cần chữ ký giao dịch FACILITY_CHECKIN trước khi check-in.");
        }
        return run(null, signed, bookingIdOrNull, facilityId, overrideReason);
    }

    private UsageRow run(CardAuthResult auth, SignedPayment signed, UUID bookingId, UUID facilityId, String overrideReason) {
        String reason = Sql.blank(overrideReason) ? null : overrideReason.trim();
        Outcome out = Db.tx(c -> checkInTx(c, auth, signed, bookingId, facilityId, reason));
        if (out.refused != null) {
            Map<String, Object> d = new LinkedHashMap<>(out.details);
            d.put("message", out.refused.getMessage());
            if (out.refused instanceof CheckInDeniedException ex) d.put("overridable", ex.overridable());
            else d.put("reason", out.refused.code().name());
            Audit.log("FACILITY_CHECKIN_DENIED", "FACILITY", out.facilityCode, Audit.DENIED, d);
            throw out.refused;
        }
        return out.row;
    }

    private record Outcome(UsageRow row, AppException refused, String facilityCode, Map<String, Object> details) {}

    private static Outcome refuse(AppException e, String facilityCode, Map<String, Object> details) {
        return new Outcome(null, e, facilityCode, details);
    }

    private record Evidence(UUID transactionId, Long amountMinor, String currency, UUID merchant) {}

    /** Đọc lại bằng chứng chữ ký từ DB (không tin byte do người gọi truyền): đúng thẻ, FACILITY_CHECKIN, VERIFIED. */
    private static Evidence loadEvidence(Connection c, UUID signatureId, UUID cardId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT card_id, operation, verify_status, payload FROM signature_record WHERE signature_id = ?")) {
            ps.setObject(1, signatureId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new AppException(ErrorCode.INVALID_STATE, "Không tìm thấy bằng chứng chữ ký. Vui lòng xác thực lại thẻ.");
                if (!cardId.equals(Sql.uuid(rs, 1))) throw new AppException(ErrorCode.CARD_MISMATCH, "Chữ ký không thuộc thẻ này.");
                if (!"FACILITY_CHECKIN".equals(rs.getString(2)) || !"VERIFIED".equals(rs.getString(3))) {
                    throw new AppException(ErrorCode.INVALID_STATE, "Bằng chứng chữ ký không hợp lệ cho check-in. Vui lòng xác thực lại thẻ.");
                }
                CanonicalPayload p;
                try { p = CanonicalPayload.parse(rs.getBytes(4)); }
                catch (AppException e) { throw new AppException(ErrorCode.INVALID_STATE, "Payload đã ký không hợp lệ. Vui lòng xác thực lại thẻ."); }
                if (p.getTransactionId() == null) {
                    throw new AppException(ErrorCode.INVALID_STATE, "Chữ ký thiếu mã giao dịch. Vui lòng xác thực lại thẻ.");
                }
                return new Evidence(p.getTransactionId(), p.getAmountMinor(), p.getCurrency(), p.getMerchantUuid());
            }
        }
    }

    private Outcome checkInTx(Connection c, CardAuthResult auth, SignedPayment signed, UUID bookingId, UUID facilityId,
                              String reason) throws SQLException {
        final UUID cardId = signed != null ? signed.cardId() : auth.cardId();
        // Gửi lại đúng bằng chứng đã dùng: trả lượt đã ghi, KHÔNG trừ tiền lần hai
        if (signed != null) {
            UsageRow prev = UsageRepository.findBySignature(c, signed.signatureId());
            if (prev != null) {
                if (!prev.facilityId().equals(facilityId)) {
                    throw new AppException(ErrorCode.CONFLICT, "Bằng chứng xác thực này đã dùng cho một lượt check-in khác.");
                }
                return new Outcome(prev, null, prev.facilityCode(), Map.of());
            }
        }
        Facility f = FacilityService.require(c, facilityId, false);
        UUID residentId = null;
        String residentName = null, residentStatus = null, cardStatus = null, cardNumber = null;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT r.status, r.full_name, rc.status, rc.resident_id, rc.card_number FROM resident_card rc "
                        + "JOIN resident r ON r.resident_id = rc.resident_id WHERE rc.card_id = ?")) {
            ps.setObject(1, cardId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    residentStatus = rs.getString(1); residentName = rs.getString(2); cardStatus = rs.getString(3);
                    residentId = Sql.uuid(rs, 4); cardNumber = rs.getString(5);
                    if (auth != null && !auth.residentId().equals(residentId)) {
                        throw new AppException(ErrorCode.CARD_MISMATCH, "Thẻ không thuộc cư dân đã xác thực.");
                    }
                }
            }
        }
        if (cardStatus == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy thẻ trong hệ thống.");
        if ("BLOCKED".equals(cardStatus)) throw new AppException(ErrorCode.CARD_BLOCKED);
        if ("REVOKED".equals(cardStatus)) throw new AppException(ErrorCode.CARD_REVOKED);
        if (!"ACTIVE".equals(cardStatus)) throw new AppException(ErrorCode.INVALID_STATE, "Thẻ chưa ACTIVE (" + cardStatus + ").");
        if (!"ACTIVE".equals(residentStatus)) {
            throw new AppException(ErrorCode.INVALID_STATE, "Cư dân " + residentName + " không ở trạng thái ACTIVE (" + residentStatus + ").");
        }
        // Các điều kiện KHÔNG thể override
        if (!f.active()) {
            throw new AppException(ErrorCode.INVALID_STATE, "Tiện ích " + f.name() + " đang "
                    + ("MAINTENANCE".equals(f.status()) ? "bảo trì" : "ngưng hoạt động") + ", không thể check-in.");
        }
        if (UsageRepository.hasOpen(c, residentId, facilityId)) {
            throw new AppException(ErrorCode.CONFLICT, "Cư dân " + residentName + " đã check-in tại " + f.name() + " và chưa check-out.");
        }
        Evidence ev = signed == null ? null : loadEvidence(c, signed.signatureId(), cardId);
        LocalDateTime now = LocalDateTime.now();
        int early = Math.max(0, ConfigService.readInt(c, "booking.checkin_early_minutes", 15));
        BookingRepository.Raw booking = null;
        List<String> violations = new ArrayList<>();

        if (bookingId != null) {
            booking = BookingRepository.findRaw(c, bookingId, true);
            if (booking == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy booking.");
            if (!booking.facilityId().equals(facilityId)) {
                throw new AppException(ErrorCode.VALIDATION_ERROR, "Booking " + booking.code() + " không thuộc tiện ích " + f.name() + ".");
            }
            if (!booking.residentId().equals(residentId)) {
                throw new AppException(ErrorCode.CARD_MISMATCH, "Booking " + booking.code() + " không thuộc cư dân của thẻ đang xác thực.");
            }
            if (!"CONFIRMED".equals(booking.status()) && !"PENDING".equals(booking.status())) {
                throw new AppException(ErrorCode.INVALID_STATE, "Booking " + booking.code() + " đang " + booking.status() + ", không thể check-in.");
            }
            if (UsageRepository.findByBooking(c, bookingId) != null) {
                throw new AppException(ErrorCode.CONFLICT, "Booking " + booking.code() + " đã check-in.");
            }
            if ("PENDING".equals(booking.status())) violations.add("Booking " + booking.code() + " chưa được xác nhận");
            addWindowViolation(violations, booking, now, early);
        } else {
            booking = findMatchingBooking(c, residentId, facilityId, now, early);
            if (booking == null) {
                if (f.allowWalkIn()) {
                    if (UsageRepository.openCount(c, facilityId) >= f.capacity()) {
                        violations.add("Tiện ích đang có đủ " + f.capacity() + " lượt sử dụng (sức chứa tối đa)");
                    }
                } else {
                    violations.add("Không có booking hợp lệ và " + f.name() + " không cho khách vãng lai (walk-in)");
                }
            }
        }
        LocalTime t = now.toLocalTime();
        if (t.isBefore(f.openTime()) || t.isAfter(f.closeTime())) {
            violations.add("Ngoài giờ mở cửa (" + f.hours() + ")");
        }

        Map<String, Object> denyDetails = Sql.details("residentId", String.valueOf(residentId), "cardNumber", cardNumber);
        boolean override = false;
        if (!violations.isEmpty()) {
            String msg = "Không thể check-in: " + String.join("; ", violations) + ".";
            if (reason == null) {
                return refuse(new CheckInDeniedException(msg + " Cần quyền override kèm lý do.", violations, true), f.code(), denyDetails);
            }
            Guard.require(Permission.FACILITY_OVERRIDE);
            override = true;
        }

        // ---- phí (override KHÔNG miễn phí) ----
        Fee fee = feeOf(c, f, booking);
        boolean charge = fee.total().signum() > 0;
        if (charge && signed == null) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Tiện ích " + f.name() + " có phí " + Money.format(fee.total(), fee.currency())
                    + ": cần chữ ký giao dịch kèm số tiền (check-in bằng thẻ), không dùng xác thực thường.");
        }
        if (charge) {
            long minor = Money.toMinor(fee.total(), fee.currency());
            if (ev.amountMinor() == null || ev.amountMinor() != minor || !fee.currency().equals(ev.currency())
                    || !facilityId.equals(ev.merchant())) {
                throw new AppException(ErrorCode.CONFLICT, "Số tiền trên chữ ký không khớp phí hiện tại ("
                        + Money.format(fee.total(), fee.currency()) + "). Vui lòng thực hiện check-in lại.");
            }
        }
        WalletRow wallet = null;
        if (charge) {
            wallet = WalletCharge.lockActive(c, residentId);   // khóa ví trước khi kiểm số dư (cùng mẫu PaymentService)
            Map<String, Object> d = new LinkedHashMap<>(denyDetails);
            d.put("required", fee.total());
            if (wallet == null) {
                d.put("reason", "NO_WALLET");
                return refuse(new AppException(ErrorCode.INVALID_STATE, "Cư dân " + residentName
                        + " chưa có ví đang hoạt động nên không thể thu phí " + Money.format(fee.total(), fee.currency())
                        + ". Vui lòng tạo ví và nạp tiền trước."), f.code(), d);
            }
            if (wallet.balance().compareTo(fee.total()) < 0) {
                d.put("balance", wallet.balance());
                d.put("shortfall", fee.total().subtract(wallet.balance()));
                return refuse(new AppException(ErrorCode.INSUFFICIENT_BALANCE,
                        WalletCharge.shortfallMessage(fee.total(), wallet.balance(), fee.currency())), f.code(), d);
            }
        }
        UUID signatureId;
        if (signed != null) {
            signatureId = signed.signatureId();
        } else {
            signatureId = UsageRepository.unusedCheckInSignature(c, cardId);
            if (signatureId == null) {
                throw new AppException(ErrorCode.INVALID_STATE, "Không tìm thấy bằng chứng xác thực thẻ chưa sử dụng. Vui lòng xác thực lại thẻ.");
            }
        }
        Session s = Session.current();
        UUID by = s == null ? null : s.userId();
        UUID usageId = ev == null ? null : ev.transactionId();
        TransactionRow wtx = null;
        UUID uid;
        try {
            if (charge) {
                wtx = WalletCharge.debit(c, wallet, fee.total(), "FACFEE-" + signatureId, "USAGE-" + usageId, signatureId, cardId,
                        f.code(), "Phí sử dụng tiện ích " + f.name(), by, UsageService::fault);
            }
            uid = UsageRepository.insert(c, usageId, booking == null ? null : booking.bookingId(), residentId, facilityId, cardId,
                    signatureId, override, override ? reason : null, by, charge ? fee.total() : BigDecimal.ZERO,
                    wtx == null ? null : wtx.transactionId());
            fault("AFTER_USAGE_INSERT");
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) {
                throw new AppException(ErrorCode.CONFLICT, "Cư dân đã check-in (hoặc booking/bằng chứng xác thực đã được sử dụng).", e);
            }
            throw e;
        }
        UsageRow row = UsageRepository.find(c, uid);
        if (override) {
            Audit.logCritical(c, "FACILITY_OVERRIDE", "FACILITY", f.code(), Audit.SUCCESS,
                    Sql.details("usageId", uid.toString(), "resident", row.residentCode(), "booking", row.bookingCode(),
                            "reason", reason, "violations", violations));
        }
        if (charge) {
            Audit.logCritical(c, "FACILITY_FEE_CHARGED", "WALLET", wallet.walletCode(), Audit.SUCCESS,
                    Sql.details("txCode", wtx.txCode(), "amount", fee.total(), "currency", fee.currency(), "facility", f.code(),
                            "feeUnit", f.feeUnit(), "hours", fee.hours(), "usageId", uid.toString(), "booking", row.bookingCode(),
                            "signatureId", signatureId.toString(), "balanceAfter", wtx.balanceAfter()));
        }
        Audit.logCritical(c, "FACILITY_CHECKIN", "FACILITY", f.code(), Audit.SUCCESS,
                Sql.details("usageId", uid.toString(), "resident", row.residentCode(), "booking", row.bookingCode(),
                        "walkIn", booking == null, "override", override, "card", row.cardNumber(),
                        "feeCharged", charge ? fee.total() : null, "currency", charge ? fee.currency() : null,
                        "feeHours", charge ? fee.hours() : null, "walletTx", wtx == null ? null : wtx.txCode()));
        return new Outcome(row, null, f.code(), Map.of());
    }

    private void auditFeeBlocked(FeeQuote q) {
        Audit.log("FACILITY_CHECKIN_DENIED", "FACILITY", q.facilityCode(), Audit.DENIED,
                Sql.details("residentId", q.residentId() == null ? null : q.residentId().toString(),
                        "reason", q.walletId() == null ? "NO_WALLET" : "INSUFFICIENT_BALANCE",
                        "required", q.total(), "balance", q.balance(), "shortfall", q.balanceKnown() ? q.shortfall() : null,
                        "message", q.blockMessage()));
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

    private static void addWindowViolation(List<String> v, BookingRepository.Raw b, LocalDateTime now, int earlyMinutes) {
        if (now.isBefore(b.start().minusMinutes(earlyMinutes))) {
            v.add("Chưa đến giờ booking " + b.code() + " (bắt đầu " + b.start().toLocalTime() + ", cho phép sớm " + earlyMinutes + " phút)");
        } else if (now.isAfter(b.end())) {
            v.add("Đã quá giờ booking " + b.code() + " (kết thúc " + b.end().toLocalTime() + ")");
        }
    }

    /** Booking CONFIRMED của chính cư dân, chưa check-in, đang trong cửa sổ [start - early, end]. */
    private static BookingRepository.Raw findMatchingBooking(Connection c, UUID residentId, UUID facilityId, LocalDateTime now,
                                                              int early) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT booking_id FROM facility_booking b WHERE resident_id=? AND facility_id=? AND status='CONFIRMED' "
                        + "AND start_at - make_interval(mins => ?) <= ? AND end_at >= ? "
                        + "AND NOT EXISTS (SELECT 1 FROM facility_usage u WHERE u.booking_id = b.booking_id) ORDER BY start_at LIMIT 1")) {
            ps.setObject(1, residentId);
            ps.setObject(2, facilityId);
            ps.setInt(3, early);
            ps.setTimestamp(4, java.sql.Timestamp.valueOf(now));
            ps.setTimestamp(5, java.sql.Timestamp.valueOf(now));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? BookingRepository.findRaw(c, Sql.uuid(rs, 1), true) : null;
            }
        }
    }

    // ---- check-out ------------------------------------------------------------------------------

    /** Kết thúc lượt sử dụng; booking gắn kèm chuyển COMPLETED. */
    public UsageRow checkOut(UUID usageId) {
        Guard.require(Permission.FACILITY_CHECKIN);
        if (usageId == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Thiếu mã lượt sử dụng.");
        return Db.tx(c -> {
            UsageRepository.Lock l = UsageRepository.lock(c, usageId);
            if (l == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy lượt sử dụng.");
            if (l.closed()) throw new AppException(ErrorCode.INVALID_STATE, "Lượt sử dụng này đã check-out.");
            Session s = Session.current();
            UsageRepository.checkOut(c, usageId, s == null ? null : s.userId());
            if (l.bookingId() != null) BookingRepository.complete(c, l.bookingId());
            UsageRow row = UsageRepository.find(c, usageId);
            Audit.logCritical(c, "FACILITY_CHECKOUT", "FACILITY", row.facilityCode(), Audit.SUCCESS,
                    Sql.details("usageId", usageId.toString(), "resident", row.residentCode(), "booking", row.bookingCode(),
                            "minutes", row.minutes()));
            return row;
        });
    }

    // ---- tra cứu --------------------------------------------------------------------------------

    /** Các lượt đang mở (chưa check-out), của một tiện ích hoặc tất cả (facilityId null). */
    public List<UsageRow> currentUsage(UUID facilityIdOrNull) {
        Guard.requireAny(Permission.FACILITY_VIEW, Permission.FACILITY_CHECKIN);
        return Db.tx(c -> UsageRepository.search(c, UsageFilter.openNow(facilityIdOrNull), 1, 200).items());
    }

    public Page<UsageRow> history(UsageFilter filter, int page, int pageSize) {
        Guard.requireAny(Permission.FACILITY_VIEW, Permission.FACILITY_CHECKIN);
        int size = Page.clampSize(pageSize);
        int pg = Math.max(1, page);
        return Db.tx(c -> UsageRepository.search(c, filter, pg, size));
    }
}
