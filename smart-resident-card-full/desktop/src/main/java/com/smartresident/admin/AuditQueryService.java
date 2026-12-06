package com.smartresident.admin;

import com.smartresident.db.Db;
import com.smartresident.db.Page;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.security.Session;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Tra cứu audit_log (FR-26, UI-14). AUDIT_VIEW_ALL thấy tất cả; AUDIT_VIEW (Manager) không thấy bản ghi có
 * entity_type thuộc USER / CONFIG / AUTH (nhạy cảm quản trị). Chỉ đọc: audit_log bất biến.
 */
public class AuditQueryService {

    /** entity_type mà quyền AUDIT_VIEW (theo phạm vi) không được xem. */
    public static final List<String> RESTRICTED_ENTITY_TYPES = List.of("USER", "CONFIG", "AUTH");

    private static final String COLS = "a.audit_id, a.event_time, a.actor_id, a.actor_username, a.action, a.entity_type, "
            + "a.entity_id, a.outcome, a.correlation_id, a.workstation, a.details::text";

    public Page<AuditEntry> search(AuditFilter f, int page, int pageSize) {
        Session s = Guard.requireAny(Permission.AUDIT_VIEW, Permission.AUDIT_VIEW_ALL);
        boolean all = s.has(Permission.AUDIT_VIEW_ALL);
        AuditFilter flt = f == null ? AuditFilter.none() : f;
        int size = Page.clampSize(pageSize);
        int pg = Math.max(1, page);

        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (!all) where.append(" AND (a.entity_type IS NULL OR a.entity_type NOT IN ('USER','CONFIG','AUTH'))");
        if (notBlank(flt.actor())) { where.append(" AND a.actor_username ILIKE ? ESCAPE '\\'"); args.add(like(flt.actor())); }
        if (notBlank(flt.action())) { where.append(" AND upper(a.action) = upper(?)"); args.add(flt.action().trim()); }
        if (notBlank(flt.entityType())) { where.append(" AND upper(a.entity_type) = upper(?)"); args.add(flt.entityType().trim()); }
        if (notBlank(flt.entityId())) { where.append(" AND a.entity_id ILIKE ? ESCAPE '\\'"); args.add(like(flt.entityId())); }
        if (notBlank(flt.outcome())) { where.append(" AND upper(a.outcome) = upper(?)"); args.add(flt.outcome().trim()); }
        if (flt.from() != null) { where.append(" AND a.event_time >= ?"); args.add(Timestamp.valueOf(flt.from())); }
        if (flt.to() != null) { where.append(" AND a.event_time < ?"); args.add(Timestamp.valueOf(flt.to())); }

        return Db.tx(c -> {
            int total;
            try (PreparedStatement ps = c.prepareStatement("SELECT count(*) FROM audit_log a" + where)) {
                bind(ps, args, 1);
                try (ResultSet rs = ps.executeQuery()) { rs.next(); total = rs.getInt(1); }
            }
            List<AuditEntry> items = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT " + COLS + " FROM audit_log a" + where
                    + " ORDER BY a.event_time DESC, a.audit_id DESC LIMIT ? OFFSET ?")) {
                int i = bind(ps, args, 1);
                ps.setInt(i++, size);
                ps.setInt(i, Page.offset(pg, size));
                try (ResultSet rs = ps.executeQuery()) { while (rs.next()) items.add(map(rs)); }
            }
            return new Page<>(items, total, pg, size);
        });
    }

    /** Chi tiết một bản ghi (kèm JSON), áp dụng cùng phạm vi quyền. */
    public AuditEntry get(long auditId) {
        Session s = Guard.requireAny(Permission.AUDIT_VIEW, Permission.AUDIT_VIEW_ALL);
        boolean all = s.has(Permission.AUDIT_VIEW_ALL);
        return Db.tx(c -> {
            try (PreparedStatement ps = c.prepareStatement("SELECT " + COLS + " FROM audit_log a WHERE a.audit_id = ?"
                    + (all ? "" : " AND (a.entity_type IS NULL OR a.entity_type NOT IN ('USER','CONFIG','AUTH'))"))) {
                ps.setLong(1, auditId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy bản ghi audit.");
                    return map(rs);
                }
            }
        });
    }

    /** Các giá trị action đã xuất hiện (cho combo lọc). */
    public List<String> actions() { return distinct("action"); }

    /** Các entity_type đã xuất hiện (đã áp phạm vi quyền). */
    public List<String> entityTypes() {
        List<String> l = distinct("entity_type");
        if (!Guard.session().has(Permission.AUDIT_VIEW_ALL)) l.removeAll(RESTRICTED_ENTITY_TYPES);
        return l;
    }

    private List<String> distinct(String col) {
        Guard.requireAny(Permission.AUDIT_VIEW, Permission.AUDIT_VIEW_ALL);
        boolean all = Guard.session().has(Permission.AUDIT_VIEW_ALL);
        return Db.tx(c -> {
            List<String> out = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT DISTINCT a." + col + " FROM audit_log a WHERE a." + col + " IS NOT NULL"
                    + (all ? "" : " AND (a.entity_type IS NULL OR a.entity_type NOT IN ('USER','CONFIG','AUTH'))")
                    + " ORDER BY 1");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(rs.getString(1));
            }
            return out;
        });
    }

    // ---- dùng chung với UserService ------------------------------------------------------------

    static AuditEntry map(ResultSet rs) throws SQLException {
        Timestamp ts = rs.getTimestamp(2);
        return new AuditEntry(rs.getLong(1), ts == null ? null : ts.toLocalDateTime(), rs.getObject(3, UUID.class),
                rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8),
                rs.getString(9), rs.getString(10), rs.getString(11));
    }

    static String columns() { return COLS; }

    static String like(String s) {
        String t = s.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return "%" + t + "%";
    }

    static boolean notBlank(String s) { return s != null && !s.isBlank(); }

    static int bind(PreparedStatement ps, List<Object> args, int start) throws SQLException {
        int i = start;
        for (Object a : args) ps.setObject(i++, a);
        return i;
    }

}
