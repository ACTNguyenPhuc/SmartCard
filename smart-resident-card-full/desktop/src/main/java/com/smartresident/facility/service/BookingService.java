package com.smartresident.facility.service;

import com.smartresident.admin.ConfigService;
import com.smartresident.audit.Audit;
import com.smartresident.cardauth.CardAuthResult;
import com.smartresident.crypto.Operation;
import com.smartresident.db.Db;
import com.smartresident.db.Page;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.facility.model.BookingDetail;
import com.smartresident.facility.model.BookingFilter;
import com.smartresident.facility.model.BookingInput;
import com.smartresident.facility.model.BookingRow;
import com.smartresident.facility.model.DayTime;
import com.smartresident.facility.model.Facility;
import com.smartresident.facility.model.FacilitySlot;
import com.smartresident.facility.model.SlotAvailability;
import com.smartresident.facility.repo.BookingRepository;
import com.smartresident.facility.repo.FacilityRepository;
import com.smartresident.facility.repo.Sql;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.security.Session;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Đặt lịch tiện ích (FR-15). Tạo/xác nhận/hủy: BOOKING_MANAGE; tra cứu: FACILITY_VIEW hoặc BOOKING_MANAGE.
 *
 * <p>Chống đặt đồng thời vượt sức chứa (AT-11): mỗi lần tạo chạy trong MỘT transaction, khóa hàng tiện ích
 * ({@code SELECT ... FOR UPDATE}) rồi mới đếm bằng {@code facility_booked_people(...)} và INSERT, nên các booking
 * cùng tiện ích được tuần tự hóa.
 */
public class BookingService {

    private static final Set<String> DENIAL_CODES = Set.of("CARD_BLOCKED", "CARD_REVOKED", "CONFLICT", "INVALID_STATE", "CARD_MISMATCH");

    // ---- chính sách -----------------------------------------------------------------------------

    /** true nếu cấu hình booking.requires_pin bật: create(...) phải kèm {@link CardAuthResult} (Operation.CARD_AUTH). */
    public boolean requiresCardAuth() {
        Guard.requireAny(Permission.FACILITY_VIEW, Permission.BOOKING_MANAGE);
        return Db.tx(c -> "true".equalsIgnoreCase(String.valueOf(ConfigService.read(c, "booking.requires_pin")).trim()));
    }

    // ---- lịch trống -----------------------------------------------------------------------------

