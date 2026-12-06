package com.smartresident.servicereq.service;

import com.smartresident.audit.Audit;
import com.smartresident.db.Db;
import com.smartresident.db.Page;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.security.Session;
import com.smartresident.servicereq.model.*;
import com.smartresident.servicereq.repo.ServiceRequestRepository;
import com.smartresident.servicereq.repo.ServiceRequestRepository.Core;
import com.smartresident.servicereq.repo.ServiceRequestRepository.ResidentRef;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Yêu cầu dịch vụ (FR-23). Quyền: xem/tìm/chi tiết = SERVICE_REQUEST_VIEW (nội dung nhạy cảm chỉ người có quyền này xem);
 * tạo = SERVICE_REQUEST_CREATE; đổi trạng thái = SERVICE_REQUEST_UPDATE; phân công + danh sách nhân viên = SERVICE_REQUEST_ASSIGN.
 *
 * <p>Máy trạng thái ({@link RequestStatus}): NEW -> ASSIGNED -> IN_PROGRESS -> RESOLVED -> CLOSED, mở lại RESOLVED -> IN_PROGRESS
 * (bắt buộc ghi chú). NEW -> ASSIGNED chỉ qua {@link #assign}. Mỗi thay đổi ghi một dòng service_request_history (bất biến:
 * DB chặn UPDATE/DELETE) với người thực hiện, thời điểm, ghi chú. Chuyển không hợp lệ -> INVALID_STATE.
 */
public class ServiceRequestService {

    private static final Pattern CATEGORY = Pattern.compile("[A-Za-z_]{2,30}");

    // ================================================================== tạo

