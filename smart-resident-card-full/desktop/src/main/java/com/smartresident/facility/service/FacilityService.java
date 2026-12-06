package com.smartresident.facility.service;

import com.smartresident.audit.Audit;
import com.smartresident.db.Db;
import com.smartresident.db.Page;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.facility.model.DayTime;
import com.smartresident.facility.model.Facility;
import com.smartresident.facility.model.FacilityInput;
import com.smartresident.facility.model.FacilityRow;
import com.smartresident.facility.model.FacilitySlot;
import com.smartresident.facility.model.SlotInput;
import com.smartresident.facility.repo.FacilityRepository;
import com.smartresident.facility.repo.Sql;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Danh mục tiện ích và khung giờ (FR-14). Xem: FACILITY_VIEW; tạo/sửa/đổi trạng thái/khung giờ: FACILITY_MANAGE.
 * Không xóa vật lý: chỉ chuyển ACTIVE / INACTIVE / MAINTENANCE.
 */
public class FacilityService {

    private static final Set<String> STATUSES = Set.of("ACTIVE", "INACTIVE", "MAINTENANCE");
    private static final Set<String> FEE_UNITS = Set.of("PER_USE", "PER_HOUR");

    // ---- đọc ------------------------------------------------------------------------------------

    /** Tìm kiếm/lọc có phân trang; keyword khớp mã/tên, type/status null hoặc rỗng = tất cả. */
    public Page<FacilityRow> search(String keyword, String type, String status, int page, int pageSize) {
        Guard.require(Permission.FACILITY_VIEW);
        int size = Page.clampSize(pageSize);
        int pg = Math.max(1, page);
        return Db.tx(c -> FacilityRepository.search(c, keyword, type, status, pg, size));
    }

    /** Các loại tiện ích hiện có (cho bộ lọc "Loại"). */
    public List<String> types() {
        Guard.require(Permission.FACILITY_VIEW);
        return Db.tx(FacilityRepository::types);
    }

    public Facility get(UUID facilityId) {
        Guard.require(Permission.FACILITY_VIEW);
        return Db.tx(c -> require(c, facilityId, false));
    }

    // ---- tạo / sửa ------------------------------------------------------------------------------

    public Facility create(FacilityInput in) {
        Guard.require(Permission.FACILITY_MANAGE);
        FacilityInput v = validate(in);
        String status = in.status() == null ? "ACTIVE" : checkStatus(in.status());
        return Db.tx(c -> {
            if (FacilityRepository.codeExists(c, v.code(), null)) {
                throw new AppException(ErrorCode.CONFLICT, "Mã tiện ích " + v.code() + " đã tồn tại. Vui lòng nhập mã khác.");
            }
            Facility f = FacilityRepository.insert(c, v, status);
            Audit.logCritical(c, "FACILITY_CREATED", "FACILITY", f.code(), Audit.SUCCESS,
                    Sql.details("name", f.name(), "type", f.type(), "capacity", f.capacity(), "hours", f.hours(),
                            "fee", f.fee(), "status", f.status()));
            return f;
        });
    }

    public Facility update(UUID facilityId, FacilityInput in) {
        Guard.require(Permission.FACILITY_MANAGE);
        FacilityInput v = validate(in);
        return Db.tx(c -> {
            Facility old = require(c, facilityId, true);
            if (FacilityRepository.codeExists(c, v.code(), facilityId)) {
                throw new AppException(ErrorCode.CONFLICT, "Mã tiện ích " + v.code() + " đã tồn tại. Vui lòng nhập mã khác.");
            }
            Facility f = FacilityRepository.update(c, facilityId, v);
            if (in.status() != null && !checkStatus(in.status()).equals(f.status())) {
                f = FacilityRepository.setStatus(c, facilityId, checkStatus(in.status()));
            }
            Audit.logCritical(c, "FACILITY_UPDATED", "FACILITY", f.code(), Audit.SUCCESS,
                    Sql.details("before", summary(old), "after", summary(f)));
            return f;
        });
    }