    /** Lịch trống theo khung giờ của một ngày: mỗi khung còn bao nhiêu chỗ. */
    public List<SlotAvailability> availability(UUID facilityId, LocalDate date) {
        Guard.requireAny(Permission.FACILITY_VIEW, Permission.BOOKING_MANAGE);
        if (date == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng chọn ngày.");
        return Db.tx(c -> {
            Facility f = FacilityService.require(c, facilityId, false);
            List<FacilitySlot> slots = applicableSlots(FacilityRepository.slots(c, facilityId), f, date);
            List<SlotAvailability> out = new ArrayList<>();
            LocalDateTime now = LocalDateTime.now();
            for (FacilitySlot s : slots) {
                LocalDateTime st = DayTime.at(date, s.startTime());
                LocalDateTime en = DayTime.at(date, s.endTime());
                int cap = s.capacity() != null ? s.capacity() : f.capacity();
                int booked = BookingRepository.bookedPeople(c, facilityId, st, en);
                int remaining = Math.max(0, cap - booked);
                String note = null;
                boolean bookable = true;
                if (!f.active()) {
                    bookable = false;
                    note = "MAINTENANCE".equals(f.status()) ? "Tiện ích đang bảo trì" : "Tiện ích ngưng hoạt động";
                } else if (!en.isAfter(now)) {
                    bookable = false;
                    note = "Khung giờ đã qua";
                } else if (remaining == 0) {
                    bookable = false;
                    note = "Hết chỗ";
                }
                out.add(new SlotAvailability(s.slotId(), s.startTime(), s.endTime(), s.label(), cap, booked, remaining, bookable, note));
            }
            return out;
        });
    }

    // ---- tạo / xác nhận / hủy -------------------------------------------------------------------

    public BookingRow create(BookingInput in) { return create(in, null); }

    /**
     * Tạo booking. {@code auth}: kết quả CardAuthFlow.authenticate(Operation.CARD_AUTH, pin) — bắt buộc khi
     * {@link #requiresCardAuth()}; nếu được truyền thì luôn được kiểm (còn hạn, đúng thẻ của cư dân).
     */
    public BookingRow create(BookingInput in, CardAuthResult auth) {
        Guard.require(Permission.BOOKING_MANAGE);
        validateInput(in);
        try {
            return Db.tx(c -> createTx(c, in, auth));
        } catch (AppException e) {
            if (DENIAL_CODES.contains(e.code().name())) {
                Audit.log("BOOKING_REJECTED", "BOOKING", null, Audit.DENIED,
                        Sql.details("reason", e.code().name(), "message", e.getMessage(), "residentId", String.valueOf(in.residentId()),
                                "facilityId", String.valueOf(in.facilityId()), "start", String.valueOf(in.start())));
            }
            throw e;
        }
    }

    private BookingRow createTx(Connection c, BookingInput in, CardAuthResult auth) throws SQLException {
        Facility f = FacilityService.require(c, in.facilityId(), true);   // khóa hàng: tuần tự hóa booking cùng tiện ích
        if (!f.active()) {
            throw new AppException(ErrorCode.INVALID_STATE, "Tiện ích " + f.name() + " đang "
                    + ("MAINTENANCE".equals(f.status()) ? "bảo trì" : "ngưng hoạt động") + ", không nhận đặt lịch.");
        }
        String residentStatus = null, residentName = null;
        try (PreparedStatement ps = c.prepareStatement("SELECT status, full_name FROM resident WHERE resident_id = ?")) {
            ps.setObject(1, in.residentId());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) { residentStatus = rs.getString(1); residentName = rs.getString(2); }
            }
        }
        if (residentStatus == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy cư dân.");
        if (!"ACTIVE".equals(residentStatus)) {
            throw new AppException(ErrorCode.INVALID_STATE, "Cư dân " + residentName + " không ở trạng thái ACTIVE (" + residentStatus + ").");
        }
        UUID cardId = null;
        String cardStatus = null;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT card_id, status FROM resident_card WHERE resident_id = ? ORDER BY CASE status WHEN 'ACTIVE' THEN 0 "
                        + "WHEN 'BLOCKED' THEN 1 WHEN 'REVOKED' THEN 2 ELSE 3 END, created_at DESC LIMIT 1")) {
            ps.setObject(1, in.residentId());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) { cardId = Sql.uuid(rs, 1); cardStatus = rs.getString(2); }
            }
        }
        if (cardStatus == null) throw new AppException(ErrorCode.INVALID_STATE, "Cư dân chưa có thẻ nên không thể đặt lịch.");
        switch (cardStatus) {
            case "ACTIVE" -> { }
            case "BLOCKED" -> throw new AppException(ErrorCode.CARD_BLOCKED, "Thẻ của cư dân đang bị khóa (BLOCKED). Không thể đặt lịch.");
            case "REVOKED" -> throw new AppException(ErrorCode.CARD_REVOKED, "Thẻ của cư dân đã bị thu hồi (REVOKED). Không thể đặt lịch.");
            default -> throw new AppException(ErrorCode.INVALID_STATE, "Thẻ của cư dân chưa ACTIVE (" + cardStatus + ").");
        }
        boolean requiresPin = "true".equalsIgnoreCase(String.valueOf(ConfigService.read(c, "booking.requires_pin")).trim());
        if (requiresPin && auth == null) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Chính sách yêu cầu xác thực thẻ/PIN của cư dân trước khi đặt lịch.");
        }
        if (auth != null) checkAuth(auth, in.residentId(), cardId);

        // thời gian
        LocalDate day = in.start().toLocalDate();
        LocalTime st = in.start().toLocalTime();
        LocalTime en = DayTime.timeOf(in.end(), day);
        if (st.isBefore(f.openTime()) || en.isAfter(f.closeTime())) {
            throw new AppException(ErrorCode.INVALID_STATE, "Ngoài giờ mở cửa của " + f.name() + " (" + f.hours() + ").");
        }
        if (!in.end().isAfter(LocalDateTime.now())) {
            throw new AppException(ErrorCode.INVALID_STATE, "Không thể đặt lịch đã qua.");
        }
        // khung giờ khớp chính xác (nếu có) -> công suất riêng
        int cap = f.capacity();
        UUID slotId = null;
        int dow = day.getDayOfWeek().getValue();
        FacilitySlot exact = null;
        for (FacilitySlot s : FacilityRepository.slots(c, f.facilityId())) {
            boolean dayOk = s.dayOfWeek() == null || s.dayOfWeek() == dow;
            if (dayOk && s.startTime().equals(st) && s.endTime().equals(en) && (exact == null || s.dayOfWeek() != null)) exact = s;
        }
        if (exact != null) {
            if (!"ACTIVE".equals(exact.status())) {
                throw new AppException(ErrorCode.INVALID_STATE, "Khung giờ " + exact.label() + " đang tạm ngưng.");
            }
            slotId = exact.slotId();
            if (exact.capacity() != null) cap = exact.capacity();
        }
        if (in.peopleCount() > cap) {
            throw new AppException(ErrorCode.CONFLICT, "Số người (" + in.peopleCount() + ") vượt sức chứa tối đa " + cap + ".");
        }
        if (BookingRepository.residentOverlap(c, in.residentId(), in.facilityId(), in.start(), in.end())) {
            throw new AppException(ErrorCode.CONFLICT, "Cư dân đã có booking trùng giờ tại " + f.name() + ".");
        }
        int booked = BookingRepository.bookedPeople(c, in.facilityId(), in.start(), in.end());
        if (booked + in.peopleCount() > cap) {
            throw new AppException(ErrorCode.CONFLICT, "Không đủ chỗ: " + f.name() + " chỉ còn " + Math.max(0, cap - booked)
                    + "/" + cap + " chỗ trong khung giờ này.");
        }
        String status = "CONFIRMED".equalsIgnoreCase(String.valueOf(ConfigService.read(c, "booking.default_status")).trim())
                ? "CONFIRMED" : "PENDING";
        Session s = Session.current();
        UUID id = BookingRepository.insert(c, in.residentId(), in.facilityId(), slotId, in.start(), in.end(), in.peopleCount(),
                status, Sql.blank(in.note()) ? null : in.note().trim(), s == null ? null : s.userId());
        BookingRow row = BookingRepository.findRow(c, id);
        Map<String, Object> d = Sql.details("facility", f.code(), "resident", row.residentCode(), "start", in.start().toString(),
                "end", in.end().toString(), "people", in.peopleCount(), "status", status, "cardAuth", auth != null);
        Audit.logCritical(c, "BOOKING_CREATED", "BOOKING", row.code(), Audit.SUCCESS, d);
        return row;
    }

    /** PENDING -> CONFIRMED. */
    public BookingRow confirm(UUID bookingId) {
        Guard.require(Permission.BOOKING_MANAGE);
        return Db.tx(c -> {
            BookingRepository.Raw b = requireBooking(c, bookingId);
            if (!"PENDING".equals(b.status())) {
                throw new AppException(ErrorCode.INVALID_STATE, "CONFIRMED".equals(b.status())
                        ? "Booking " + b.code() + " đã được xác nhận."
                        : "Chỉ xác nhận được booking PENDING (booking " + b.code() + " đang " + b.status() + ").");
            }
            BookingRepository.confirm(c, bookingId);
            Audit.logCritical(c, "BOOKING_CONFIRMED", "BOOKING", b.code(), Audit.SUCCESS, Sql.details("from", "PENDING", "to", "CONFIRMED"));
            return BookingRepository.findRow(c, bookingId);
        });
    }

    /** Hủy booking PENDING/CONFIRMED (bắt buộc lý do); chỗ được giải phóng ngay vì chỉ PENDING/CONFIRMED được tính. */
    public BookingRow cancel(UUID bookingId, String reason) {
        Guard.require(Permission.BOOKING_MANAGE);
        if (Sql.blank(reason)) throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng nhập lý do hủy booking.");
        String why = reason.trim();
        return Db.tx(c -> {
            BookingRepository.Raw b = requireBooking(c, bookingId);
            if (!"PENDING".equals(b.status()) && !"CONFIRMED".equals(b.status())) {
                throw new AppException(ErrorCode.INVALID_STATE, "Không thể hủy booking " + b.code() + " đang ở trạng thái " + b.status() + ".");
            }
            if (com.smartresident.facility.repo.UsageRepository.findByBooking(c, bookingId) != null) {
                throw new AppException(ErrorCode.INVALID_STATE, "Booking " + b.code() + " đã check-in, không thể hủy.");
            }
            Session s = Session.current();
            BookingRepository.cancel(c, bookingId, why, s == null ? null : s.userId());
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("from", b.status());
            d.put("reason", why);
            Audit.logCritical(c, "BOOKING_CANCELLED", "BOOKING", b.code(), Audit.SUCCESS, d);
            return BookingRepository.findRow(c, bookingId);
        });
    }

    // ---- tra cứu --------------------------------------------------------------------------------

    public Page<BookingRow> search(BookingFilter filter, int page, int pageSize) {
        Guard.requireAny(Permission.FACILITY_VIEW, Permission.BOOKING_MANAGE);
        int size = Page.clampSize(pageSize);
        int pg = Math.max(1, page);
        return Db.tx(c -> BookingRepository.search(c, filter, pg, size));
    }

    public BookingDetail detail(UUID bookingId) {
        Guard.requireAny(Permission.FACILITY_VIEW, Permission.BOOKING_MANAGE);
        return Db.tx(c -> {
            BookingDetail d = bookingId == null ? null : BookingRepository.detail(c, bookingId);
            if (d == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy booking.");
            return d;
        });
    }

    // ---- nội bộ ---------------------------------------------------------------------------------

    private static BookingRepository.Raw requireBooking(Connection c, UUID id) throws SQLException {
        if (id == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Thiếu mã booking.");
        BookingRepository.Raw b = BookingRepository.findRaw(c, id, true);
        if (b == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy booking.");
        return b;
    }

    private static void validateInput(BookingInput in) {
        if (in == null || in.residentId() == null || in.facilityId() == null || in.start() == null || in.end() == null) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng chọn cư dân, tiện ích và khung giờ.");
        }
        if (in.peopleCount() < 1) throw new AppException(ErrorCode.VALIDATION_ERROR, "Số người phải lớn hơn 0.");
        if (!in.end().isAfter(in.start())) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Giờ kết thúc phải lớn hơn giờ bắt đầu.");
        }
        boolean endsAtMidnight = in.end().toLocalTime().equals(LocalTime.MIDNIGHT)
                && in.end().toLocalDate().equals(in.start().toLocalDate().plusDays(1));   // 24:00 của ngày bắt đầu
        if (!in.start().toLocalDate().equals(in.end().toLocalDate()) && !endsAtMidnight) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Booking phải bắt đầu và kết thúc trong cùng một ngày.");
        }
        if (in.note() != null && in.note().length() > 500) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Ghi chú tối đa 500 ký tự.");
        }
    }

    private static void checkAuth(CardAuthResult auth, UUID residentId, UUID cardId) {
        if (!auth.holderAuthenticated() || auth.operation() != Operation.CARD_AUTH) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Cần xác thực chủ thẻ (PIN + chữ ký) cho booking.");
        }
        if (!auth.isValidNow()) {
            throw new AppException(ErrorCode.CHALLENGE_EXPIRED, "Phiên xác thực thẻ đã hết hạn. Vui lòng xác thực lại.");
        }
        if (!residentId.equals(auth.residentId()) || !cardId.equals(auth.cardId())) {
            throw new AppException(ErrorCode.CARD_MISMATCH, "Thẻ đã xác thực không phải thẻ của cư dân đặt lịch.");
        }
    }

    /** Khung giờ áp dụng cho ngày: ưu tiên khung theo thứ trên khung mọi ngày cùng giờ bắt đầu; không có -> sinh khung 1 giờ. */
    static List<FacilitySlot> applicableSlots(List<FacilitySlot> all, Facility f, LocalDate date) {
        int dow = date.getDayOfWeek().getValue();
        Map<LocalTime, FacilitySlot> byStart = new java.util.TreeMap<>();
        for (FacilitySlot s : all) {
            if (!"ACTIVE".equals(s.status())) continue;
            if (s.dayOfWeek() != null && s.dayOfWeek() != dow) continue;
            FacilitySlot cur = byStart.get(s.startTime());
            if (cur == null || (cur.dayOfWeek() == null && s.dayOfWeek() != null)) byStart.put(s.startTime(), s);
        }
        List<FacilitySlot> out = new ArrayList<>(byStart.values());
        if (all.isEmpty()) {
            LocalTime t = f.openTime();
            while (t.isBefore(f.closeTime())) {
                LocalTime e = t.plusHours(1);
                if (e.isAfter(f.closeTime()) || e.isBefore(t)) e = f.closeTime();
                out.add(new FacilitySlot(null, f.facilityId(), null, t, e, null, "ACTIVE"));
                if (!e.isAfter(t) || e.equals(f.closeTime())) break;
                t = e;
            }
        }
        return out;
    }
}
