package com.smartresident.resident.service;

import com.smartresident.audit.Audit;
import com.smartresident.db.Db;
import com.smartresident.db.Page;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.resident.model.Apartment;
import com.smartresident.resident.model.CardSummary;
import com.smartresident.resident.model.Resident;
import com.smartresident.resident.model.ResidentDetail;
import com.smartresident.resident.model.ResidentFilter;
import com.smartresident.resident.model.ResidentInput;
import com.smartresident.resident.model.ResidentLookup;
import com.smartresident.resident.model.ResidentRow;
import com.smartresident.resident.repo.ApartmentRepository;
import com.smartresident.resident.repo.ResidentRepository;
import com.smartresident.resident.repo.SqlUtil;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Quản lý hồ sơ cư dân (FR-03). Quyền: RESIDENT_VIEW (đọc), RESIDENT_CREATE, RESIDENT_UPDATE, RESIDENT_LOOKUP (tra cứu tối thiểu).
 * Không xóa vật lý; không lưu dữ liệu cá nhân lên chip. Mọi thao tác ghi đều audit (RESIDENT_CREATE / RESIDENT_UPDATE /
 * RESIDENT_STATUS_CHANGE) trong cùng transaction, fail-closed.
 *
 * <p>Đổi trạng thái sang INACTIVE/SUSPENDED khi cư dân còn thẻ sống (PREPARING/PENDING/ACTIVE/BLOCKED): phải truyền
 * {@code confirmCardImpact=true}, nếu không ném INVALID_STATE kèm cảnh báo (UI hỏi lại người dùng rồi gọi lại với cờ = true).
 */
public class ResidentService {

    public static final Set<String> STATUSES = Set.of("ACTIVE", "INACTIVE", "SUSPENDED");
    /** Giá trị hợp lệ của bộ lọc trạng thái thẻ (cộng "NONE" = chưa có thẻ). */
    static final Set<String> CARD_FILTERS = Set.of("PREPARING", "PENDING", "ACTIVE", "BLOCKED", "REVOKED", "PERSONALIZATION_FAILED",
            ResidentFilter.NO_CARD);