    /** ACTIVE / INACTIVE / MAINTENANCE. Booking tương lai đang có được giữ nguyên (chỉ báo số lượng trong audit). */
    public Facility setStatus(UUID facilityId, String status) {
        Guard.require(Permission.FACILITY_MANAGE);
        String st = checkStatus(status);
        return Db.tx(c -> {
            Facility old = require(c, facilityId, true);
            if (old.status().equals(st)) return old;
            Facility f = FacilityRepository.setStatus(c, facilityId, st);
            int pending = "ACTIVE".equals(st) ? 0 : FacilityRepository.futureActiveBookings(c, facilityId);
            Audit.logCritical(c, "FACILITY_STATUS_CHANGED", "FACILITY", f.code(), Audit.SUCCESS,
                    Sql.details("from", old.status(), "to", st, "futureActiveBookings", pending));
            return f;
        });
    }

    // ---- khung giờ ------------------------------------------------------------------------------

    public List<FacilitySlot> slots(UUID facilityId) {
        Guard.require(Permission.FACILITY_VIEW);
        return Db.tx(c -> {
            require(c, facilityId, false);
            return FacilityRepository.slots(c, facilityId);
        });
    }

    public FacilitySlot addSlot(UUID facilityId, SlotInput in) {
        Guard.require(Permission.FACILITY_MANAGE);
        return Db.tx(c -> {
            Facility f = require(c, facilityId, true);
            validateSlot(f, in);
            FacilitySlot s;
            try {
                s = FacilityRepository.insertSlot(c, facilityId, in);
            } catch (SQLException e) {
                throw slotError(e);
            }
            Audit.logCritical(c, "FACILITY_SLOT_CREATED", "FACILITY", f.code(), Audit.SUCCESS,
                    Sql.details("slot", s.label(), "day", s.dayLabel(), "capacity", s.capacity()));
            return s;
        });
    }

