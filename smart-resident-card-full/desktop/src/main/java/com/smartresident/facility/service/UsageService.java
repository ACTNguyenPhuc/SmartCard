package com.smartresident.facility.service;

import com.smartresident.admin.ConfigService;
import com.smartresident.audit.Audit;
import com.smartresident.cardauth.CardAuthFlow;
import com.smartresident.cardauth.CardAuthResult;
import com.smartresident.crypto.Operation;
import com.smartresident.db.Db;
import com.smartresident.db.Page;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.facility.model.CheckInDeniedException;
import com.smartresident.facility.model.Facility;
import com.smartresident.facility.model.UsageFilter;
import com.smartresident.facility.model.UsageRow;
import com.smartresident.facility.repo.BookingRepository;
import com.smartresident.facility.repo.FacilityRepository;
import com.smartresident.facility.repo.Sql;
import com.smartresident.facility.repo.UsageRepository;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.security.Session;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Xác nhận sử dụng tiện ích bằng thẻ (FR-16): check-in / check-out / nhật ký. FACILITY_CHECKIN; override cần thêm FACILITY_OVERRIDE.
 *
 * <p>Check-in nhận {@link CardAuthResult} (Operation.FACILITY_CHECKIN) do {@code CardAuthFlow.authenticate} trả về; mỗi xác thực
 * chỉ dùng cho MỘT check-in (bằng chứng signature_record được gắn vào facility_usage). Vi phạm quy tắc lịch (ngoài giờ,
 * không booking, ngoài khung booking...) -> {@link CheckInDeniedException} (overridable=true); gọi lại với lý do để override.
 */
public class UsageService {

    private final Supplier<CardAuthFlow> flow;

    public UsageService() { this(CardAuthFlow::new); }

    public UsageService(Supplier<CardAuthFlow> flow) { this.flow = flow; }

    // ---- check-in -------------------------------------------------------------------------------

    /** Xác thực thẻ (PIN + chữ ký) rồi check-in. Chạy ở thread nền. */
    public UsageRow checkInWithCard(UUID facilityId, UUID bookingIdOrNull, char[] pin) {
        return checkInWithCard(facilityId, bookingIdOrNull, pin, null);
    }

    public UsageRow checkInWithCard(UUID facilityId, UUID bookingIdOrNull, char[] pin, String overrideReason) {
        Guard.require(Permission.FACILITY_CHECKIN);
        CardAuthResult auth = flow.get().authenticate(Operation.FACILITY_CHECKIN, pin);
        return checkIn(auth, bookingIdOrNull, facilityId, overrideReason);
    }

    public UsageRow checkIn(CardAuthResult auth, UUID bookingIdOrNull, UUID facilityId) {
        return checkIn(auth, bookingIdOrNull, facilityId, null);
    }

    /**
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
        String reason = Sql.blank(overrideReason) ? null : overrideReason.trim();
        Outcome out = Db.tx(c -> checkInTx(c, auth, bookingIdOrNull, facilityId, reason));
        if (out.denied != null) {
            Audit.log("FACILITY_CHECKIN_DENIED", "FACILITY", out.facilityCode, Audit.DENIED,
                    Sql.details("residentId", String.valueOf(auth.residentId()), "cardNumber", auth.cardNumber(),
                            "message", out.denied.getMessage(), "overridable", out.denied.overridable()));
            throw out.denied;
        }
        return out.row;
    }

    private record Outcome(UsageRow row, CheckInDeniedException denied, String facilityCode) {}

    private Outcome checkInTx(Connection c, CardAuthResult auth, UUID bookingId, UUID facilityId, String reason) throws SQLException {
        Facility f = FacilityService.require(c, facilityId, false);
        UUID residentId = auth.residentId();
        UUID cardId = auth.cardId();
        String residentName = null, residentStatus = null, cardStatus = null;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT r.status, r.full_name, rc.status, rc.resident_id FROM resident_card rc JOIN resident r ON r.resident_id = rc.resident_id "
                        + "WHERE rc.card_id = ?")) {
            ps.setObject(1, cardId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    residentStatus = rs.getString(1); residentName = rs.getString(2); cardStatus = rs.getString(3);
                    if (!residentId.equals(Sql.uuid(rs, 4))) throw new AppException(ErrorCode.CARD_MISMATCH, "Thẻ không thuộc cư dân đã xác thực.");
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

        boolean override = false;
        if (!violations.isEmpty()) {
            String msg = "Không thể check-in: " + String.join("; ", violations) + ".";
            if (reason == null) {
                return new Outcome(null, new CheckInDeniedException(msg + " Cần quyền override kèm lý do.", violations, true), f.code());
            }
            Guard.require(Permission.FACILITY_OVERRIDE);
            override = true;
        }
        UUID signatureId = UsageRepository.unusedCheckInSignature(c, cardId);
        if (signatureId == null) {
            throw new AppException(ErrorCode.INVALID_STATE, "Không tìm thấy bằng chứng xác thực thẻ chưa sử dụng. Vui lòng xác thực lại thẻ.");
        }
        Session s = Session.current();
        UUID usageId;
        try {
            usageId = UsageRepository.insert(c, booking == null ? null : booking.bookingId(), residentId, facilityId, cardId,
                    signatureId, override, override ? reason : null, s == null ? null : s.userId());
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) {
                throw new AppException(ErrorCode.CONFLICT, "Cư dân đã check-in (hoặc booking đã được sử dụng).", e);
            }
            throw e;
        }
        UsageRow row = UsageRepository.find(c, usageId);
        if (override) {
            Audit.logCritical(c, "FACILITY_OVERRIDE", "FACILITY", f.code(), Audit.SUCCESS,
                    Sql.details("usageId", usageId.toString(), "resident", row.residentCode(), "booking", row.bookingCode(),
                            "reason", reason, "violations", violations));
        }
        Audit.logCritical(c, "FACILITY_CHECKIN", "FACILITY", f.code(), Audit.SUCCESS,
                Sql.details("usageId", usageId.toString(), "resident", row.residentCode(), "booking", row.bookingCode(),
                        "walkIn", booking == null, "override", override, "card", row.cardNumber()));
        return new Outcome(row, null, f.code());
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