    /** Tạo yêu cầu: mã SR-xxxx (DB), trạng thái NEW, lịch sử "tạo". */
    public RequestRow create(RequestInput in) {
        Session s = Guard.require(Permission.SERVICE_REQUEST_CREATE);
        if (in == null) throw invalid("Thiếu dữ liệu yêu cầu.");
        if (in.residentId() == null) throw invalid("Phải chọn cư dân.");
        String title = text(in.title(), 200, "Tiêu đề", true);
        String desc = text(in.description(), 4000, "Mô tả", false);
        String cat = text(in.category(), 30, "Loại yêu cầu", true);
        if (!CATEGORY.matcher(cat).matches()) throw invalid("Loại yêu cầu không hợp lệ.");
        cat = cat.toUpperCase(Locale.ROOT);
        String prio;
        try {
            prio = in.priority() == null || in.priority().isBlank() ? RequestPriority.NORMAL.name() : RequestPriority.parse(in.priority()).name();
        } catch (IllegalArgumentException e) {
            throw invalid("Mức ưu tiên không hợp lệ (LOW/NORMAL/HIGH/URGENT).");
        }
        final String category = cat;
        return Db.tx(c -> {
            ResidentRef r = ServiceRequestRepository.findResident(c, in.residentId());
            if (r == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy cư dân.");
            if (!"ACTIVE".equals(r.status())) throw invalid("Cư dân không ở trạng thái hoạt động.");
            UUID apt = in.apartmentId() != null ? in.apartmentId() : r.apartmentId();
            if (in.apartmentId() != null && !ServiceRequestRepository.apartmentExists(c, in.apartmentId())) {
                throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy căn hộ.");
            }
            UUID id = ServiceRequestRepository.insert(c, in.residentId(), apt, category, title, desc, prio, s.userId());
            ServiceRequestRepository.addHistory(c, id, null, RequestStatus.NEW.name(), "Tạo yêu cầu", s.userId());
            RequestRow row = ServiceRequestRepository.findRow(c, id);
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("category", category);
            d.put("priority", prio);
            d.put("resident", row.residentCode());
            Audit.log(c, "SERVICE_REQUEST_CREATE", "SERVICE_REQUEST", row.requestCode(), Audit.SUCCESS, d);
            return row;
        });
    }

    // ================================================================== phân công / trạng thái

    /** Phân công theo nhân viên hoặc bộ phận (ít nhất một). Không ghi chú. Xem {@link #assign(UUID, UUID, String, String)}. */
    public RequestRow assign(UUID requestId, UUID userId, String dept) { return assign(requestId, userId, dept, null); }

    /**
     * Phân công (SERVICE_REQUEST_ASSIGN). {@code userId} phải là user ACTIVE; {@code dept} bộ phận (≤ 60 ký tự); ít nhất một
     * trong hai. NEW -> ASSIGNED; khi đang ASSIGNED/IN_PROGRESS chỉ đổi người phụ trách (giữ trạng thái, vẫn ghi lịch sử
     * from == to). RESOLVED/CLOSED -> INVALID_STATE.
     */
    public RequestRow assign(UUID requestId, UUID userId, String dept, String note) {
        Session s = Guard.require(Permission.SERVICE_REQUEST_ASSIGN);
        if (requestId == null) throw invalid("Thiếu mã yêu cầu.");
        String d = text(dept, 60, "Bộ phận phụ trách", false);
        if (userId == null && d == null) throw invalid("Phải chọn nhân viên hoặc bộ phận phụ trách.");
        String n = text(note, 1000, "Ghi chú", false);
        return Db.tx(c -> {
            Core q = ServiceRequestRepository.lock(c, requestId);
            if (q == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy yêu cầu dịch vụ.");
            RequestStatus from = RequestStatus.parse(q.status());
            if (from != RequestStatus.NEW && from != RequestStatus.ASSIGNED && from != RequestStatus.IN_PROGRESS) {
                throw new AppException(ErrorCode.INVALID_STATE, "Yêu cầu " + q.requestCode() + " đã " + from + ", không thể phân công lại.");
            }
            String who = null;
            if (userId != null) {
                String[] u = ServiceRequestRepository.findUser(c, userId);
                if (u == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy nhân viên.");
                if (!"ACTIVE".equals(u[1])) throw invalid("Nhân viên được chọn không ở trạng thái hoạt động.");
                who = u[0];
            }
            RequestStatus to = from == RequestStatus.NEW ? RequestStatus.ASSIGNED : from;
            ServiceRequestRepository.updateAssignment(c, requestId, userId, d, to.name());
            String label = (d != null ? d : "") + (d != null && who != null ? " - " : "") + (who != null ? who : "");
            String hist = (n != null ? n + " | " : "") + "Phân công: " + label;
            ServiceRequestRepository.addHistory(c, requestId, from.name(), to.name(), hist, s.userId());
            Map<String, Object> det = new LinkedHashMap<>();
            det.put("before", from.name());
            det.put("after", to.name());
            det.put("dept", d);
            det.put("assignee", who);
            Audit.log(c, "SERVICE_REQUEST_ASSIGN", "SERVICE_REQUEST", q.requestCode(), Audit.SUCCESS, det);
            return ServiceRequestRepository.findRow(c, requestId);
        });
    }

    public RequestRow changeStatus(UUID requestId, String newStatus, String note) {
        RequestStatus to;
        try {
            to = RequestStatus.parse(newStatus);
        } catch (IllegalArgumentException e) {
            Guard.require(Permission.SERVICE_REQUEST_UPDATE);
            throw invalid("Trạng thái không hợp lệ.");
        }
        return changeStatus(requestId, to, note);
    }

    /**
     * Đổi trạng thái theo máy trạng thái (SERVICE_REQUEST_UPDATE); ghi lịch sử mỗi lần (người, thời điểm, ghi chú).
     * Chuyển không hợp lệ (nhảy cóc, lùi, từ CLOSED, hoặc NEW -> ASSIGNED: dùng {@link #assign}) -> INVALID_STATE.
     * Mở lại RESOLVED -> IN_PROGRESS bắt buộc có ghi chú. RESOLVED đặt resolved_at; CLOSED đặt closed_at.
     */
    public RequestRow changeStatus(UUID requestId, RequestStatus newStatus, String note) {
        Session s = Guard.require(Permission.SERVICE_REQUEST_UPDATE);
        if (requestId == null || newStatus == null) throw invalid("Thiếu yêu cầu hoặc trạng thái mới.");
        String n = text(note, 1000, "Ghi chú", false);
        return Db.tx(c -> {
            Core q = ServiceRequestRepository.lock(c, requestId);
            if (q == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy yêu cầu dịch vụ.");
            RequestStatus from = RequestStatus.parse(q.status());
            if (!from.canMoveTo(newStatus)) {
                throw new AppException(ErrorCode.INVALID_STATE, "Không thể chuyển yêu cầu " + q.requestCode() + " từ " + from + " sang " + newStatus + ".");
            }
            if (newStatus == RequestStatus.ASSIGNED) {
                throw new AppException(ErrorCode.INVALID_STATE, "Hãy dùng chức năng Phân công để chuyển yêu cầu sang ASSIGNED.");
            }
            if (from == RequestStatus.RESOLVED && newStatus == RequestStatus.IN_PROGRESS && n == null) {
                throw invalid("Phải ghi chú lý do khi mở lại yêu cầu đã xử lý.");
            }
            ServiceRequestRepository.updateStatus(c, requestId, newStatus.name());
            ServiceRequestRepository.addHistory(c, requestId, from.name(), newStatus.name(), n, s.userId());
            Map<String, Object> det = new LinkedHashMap<>();
            det.put("before", from.name());
            det.put("after", newStatus.name());
            Audit.log(c, "SERVICE_REQUEST_STATUS", "SERVICE_REQUEST", q.requestCode(), Audit.SUCCESS, det);
            return ServiceRequestRepository.findRow(c, requestId);
        });
    }

    // ================================================================== tra cứu

    /** Tìm kiếm phân trang (mới tạo trước). Cần SERVICE_REQUEST_VIEW. */
    public Page<RequestRow> search(RequestFilter f, int page, int pageSize) {
        Guard.require(Permission.SERVICE_REQUEST_VIEW);
        RequestFilter flt = f == null ? RequestFilter.none() : f;
        try {
            if (flt.status() != null && !flt.status().isBlank()) RequestStatus.parse(flt.status());
            if (flt.priority() != null && !flt.priority().isBlank()) RequestPriority.parse(flt.priority());
        } catch (IllegalArgumentException e) {
            throw invalid("Bộ lọc trạng thái/ưu tiên không hợp lệ.");
        }
        int size = Page.clampSize(pageSize);
        int pg = Math.max(1, page);
        return Db.tx(c -> ServiceRequestRepository.search(c, flt, pg, size));
    }

    /** Chi tiết + lịch sử xử lý (cũ -> mới). Cần SERVICE_REQUEST_VIEW. */
    public RequestDetail detail(UUID requestId) {
        Guard.require(Permission.SERVICE_REQUEST_VIEW);
        if (requestId == null) throw invalid("Thiếu mã yêu cầu.");
        return Db.tx(c -> {
            RequestRow row = ServiceRequestRepository.findRow(c, requestId);
            if (row == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy yêu cầu dịch vụ.");
            String[] dc = ServiceRequestRepository.descriptionAndCreator(c, requestId);
            return new RequestDetail(row, dc == null ? null : dc[0], dc == null ? null : dc[1], ServiceRequestRepository.history(c, requestId));
        });
    }

    /** Nhân viên ACTIVE có thể xử lý yêu cầu (có quyền SERVICE_REQUEST_UPDATE) để chọn khi phân công. Cần SERVICE_REQUEST_ASSIGN. */
    public List<StaffOption> staffForAssignment() {
        Guard.require(Permission.SERVICE_REQUEST_ASSIGN);
        return Db.tx(ServiceRequestRepository::staff);
    }

    // ================================================================== nội bộ

    private static AppException invalid(String msg) { return new AppException(ErrorCode.VALIDATION_ERROR, msg); }

    private static String text(String s, int max, String label, boolean required) {
        String t = s == null ? null : s.trim();
        if (t != null && t.isEmpty()) t = null;
        if (t == null) {
            if (required) throw invalid(label + " không được để trống.");
            return null;
        }
        if (t.length() > max) throw invalid(label + " quá dài (tối đa " + max + " ký tự).");
        return t;
    }
}