    public FacilitySlot updateSlot(UUID slotId, SlotInput in) {
        Guard.require(Permission.FACILITY_MANAGE);
        return Db.tx(c -> {
            FacilitySlot old = FacilityRepository.findSlot(c, slotId);
            if (old == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy khung giờ.");
            Facility f = require(c, old.facilityId(), true);
            validateSlot(f, in);
            FacilitySlot s;
            try {
                s = FacilityRepository.updateSlot(c, slotId, in);
            } catch (SQLException e) {
                throw slotError(e);
            }
            Audit.logCritical(c, "FACILITY_SLOT_UPDATED", "FACILITY", f.code(), Audit.SUCCESS,
                    Sql.details("before", old.label(), "after", s.label(), "capacity", s.capacity()));
            return s;
        });
    }

    /** Khung giờ không bị xóa: chỉ ACTIVE/INACTIVE. */
    public FacilitySlot setSlotStatus(UUID slotId, String status) {
        Guard.require(Permission.FACILITY_MANAGE);
        if (status == null || !Set.of("ACTIVE", "INACTIVE").contains(status.trim().toUpperCase())) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Trạng thái khung giờ phải là ACTIVE hoặc INACTIVE.");
        }
        String st = status.trim().toUpperCase();
        return Db.tx(c -> {
            FacilitySlot old = FacilityRepository.findSlot(c, slotId);
            if (old == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy khung giờ.");
            Facility f = require(c, old.facilityId(), true);
            FacilitySlot s = FacilityRepository.setSlotStatus(c, slotId, st);
            Audit.logCritical(c, "FACILITY_SLOT_STATUS_CHANGED", "FACILITY", f.code(), Audit.SUCCESS,
                    Sql.details("slot", s.label(), "from", old.status(), "to", st));
            return s;
        });
    }

    // ---- nội bộ ---------------------------------------------------------------------------------

    static Facility require(Connection c, UUID id, boolean lock) throws SQLException {
        if (id == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Thiếu mã tiện ích.");
        Facility f = FacilityRepository.find(c, id, lock);
        if (f == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy tiện ích.");
        return f;
    }

    private static String checkStatus(String s) {
        String st = s == null ? "" : s.trim().toUpperCase();
        if (!STATUSES.contains(st)) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Trạng thái tiện ích phải là ACTIVE, INACTIVE hoặc MAINTENANCE.");
        }
        return st;
    }

    private static String summary(Facility f) {
        return f.code() + "|" + f.name() + "|" + f.type() + "|cap=" + f.capacity() + "|" + f.hours() + "|fee=" + f.fee()
                + "|" + f.feeUnit() + "|walkIn=" + f.allowWalkIn() + "|" + f.status();
    }

    private static FacilityInput validate(FacilityInput in) {
        if (in == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Thiếu dữ liệu tiện ích.");
        String code = in.code() == null ? "" : in.code().trim();
        if (code.isEmpty() || code.length() > 20) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Mã tiện ích bắt buộc, tối đa 20 ký tự.");
        }
        String name = in.name() == null ? "" : in.name().trim();
        if (name.isEmpty() || name.length() > 150) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Tên tiện ích bắt buộc, tối đa 150 ký tự.");
        }
        String type = in.type() == null ? "" : in.type().trim();
        if (type.isEmpty() || type.length() > 30) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Loại tiện ích bắt buộc, tối đa 30 ký tự.");
        }
        String location = in.location() == null || in.location().isBlank() ? null : in.location().trim();
        if (location != null && location.length() > 150) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Vị trí tối đa 150 ký tự.");
        }
        if (in.capacity() <= 0) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Sức chứa phải là số nguyên dương.");
        }
        LocalTime open = in.openTime();
        LocalTime close = in.closeTime();
        if (open == null || close == null) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng nhập giờ mở và giờ đóng cửa.");
        }
        if (!close.isAfter(open)) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Giờ kết thúc phải lớn hơn giờ bắt đầu.");
        }
        BigDecimal fee = in.fee() == null ? BigDecimal.ZERO : in.fee();
        if (fee.signum() < 0) throw new AppException(ErrorCode.VALIDATION_ERROR, "Phí không được âm.");
        if (fee.scale() > 2) throw new AppException(ErrorCode.VALIDATION_ERROR, "Phí chỉ được có tối đa 2 chữ số thập phân.");
        String unit = in.feeUnit() == null || in.feeUnit().isBlank() ? "PER_USE" : in.feeUnit().trim().toUpperCase();
        if (!FEE_UNITS.contains(unit)) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Đơn vị phí phải là PER_USE hoặc PER_HOUR.");
        }
        return new FacilityInput(code, name, type, location, in.capacity(), DayTime.norm(open),
                DayTime.norm(close), fee, unit, in.allowWalkIn(),
                in.description() == null || in.description().isBlank() ? null : in.description().trim(), in.status());
    }

    private static void validateSlot(Facility f, SlotInput in) {
        if (in == null || in.startTime() == null || in.endTime() == null) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng nhập giờ bắt đầu và giờ kết thúc của khung giờ.");
        }
        if (!in.endTime().isAfter(in.startTime())) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Giờ kết thúc phải lớn hơn giờ bắt đầu.");
        }
        if (in.startTime().isBefore(f.openTime()) || in.endTime().isAfter(f.closeTime())) {
            throw new AppException(ErrorCode.VALIDATION_ERROR,
                    "Khung giờ phải nằm trong giờ mở cửa của tiện ích (" + f.hours() + ").");
        }
        if (in.dayOfWeek() != null && (in.dayOfWeek() < 1 || in.dayOfWeek() > 7)) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Thứ trong tuần phải từ 1 (Thứ hai) đến 7 (Chủ nhật).");
        }
        if (in.capacity() != null && in.capacity() <= 0) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Công suất khung giờ phải là số nguyên dương.");
        }
    }

    private static AppException slotError(SQLException e) {
        if ("23505".equals(e.getSQLState())) {
            return new AppException(ErrorCode.CONFLICT, "Đã có khung giờ bắt đầu cùng giờ (cùng ngày) của tiện ích này.", e);
        }
        return Db.translate(e);
    }
}