    private static final Pattern CODE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_-]{2,19}");
    private static final Pattern EMAIL = Pattern.compile("[^@\\s]+@[^@\\s]+\\.[^@\\s]+");
    private static final Pattern PHONE = Pattern.compile("[0-9+()\\-\\s.]{8,20}");

    private final ResidentRepository residents = new ResidentRepository();
    private final ApartmentRepository apartments = new ApartmentRepository();

    // ---- đọc ---------------------------------------------------------------------------------

    /** Tìm kiếm có phân trang (mặc định sắp xếp theo mã cư dân). page tính từ 1. */
    public Page<ResidentRow> search(ResidentFilter filter, int page, int pageSize) {
        Guard.require(Permission.RESIDENT_VIEW);
        int size = Page.clampSize(pageSize);
        int pg = Math.max(1, page);
        ResidentFilter f = normalize(filter);
        return Db.tx(c -> new Page<>(residents.search(c, f, size, Page.offset(pg, size)), residents.count(c, f), pg, size));
    }

    public ResidentDetail get(UUID id) {
        Guard.require(Permission.RESIDENT_VIEW);
        return Db.tx(c -> {
            Resident r = require(residents.find(c, id, false));
            Apartment apt = r.apartmentId() == null ? null : apartments.find(c, r.apartmentId(), false);
            List<CardSummary> cards = residents.allCards(c, id);
            CardSummary current = cards.stream().filter(CardSummary::live).findFirst().orElse(null);
            return new ResidentDetail(r, apt, current, cards);
        });
    }

    /** Dòng hiển thị của một cư dân (để làm mới đúng một hàng sau khi sửa). */
    public ResidentRow row(UUID id) {
        Guard.require(Permission.RESIDENT_VIEW);
        return Db.tx(c -> {
            ResidentRow r = residents.rowOf(c, id);
            if (r == null) throw notFound();
            return r;
        });
    }

    /** Tra cứu tối thiểu cho combobox (chỉ cư dân ACTIVE). q khớp mã / tên / mã căn hộ; limit mặc định 20, tối đa 100. */
    public List<ResidentLookup> lookup(String q, int limit) {
        Guard.require(Permission.RESIDENT_LOOKUP);
        return Db.tx(c -> residents.lookup(c, q, clampLimit(limit), true));
    }

    /** Như {@link #lookup} nhưng gồm cả cư dân INACTIVE/SUSPENDED (tra cứu lịch sử). */
    public List<ResidentLookup> lookupAny(String q, int limit) {
        Guard.require(Permission.RESIDENT_LOOKUP);
        return Db.tx(c -> residents.lookup(c, q, clampLimit(limit), false));
    }

    /** Cư dân ACTIVE và chưa có thẻ sống (bước 1 wizard cấp thẻ). */
    public List<ResidentLookup> eligibleForCard() { return eligibleForCard(null, 50); }

    public List<ResidentLookup> eligibleForCard(String q, int limit) {
        Guard.require(Permission.RESIDENT_LOOKUP);
        return Db.tx(c -> residents.eligibleForCard(c, q, clampLimit(limit)));
    }

    // ---- ghi ---------------------------------------------------------------------------------

    /** Tạo cư dân. Mã trùng -> CONFLICT; căn hộ phải tồn tại và ACTIVE. Trả hàng hiển thị của cư dân mới. */
    public ResidentRow create(ResidentInput in) {
        Guard.require(Permission.RESIDENT_CREATE);
        ResidentInput v = validate(in, true);
        String status = v.status() == null ? "ACTIVE" : v.status();
        String code = SqlUtil.trimToNull(v.code());
        return Db.tx(c -> {
            if (code != null && residents.codeTaken(c, code)) {
                throw new AppException(ErrorCode.CONFLICT, "Mã cư dân " + code.toUpperCase() + " đã tồn tại. Vui lòng nhập mã khác.");
            }
            checkIdNumber(c, v.idNumber(), null);
            checkApartment(c, v.apartmentId());
            UUID id;
            try {
                id = residents.insert(c, v, code == null ? null : code.toUpperCase(), status);
            } catch (java.sql.SQLException e) {
                if ("23505".equals(e.getSQLState())) {
                    throw new AppException(ErrorCode.CONFLICT, "Mã cư dân đã tồn tại. Vui lòng nhập mã khác.", e);
                }
                throw e;
            }
            ResidentRow row = residents.rowOf(c, id);
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("status", status);
            d.put("apartment", row.apartmentCode());
            Audit.logCritical(c, "RESIDENT_CREATE", "RESIDENT", row.code(), Audit.SUCCESS, d);
            return row;
        });
    }

    public ResidentRow update(UUID id, ResidentInput in) { return update(id, in, false); }

    /**
     * Cập nhật hồ sơ (không đổi mã). Nếu {@code in.status()} khác trạng thái hiện tại thì áp dụng như
     * {@link #changeStatus} (cần confirmCardImpact khi cư dân còn thẻ sống).
     */
    public ResidentRow update(UUID id, ResidentInput in, boolean confirmCardImpact) {
        Guard.require(Permission.RESIDENT_UPDATE);
        ResidentInput v = validate(in, false);
        return Db.tx(c -> {
            Resident old = require(residents.find(c, id, true));
            checkIdNumber(c, v.idNumber(), id);
            if (v.apartmentId() != null && !v.apartmentId().equals(old.apartmentId())) checkApartment(c, v.apartmentId());
            List<String> changed = new ArrayList<>();
            if (!Objects.equals(old.fullName(), v.fullName())) changed.add("fullName");
            if (!Objects.equals(old.dateOfBirth(), v.dateOfBirth())) changed.add("dateOfBirth");
            if (!Objects.equals(old.idNumber(), v.idNumber())) changed.add("idNumber");
            if (!Objects.equals(old.phone(), v.phone())) changed.add("phone");
            if (!Objects.equals(old.email(), v.email())) changed.add("email");
            if (!Objects.equals(old.apartmentId(), v.apartmentId())) changed.add("apartment");
            if (!Objects.equals(old.relation(), v.relation())) changed.add("relation");
            residents.update(c, id, v);
            if (!changed.isEmpty()) {
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("changedFields", changed);
                Audit.logCritical(c, "RESIDENT_UPDATE", "RESIDENT", old.code(), Audit.SUCCESS, d);
            }
            if (v.status() != null && !v.status().equals(old.status())) {
                applyStatus(c, old, v.status(), "Cập nhật hồ sơ", confirmCardImpact);
            }
            return residents.rowOf(c, id);
        });
    }

    /**
     * Đổi trạng thái cư dân. {@code reason} bắt buộc khi chuyển sang INACTIVE/SUSPENDED.
     *
     * @param confirmCardImpact phải true nếu cư dân còn thẻ sống và đang chuyển sang INACTIVE/SUSPENDED
     * @throws AppException INVALID_STATE (message cảnh báo, kèm số thẻ) khi thiếu xác nhận
     */
    public ResidentRow changeStatus(UUID id, String newStatus, String reason, boolean confirmCardImpact) {
        Guard.require(Permission.RESIDENT_UPDATE);
        String ns = newStatus == null ? "" : newStatus.trim().toUpperCase();
        if (!STATUSES.contains(ns)) throw new AppException(ErrorCode.VALIDATION_ERROR, "Trạng thái cư dân không hợp lệ.");
        String rs = SqlUtil.trimToNull(reason);
        if (!"ACTIVE".equals(ns) && rs == null) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng nhập lý do khi chuyển cư dân sang " + ns + ".");
        }
        if (rs != null && rs.length() > 255) throw new AppException(ErrorCode.VALIDATION_ERROR, "Lý do tối đa 255 ký tự.");
        return Db.tx(c -> {
            Resident old = require(residents.find(c, id, true));
            if (old.status().equals(ns)) {
                throw new AppException(ErrorCode.INVALID_STATE, "Cư dân đã ở trạng thái " + ns + ".");
            }
            applyStatus(c, old, ns, rs, confirmCardImpact);
            return residents.rowOf(c, id);
        });
    }

    // ---- nội bộ ------------------------------------------------------------------------------

    private void applyStatus(java.sql.Connection c, Resident old, String ns, String reason, boolean confirm) throws java.sql.SQLException {
        List<CardSummary> live = residents.liveCards(c, old.id());
        boolean leaving = "INACTIVE".equals(ns) || "SUSPENDED".equals(ns);
        if (leaving && !live.isEmpty() && !confirm) {
            String nums = String.join(", ", live.stream().map(k -> k.cardNumber() + " (" + k.status() + ")").toList());
            throw new AppException(ErrorCode.INVALID_STATE, "Cư dân " + old.code() + " còn thẻ đang sử dụng: " + nums
                    + ". Chuyển sang " + ns + " sẽ không tự khóa thẻ; hãy xác nhận và xử lý thẻ (khóa/thu hồi) riêng.");
        }
        residents.setStatus(c, old.id(), ns);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("from", old.status());
        d.put("to", ns);
        if (reason != null) d.put("reason", reason);
        d.put("liveCards", live.size());
        if (leaving && !live.isEmpty()) d.put("cardImpactConfirmed", true);
        Audit.logCritical(c, "RESIDENT_STATUS_CHANGE", "RESIDENT", old.code(), Audit.SUCCESS, d);
    }

    private void checkApartment(java.sql.Connection c, UUID apartmentId) throws java.sql.SQLException {
        if (apartmentId == null) return;
        Apartment a = apartments.find(c, apartmentId, false);
        if (a == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Căn hộ không tồn tại. Vui lòng chọn lại.");
        if (!"ACTIVE".equals(a.status())) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Căn hộ " + a.code() + " đang INACTIVE, không thể gán cư dân.");
        }
    }

    private void checkIdNumber(java.sql.Connection c, String idNumber, UUID except) throws java.sql.SQLException {
        if (idNumber == null) return;
        String owner = residents.idNumberOwner(c, idNumber, except);
        if (owner != null) {
            throw new AppException(ErrorCode.CONFLICT, "Giấy tờ định danh này đã được dùng cho cư dân " + owner + ".");
        }
    }

    private static ResidentInput validate(ResidentInput in, boolean creating) {
        if (in == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Thiếu dữ liệu cư dân.");
        String name = SqlUtil.trimToNull(in.fullName());
        if (name == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Họ tên là bắt buộc.");
        if (name.length() > 150) throw new AppException(ErrorCode.VALIDATION_ERROR, "Họ tên tối đa 150 ký tự.");
        String code = SqlUtil.trimToNull(in.code());
        if (creating && code != null && !CODE.matcher(code).matches()) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Mã cư dân chỉ gồm chữ, số, '-' hoặc '_' (3–20 ký tự).");
        }
        String phone = SqlUtil.trimToNull(in.phone());
        if (phone != null && !PHONE.matcher(phone).matches()) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Số điện thoại không đúng định dạng.");
        }
        String email = SqlUtil.trimToNull(in.email());
        if (email != null && (email.length() > 150 || !EMAIL.matcher(email).matches())) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Email không đúng định dạng.");
        }
        String idNo = SqlUtil.trimToNull(in.idNumber());
        if (idNo != null && idNo.length() > 30) throw new AppException(ErrorCode.VALIDATION_ERROR, "Giấy tờ định danh tối đa 30 ký tự.");
        String relation = SqlUtil.trimToNull(in.relation());
        if (relation != null && relation.length() > 30) throw new AppException(ErrorCode.VALIDATION_ERROR, "Quan hệ tối đa 30 ký tự.");
        LocalDate dob = in.dateOfBirth();
        if (dob != null && dob.isAfter(LocalDate.now())) throw new AppException(ErrorCode.VALIDATION_ERROR, "Ngày sinh không được ở tương lai.");
        String status = SqlUtil.trimToNull(in.status());
        if (status != null) {
            status = status.toUpperCase();
            if (!STATUSES.contains(status)) throw new AppException(ErrorCode.VALIDATION_ERROR, "Trạng thái cư dân không hợp lệ.");
        }
        return new ResidentInput(code, name, dob, idNo, phone, email, status, in.apartmentId(), relation);
    }

    private static ResidentFilter normalize(ResidentFilter f) {
        if (f == null) return ResidentFilter.none();
        String st = SqlUtil.trimToNull(f.status());
        if (st != null && !STATUSES.contains(st.toUpperCase())) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Trạng thái lọc không hợp lệ.");
        }
        String cs = SqlUtil.trimToNull(f.cardStatus());
        if (cs != null) {
            cs = cs.toUpperCase();
            if (!CARD_FILTERS.contains(cs)) throw new AppException(ErrorCode.VALIDATION_ERROR, "Trạng thái thẻ lọc không hợp lệ.");
        }
        return new ResidentFilter(SqlUtil.trimToNull(f.keyword()), st, f.buildingId(), f.apartmentId(), cs);
    }

    private static int clampLimit(int limit) { return limit <= 0 ? 20 : Math.min(limit, 100); }

    private static Resident require(Resident r) {
        if (r == null) throw notFound();
        return r;
    }

    private static AppException notFound() { return new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy cư dân."); }
}
