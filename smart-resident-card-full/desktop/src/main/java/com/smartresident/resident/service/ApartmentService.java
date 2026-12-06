package com.smartresident.resident.service;

import com.smartresident.audit.Audit;
import com.smartresident.db.Db;
import com.smartresident.db.Page;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.resident.model.Apartment;
import com.smartresident.resident.model.ApartmentFilter;
import com.smartresident.resident.model.ApartmentInput;
import com.smartresident.resident.model.ApartmentRow;
import com.smartresident.resident.model.Building;
import com.smartresident.resident.model.ResidentRow;
import com.smartresident.resident.repo.ApartmentRepository;
import com.smartresident.resident.repo.BuildingRepository;
import com.smartresident.resident.repo.ResidentRepository;
import com.smartresident.resident.repo.SqlUtil;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Quản lý căn hộ (FR-04). Xem: APARTMENT_VIEW; ghi: APARTMENT_MANAGE. Mã căn duy nhất trong phạm vi tòa
 * (trùng -> AppException CONFLICT). KHÔNG có thao tác xóa: chỉ chuyển ACTIVE/INACTIVE ({@link #setStatus}).
 */
public class ApartmentService {

    private static final Pattern CODE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,19}");

    private final ApartmentRepository apartments = new ApartmentRepository();
    private final BuildingRepository buildings = new BuildingRepository();
    private final ResidentRepository residents = new ResidentRepository();

    public List<Building> listBuildings() {
        Guard.require(Permission.APARTMENT_VIEW);
        return Db.tx(c -> buildings.list(c, false));
    }

    /** Tìm kiếm/lọc căn hộ theo tòa, tầng, mã căn, trạng thái; sắp theo tòa, tầng, mã căn. page từ 1. */
    public Page<ApartmentRow> search(ApartmentFilter filter, int page, int pageSize) {
        Guard.require(Permission.APARTMENT_VIEW);
        int size = Page.clampSize(pageSize);
        int pg = Math.max(1, page);
        ApartmentFilter f = filter == null ? ApartmentFilter.none()
                : new ApartmentFilter(SqlUtil.trimToNull(filter.keyword()), filter.buildingId(), filter.floor(), SqlUtil.trimToNull(filter.status()));
        if (f.status() != null && !f.status().equalsIgnoreCase("ACTIVE") && !f.status().equalsIgnoreCase("INACTIVE")) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Trạng thái lọc không hợp lệ.");
        }
        return Db.tx(c -> new Page<>(apartments.search(c, f, size, Page.offset(pg, size)), apartments.count(c, f), pg, size));
    }

    public ApartmentRow get(UUID id) {
        Guard.require(Permission.APARTMENT_VIEW);
        return Db.tx(c -> require(apartments.rowOf(c, id)));
    }

    /** Cư dân đang liên kết với căn hộ (trạng thái khác INACTIVE). */
    public List<ResidentRow> residentsOf(UUID apartmentId) {
        Guard.require(Permission.APARTMENT_VIEW);
        return Db.tx(c -> {
            require(apartments.rowOf(c, apartmentId));
            return residents.byApartment(c, apartmentId);
        });
    }

    public ApartmentRow create(ApartmentInput in) {
        Guard.require(Permission.APARTMENT_MANAGE);
        Valid v = validate(in);
        String status = v.status == null ? "ACTIVE" : v.status;
        return Db.tx(c -> {
            Building b = requireBuilding(c, v.buildingId);
            if (!"ACTIVE".equals(b.status())) {
                throw new AppException(ErrorCode.VALIDATION_ERROR, "Tòa " + b.code() + " đang INACTIVE, không thể thêm căn hộ.");
            }
            ensureUnique(c, b, v.code, null);
            UUID id = apartments.insert(c, v.buildingId, v.code, v.floor, v.area, status);
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("building", b.code());
            d.put("floor", v.floor);
            d.put("status", status);
            Audit.logCritical(c, "APARTMENT_CREATE", "APARTMENT", v.code, Audit.SUCCESS, d);
            return apartments.rowOf(c, id);
        });
    }

    public ApartmentRow update(UUID id, ApartmentInput in) {
        Guard.require(Permission.APARTMENT_MANAGE);
        Valid v = validate(in);
        return Db.tx(c -> {
            Apartment old = require(apartments.find(c, id, true));
            Building b = requireBuilding(c, v.buildingId);
            if (!v.buildingId.equals(old.buildingId()) && !"ACTIVE".equals(b.status())) {
                throw new AppException(ErrorCode.VALIDATION_ERROR, "Tòa " + b.code() + " đang INACTIVE.");
            }
            ensureUnique(c, b, v.code, id);
            apartments.update(c, id, v.buildingId, v.code, v.floor, v.area);
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("building", b.code());
            d.put("floor", v.floor);
            if (!old.code().equals(v.code)) d.put("oldCode", old.code());
            Audit.logCritical(c, "APARTMENT_UPDATE", "APARTMENT", v.code, Audit.SUCCESS, d);
            if (v.status != null && !v.status.equals(old.status())) applyStatus(c, old.id(), v.code, old.status(), v.status);
            return apartments.rowOf(c, id);
        });
    }

    /**
     * Chỉ ACTIVE/INACTIVE (không xóa). Chuyển INACTIVE khi còn cư dân liên kết vẫn được phép nhưng UI nên cảnh báo
     * (số cư dân nằm trong {@link ApartmentRow#residentCount()}).
     */
    public ApartmentRow setStatus(UUID id, String newStatus) {
        Guard.require(Permission.APARTMENT_MANAGE);
        String ns = newStatus == null ? "" : newStatus.trim().toUpperCase();
        if (!ns.equals("ACTIVE") && !ns.equals("INACTIVE")) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Căn hộ chỉ có thể chuyển ACTIVE hoặc INACTIVE (không xóa).");
        }
        return Db.tx(c -> {
            Apartment old = require(apartments.find(c, id, true));
            if (old.status().equals(ns)) throw new AppException(ErrorCode.INVALID_STATE, "Căn hộ đã ở trạng thái " + ns + ".");
            applyStatus(c, id, old.code(), old.status(), ns);
            return apartments.rowOf(c, id);
        });
    }

    // ---- nội bộ ------------------------------------------------------------------------------

    private void applyStatus(java.sql.Connection c, UUID id, String code, String from, String to) throws java.sql.SQLException {
        apartments.setStatus(c, id, to);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("from", from);
        d.put("to", to);
        Audit.logCritical(c, "APARTMENT_STATUS_CHANGE", "APARTMENT", code, Audit.SUCCESS, d);
    }

    private void ensureUnique(java.sql.Connection c, Building b, String code, UUID except) throws java.sql.SQLException {
        if (apartments.codeTaken(c, b.id(), code, except)) {
            throw new AppException(ErrorCode.CONFLICT, "Mã căn " + code + " đã tồn tại trong tòa " + b.code() + ". Vui lòng nhập mã khác.");
        }
    }

    private Building requireBuilding(java.sql.Connection c, UUID id) throws java.sql.SQLException {
        Building b = id == null ? null : buildings.find(c, id);
        if (b == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Tòa nhà không tồn tại. Vui lòng chọn lại.");
        return b;
    }

    private record Valid(UUID buildingId, String code, int floor, BigDecimal area, String status) {}

    private static Valid validate(ApartmentInput in) {
        if (in == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Thiếu dữ liệu căn hộ.");
        if (in.buildingId() == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng chọn tòa.");
        String code = SqlUtil.trimToNull(in.code());
        if (code == null || !CODE.matcher(code).matches()) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Mã căn là bắt buộc (chữ, số, '-', '.', '_'; tối đa 20 ký tự).");
        }
        code = code.toUpperCase();
        if (in.floor() < -5 || in.floor() > 200) throw new AppException(ErrorCode.VALIDATION_ERROR, "Tầng phải trong khoảng -5 đến 200.");
        BigDecimal area = in.areaM2();
        if (area != null && (area.signum() <= 0 || area.compareTo(new BigDecimal("999999.99")) > 0)) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Diện tích phải lớn hơn 0.");
        }
        String st = SqlUtil.trimToNull(in.status());
        if (st != null) {
            st = st.toUpperCase();
            if (!st.equals("ACTIVE") && !st.equals("INACTIVE")) throw new AppException(ErrorCode.VALIDATION_ERROR, "Trạng thái căn hộ không hợp lệ.");
        }
        return new Valid(in.buildingId(), code, in.floor(), area, st);
    }

    private static ApartmentRow require(ApartmentRow r) {
        if (r == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy căn hộ.");
        return r;
    }

    private static Apartment require(Apartment a) {
        if (a == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy căn hộ.");
        return a;
    }
}
