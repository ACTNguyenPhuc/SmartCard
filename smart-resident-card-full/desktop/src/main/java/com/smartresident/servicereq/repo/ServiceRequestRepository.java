package com.smartresident.servicereq.repo;

import com.smartresident.db.Page;
import com.smartresident.servicereq.model.*;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** JDBC cho service_request / service_request_history. Chỉ PreparedStatement; transaction do service quản lý. */
public final class ServiceRequestRepository {
    private ServiceRequestRepository() {}

    /** Lõi yêu cầu (khóa FOR UPDATE khi gọi {@link #lock}). */
    public record Core(UUID requestId, String requestCode, String status, UUID assignedTo, String assignedDept) {}

    private static final String SELECT =
            "SELECT q.request_id, q.request_code, q.resident_id, r.resident_code, r.full_name, q.apartment_id, a.apartment_code, "
                    + "q.category, q.title, q.priority, q.status, q.assigned_to, au.full_name, q.assigned_dept, "
                    + "q.created_at, q.updated_at, q.resolved_at, q.closed_at "
                    + "FROM service_request q "
                    + "JOIN resident r ON r.resident_id = q.resident_id "
                    + "LEFT JOIN apartment a ON a.apartment_id = q.apartment_id "
                    + "LEFT JOIN app_user au ON au.user_id = q.assigned_to ";

    private static RequestRow row(ResultSet rs) throws SQLException {
        return new RequestRow(Sql.uuid(rs, 1), rs.getString(2), Sql.uuid(rs, 3), rs.getString(4), rs.getString(5),
                Sql.uuid(rs, 6), rs.getString(7), rs.getString(8), rs.getString(9), rs.getString(10), rs.getString(11),
                Sql.uuid(rs, 12), rs.getString(13), rs.getString(14), Sql.ts(rs, 15), Sql.ts(rs, 16), Sql.ts(rs, 17), Sql.ts(rs, 18));
    }

    public static RequestRow findRow(Connection c, UUID id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(SELECT + "WHERE q.request_id = ?")) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? row(rs) : null; }
        }
    }

    public static Core lock(Connection c, UUID id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT request_id, request_code, status, assigned_to, assigned_dept FROM service_request WHERE request_id = ? FOR UPDATE")) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new Core(Sql.uuid(rs, 1), rs.getString(2), rs.getString(3), Sql.uuid(rs, 4), rs.getString(5)) : null;
            }
        }
    }

    public static Page<RequestRow> search(Connection c, RequestFilter f, int page, int pageSize) throws SQLException {
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (!Sql.blank(f.status())) { where.append(" AND q.status = ?"); args.add(f.status().trim().toUpperCase()); }
        if (!Sql.blank(f.priority())) { where.append(" AND q.priority = ?"); args.add(f.priority().trim().toUpperCase()); }
        if (!Sql.blank(f.category())) { where.append(" AND q.category = ?"); args.add(f.category().trim().toUpperCase()); }
        if (f.assigneeId() != null) { where.append(" AND q.assigned_to = ?"); args.add(f.assigneeId()); }
        if (!Sql.blank(f.keyword())) {
            where.append(" AND (q.request_code ILIKE ? ESCAPE '\\' OR q.title ILIKE ? ESCAPE '\\' OR a.apartment_code ILIKE ? ESCAPE '\\' "
                    + "OR r.full_name ILIKE ? ESCAPE '\\' OR r.resident_code ILIKE ? ESCAPE '\\')");
            String k = Sql.like(f.keyword());
            for (int i = 0; i < 5; i++) args.add(k);
        }
        int total;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT count(*) FROM service_request q JOIN resident r ON r.resident_id = q.resident_id "
                        + "LEFT JOIN apartment a ON a.apartment_id = q.apartment_id" + where)) {
            Sql.bind(ps, args, 1);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); total = rs.getInt(1); }
        }
        List<RequestRow> items = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(SELECT + where
                + " ORDER BY q.created_at DESC, q.request_code DESC LIMIT ? OFFSET ?")) {
            int i = Sql.bind(ps, args, 1);
            ps.setInt(i++, pageSize);
            ps.setInt(i, Page.offset(page, pageSize));
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) items.add(row(rs)); }
        }
        return new Page<>(items, total, Math.max(1, page), pageSize);
    }

    public static UUID insert(Connection c, UUID residentId, UUID apartmentId, String category, String title, String description,
                              String priority, UUID createdBy) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO service_request(resident_id, apartment_id, category, title, description, priority, status, created_by) "
                        + "VALUES (?,?,?,?,?,?,'NEW',?) RETURNING request_id")) {
            ps.setObject(1, residentId);
            ps.setObject(2, apartmentId);
            ps.setString(3, category);
            ps.setString(4, title);
            ps.setString(5, description);
            ps.setString(6, priority);
            ps.setObject(7, createdBy);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return Sql.uuid(rs, 1); }
        }
    }

    public static void addHistory(Connection c, UUID requestId, String from, String to, String note, UUID by) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO service_request_history(request_id, from_status, to_status, note, changed_by) VALUES (?,?,?,?,?)")) {
            ps.setObject(1, requestId);
            ps.setString(2, from);
            ps.setString(3, to);
            ps.setString(4, note);
            ps.setObject(5, by);
            ps.executeUpdate();
        }
    }

    /** Đổi trạng thái; tự đặt resolved_at/closed_at (mở lại RESOLVED -> IN_PROGRESS xóa resolved_at). */
    public static void updateStatus(Connection c, UUID id, String to) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE service_request SET status = ?, "
                        + "resolved_at = CASE WHEN ? = 'RESOLVED' THEN now() WHEN ? = 'IN_PROGRESS' THEN NULL ELSE resolved_at END, "
                        + "closed_at = CASE WHEN ? = 'CLOSED' THEN now() ELSE closed_at END WHERE request_id = ?")) {
            ps.setString(1, to);
            ps.setString(2, to);
            ps.setString(3, to);
            ps.setString(4, to);
            ps.setObject(5, id);
            ps.executeUpdate();
        }
    }

    public static void updateAssignment(Connection c, UUID id, UUID userId, String dept, String newStatus) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE service_request SET assigned_to = ?, assigned_dept = ?, status = ? WHERE request_id = ?")) {
            ps.setObject(1, userId);
            ps.setString(2, dept);
            ps.setString(3, newStatus);
            ps.setObject(4, id);
            ps.executeUpdate();
        }
    }

    /** {description, createdByName} hoặc null nếu không có yêu cầu. */
    public static String[] descriptionAndCreator(Connection c, UUID id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT description, (SELECT full_name FROM app_user WHERE user_id = created_by) "
                + "FROM service_request WHERE request_id = ?")) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? new String[] {rs.getString(1), rs.getString(2)} : null; }
        }
    }

    public static List<RequestHistoryEntry> history(Connection c, UUID id) throws SQLException {
        List<RequestHistoryEntry> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT h.history_id, h.from_status, h.to_status, h.note, h.changed_by, u.full_name, h.changed_at "
                        + "FROM service_request_history h LEFT JOIN app_user u ON u.user_id = h.changed_by "
                        + "WHERE h.request_id = ? ORDER BY h.changed_at ASC, h.history_id ASC")) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new RequestHistoryEntry(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                            Sql.uuid(rs, 5), rs.getString(6), Sql.ts(rs, 7)));
                }
            }
        }
        return out;
    }

    /** Cư dân tối thiểu: (status, apartment_id) hoặc null. */
    public record ResidentRef(UUID residentId, String status, UUID apartmentId) {}

    public static ResidentRef findResident(Connection c, UUID residentId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT resident_id, status, apartment_id FROM resident WHERE resident_id = ?")) {
            ps.setObject(1, residentId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? new ResidentRef(Sql.uuid(rs, 1), rs.getString(2), Sql.uuid(rs, 3)) : null; }
        }
    }

    public static boolean apartmentExists(Connection c, UUID id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM apartment WHERE apartment_id = ?")) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }

    /** (full_name, status) của user hoặc null. */
    public static String[] findUser(Connection c, UUID userId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT full_name, status FROM app_user WHERE user_id = ?")) {
            ps.setObject(1, userId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? new String[] {rs.getString(1), rs.getString(2)} : null; }
        }
    }

    public static List<StaffOption> staff(Connection c) throws SQLException {
        List<StaffOption> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT u.user_id, u.username, u.full_name, string_agg(DISTINCT ro.role_code, ', ' ORDER BY ro.role_code) "
                        + "FROM app_user u "
                        + "JOIN user_role ur ON ur.user_id = u.user_id "
                        + "JOIN app_role ro ON ro.role_id = ur.role_id "
                        + "JOIN role_permission rp ON rp.role_id = ro.role_id "
                        + "JOIN permission p ON p.permission_id = rp.permission_id "
                        + "WHERE u.status = 'ACTIVE' AND p.permission_code = 'SERVICE_REQUEST_UPDATE' "
                        + "GROUP BY u.user_id, u.username, u.full_name ORDER BY u.full_name")) {
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(new StaffOption(Sql.uuid(rs, 1), rs.getString(2), rs.getString(3), rs.getString(4)));
            }
        }
        return out;
    }
}
