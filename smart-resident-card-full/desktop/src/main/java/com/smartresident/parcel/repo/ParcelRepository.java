package com.smartresident.parcel.repo;

import com.smartresident.db.Page;
import com.smartresident.parcel.model.*;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** JDBC cho parcel / parcel_handover / parcel_authorization. Mọi truy vấn dùng PreparedStatement; transaction do service quản lý. */
public final class ParcelRepository {

    /** Lõi bưu phẩm (đã khóa FOR UPDATE khi gọi {@link #lock}). */
    public record Core(UUID parcelId, String parcelCode, String trackingCode, String status,
                       UUID residentId, UUID apartmentId, String recipientName) {}

    private static final String SELECT =
            "SELECT p.parcel_id, p.parcel_code, p.tracking_code, p.courier, p.resident_id, r.resident_code, r.full_name, "
                    + "COALESCE(r.full_name, p.recipient_name), p.apartment_id, a.apartment_code, b.building_code, p.status, "
                    + "p.received_at, u.full_name, p.delivered_at, p.note, p.recipient_name "
                    + "FROM parcel p "
                    + "LEFT JOIN resident r ON r.resident_id = p.resident_id "
                    + "LEFT JOIN apartment a ON a.apartment_id = p.apartment_id "
                    + "LEFT JOIN building b ON b.building_id = a.building_id "
                    + "LEFT JOIN app_user u ON u.user_id = p.received_by ";

    private ParcelRepository() {}

    private static ParcelRow row(ResultSet rs) throws SQLException {
        return new ParcelRow(Sql.uuid(rs, 1), rs.getString(2), rs.getString(3), rs.getString(4),
                Sql.uuid(rs, 5), rs.getString(6), rs.getString(7), rs.getString(8),
                Sql.uuid(rs, 9), rs.getString(10), rs.getString(11), rs.getString(12),
                Sql.ts(rs, 13), rs.getString(14), Sql.ts(rs, 15), rs.getString(16));
    }

    public static ParcelRow findRow(Connection c, UUID parcelId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(SELECT + "WHERE p.parcel_id = ?")) {
            ps.setObject(1, parcelId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? row(rs) : null; }
        }
    }

    /** Khóa dòng bưu phẩm (FOR UPDATE); null nếu không tồn tại. */
    public static Core lock(Connection c, UUID parcelId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT parcel_id, parcel_code, tracking_code, status, resident_id, apartment_id, recipient_name "
                        + "FROM parcel WHERE parcel_id = ? FOR UPDATE")) {
            ps.setObject(1, parcelId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new Core(Sql.uuid(rs, 1), rs.getString(2), rs.getString(3), rs.getString(4),
                        Sql.uuid(rs, 5), Sql.uuid(rs, 6), rs.getString(7)) : null;
            }
        }
    }

    /**
     * Tìm kiếm phân trang. {@code statuses} null/rỗng = mọi trạng thái. {@code oldestFirst}: hàng đợi chờ (FIFO)
     * thay vì mới nhất trước.
     */
    public static Page<ParcelRow> search(Connection c, List<String> statuses, String keyword, LocalDate from, LocalDate to,
                                         boolean oldestFirst, int page, int pageSize) throws SQLException {
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (statuses != null && !statuses.isEmpty()) {
            where.append(" AND p.status IN (");
            for (int i = 0; i < statuses.size(); i++) { where.append(i == 0 ? "?" : ",?"); args.add(statuses.get(i)); }
            where.append(")");
        }
        if (!Sql.blank(keyword)) {
            where.append(" AND (p.parcel_code ILIKE ? ESCAPE '\\' OR p.tracking_code ILIKE ? ESCAPE '\\' "
                    + "OR r.full_name ILIKE ? ESCAPE '\\' OR r.resident_code ILIKE ? ESCAPE '\\' "
                    + "OR p.recipient_name ILIKE ? ESCAPE '\\' OR a.apartment_code ILIKE ? ESCAPE '\\')");
            String k = Sql.like(keyword);
            for (int i = 0; i < 6; i++) args.add(k);
        }
        if (from != null) { where.append(" AND p.received_at >= ?"); args.add(from.atStartOfDay()); }
        if (to != null) { where.append(" AND p.received_at < ?"); args.add(to.plusDays(1).atStartOfDay()); }

        int total;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT count(*) FROM parcel p LEFT JOIN resident r ON r.resident_id = p.resident_id "
                        + "LEFT JOIN apartment a ON a.apartment_id = p.apartment_id" + where)) {
            Sql.bind(ps, args, 1);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); total = rs.getInt(1); }
        }
        List<ParcelRow> items = new ArrayList<>();
        String order = oldestFirst ? " ORDER BY p.received_at ASC, p.parcel_code ASC" : " ORDER BY p.received_at DESC, p.parcel_code DESC";
        try (PreparedStatement ps = c.prepareStatement(SELECT + where + order + " LIMIT ? OFFSET ?")) {
            int i = Sql.bind(ps, args, 1);
            ps.setInt(i++, pageSize);
            ps.setInt(i, Page.offset(page, pageSize));
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) items.add(row(rs)); }
        }
        return new Page<>(items, total, Math.max(1, page), pageSize);
    }

    /** Ghi nhận bưu phẩm mới; trả parcel_id. {@code status} RECEIVED hoặc NEEDS_REVIEW. */
    public static UUID insert(Connection c, String tracking, String courier, UUID residentId, UUID apartmentId,
                              String recipientName, String status, LocalDateTime receivedAt, UUID receivedBy, String note) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO parcel(tracking_code, courier, resident_id, apartment_id, recipient_name, status, received_at, received_by, note) "
                        + "VALUES (?,?,?,?,?,?,?,?,?) RETURNING parcel_id")) {
            ps.setString(1, tracking);
            ps.setString(2, courier);
            ps.setObject(3, residentId);
            ps.setObject(4, apartmentId);
            ps.setString(5, recipientName);
            ps.setString(6, status);
            ps.setTimestamp(7, Timestamp.valueOf(receivedAt));
            ps.setObject(8, receivedBy);
            ps.setString(9, note);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return Sql.uuid(rs, 1); }
        }
    }

    /** Mã vận đơn trùng (không phân biệt hoa thường): trả (parcel_code, status) của các bưu phẩm đã có. */
    public static List<String[]> findByTracking(Connection c, String tracking) throws SQLException {
        List<String[]> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT parcel_code, status FROM parcel WHERE upper(tracking_code) = upper(?) ORDER BY received_at DESC")) {
            ps.setString(1, tracking);
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) out.add(new String[] {rs.getString(1), rs.getString(2)}); }
        }
        return out;
    }

    /** Khóa tư vấn theo mã vận đơn trong transaction: tránh hai lễ tân nhập trùng cùng lúc. */
    public static void lockTracking(Connection c, String tracking) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT pg_advisory_xact_lock(hashtext(?))")) {
            ps.setString(1, "parcel-tracking:" + tracking.toUpperCase());
            ps.execute();
        }
    }

    // ------------------------------------------------------------------ bàn giao

    public static UUID insertHandover(Connection c, UUID parcelId, UUID receiverResidentId, UUID authorizationId, UUID cardId,
                                      UUID signatureId, String result, String rejectReason, UUID handedBy, String note) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO parcel_handover(parcel_id, receiver_resident_id, authorization_id, card_id, signature_id, result, "
                        + "reject_reason, handed_by, note) VALUES (?,?,?,?,?,?,?,?,?) RETURNING handover_id")) {
            ps.setObject(1, parcelId);
            ps.setObject(2, receiverResidentId);
            ps.setObject(3, authorizationId);
            ps.setObject(4, cardId);
            ps.setObject(5, signatureId);
            ps.setString(6, result);
            ps.setString(7, rejectReason);
            ps.setObject(8, handedBy);
            ps.setString(9, note);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return Sql.uuid(rs, 1); }
        }
    }

    public static void markDelivered(Connection c, UUID parcelId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE parcel SET status = 'DELIVERED', delivered_at = now() WHERE parcel_id = ?")) {
            ps.setObject(1, parcelId);
            ps.executeUpdate();
        }
    }

    /** Hoàn tác: SUCCESS -> UNDONE (kèm người/ thời điểm/ lý do) và parcel DELIVERED -> RECEIVED. @return số dòng handover đã đổi. */
    public static int undoHandover(Connection c, UUID parcelId, UUID undoneBy, String reason) throws SQLException {
        int n;
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE parcel_handover SET result = 'UNDONE', undone_at = now(), undone_by = ?, undo_reason = ? "
                        + "WHERE parcel_id = ? AND result = 'SUCCESS'")) {
            ps.setObject(1, undoneBy);
            ps.setString(2, reason);
            ps.setObject(3, parcelId);
            n = ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE parcel SET status = 'RECEIVED', delivered_at = NULL WHERE parcel_id = ?")) {
            ps.setObject(1, parcelId);
            ps.executeUpdate();
        }
        return n;
    }

    public static List<HandoverRecord> handovers(Connection c, UUID parcelId) throws SQLException {
        List<HandoverRecord> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT h.handover_id, h.result, h.receiver_resident_id, r.full_name, h.authorization_id, h.card_id, rc.card_number, "
                        + "h.signature_id, h.handed_at, hb.full_name, h.reject_reason, h.undone_at, ub.full_name, h.undo_reason, h.note "
                        + "FROM parcel_handover h "
                        + "LEFT JOIN resident r ON r.resident_id = h.receiver_resident_id "
                        + "LEFT JOIN resident_card rc ON rc.card_id = h.card_id "
                        + "LEFT JOIN app_user hb ON hb.user_id = h.handed_by "
                        + "LEFT JOIN app_user ub ON ub.user_id = h.undone_by "
                        + "WHERE h.parcel_id = ? ORDER BY h.handed_at DESC, h.created_at DESC")) {
            ps.setObject(1, parcelId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new HandoverRecord(Sql.uuid(rs, 1), rs.getString(2), Sql.uuid(rs, 3), rs.getString(4),
                            Sql.uuid(rs, 5), Sql.uuid(rs, 6), rs.getString(7), Sql.uuid(rs, 8), Sql.ts(rs, 9),
                            rs.getString(10), rs.getString(11), Sql.ts(rs, 12), rs.getString(13), rs.getString(14), rs.getString(15)));
                }
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ ủy quyền

    private static final String AUTH_SELECT =
            "SELECT pa.authorization_id, pa.resident_id, ro.full_name, pa.authorized_resident_id, "
                    + "COALESCE(rd.full_name, pa.authorized_name), pa.authorized_phone, pa.parcel_id, p.parcel_code, "
                    + "pa.valid_from, pa.valid_to, "
                    + "CASE WHEN pa.status = 'ACTIVE' AND (pa.valid_to < now() OR pa.valid_from > now()) THEN 'EXPIRED' ELSE pa.status END, pa.note "
                    + "FROM parcel_authorization pa "
                    + "JOIN resident ro ON ro.resident_id = pa.resident_id "
                    + "LEFT JOIN resident rd ON rd.resident_id = pa.authorized_resident_id "
                    + "LEFT JOIN parcel p ON p.parcel_id = pa.parcel_id ";

    private static ParcelAuthorization auth(ResultSet rs) throws SQLException {
        return new ParcelAuthorization(Sql.uuid(rs, 1), Sql.uuid(rs, 2), rs.getString(3), Sql.uuid(rs, 4), rs.getString(5),
                rs.getString(6), Sql.uuid(rs, 7), rs.getString(8), Sql.ts(rs, 9), Sql.ts(rs, 10), rs.getString(11), rs.getString(12));
    }

    /** Ủy quyền áp dụng cho một bưu phẩm: của chủ bưu phẩm, chung hoặc riêng cho bưu phẩm này. */
    public static List<ParcelAuthorization> authorizationsForParcel(Connection c, UUID parcelId, UUID ownerResidentId) throws SQLException {
        List<ParcelAuthorization> out = new ArrayList<>();
        if (ownerResidentId == null) return out;
        try (PreparedStatement ps = c.prepareStatement(AUTH_SELECT
                + "WHERE pa.resident_id = ? AND (pa.parcel_id IS NULL OR pa.parcel_id = ?) ORDER BY pa.valid_from DESC")) {
            ps.setObject(1, ownerResidentId);
            ps.setObject(2, parcelId);
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) out.add(auth(rs)); }
        }
        return out;
    }

    public static List<ParcelAuthorization> authorizationsOfResident(Connection c, UUID residentId, boolean activeOnly) throws SQLException {
        List<ParcelAuthorization> out = new ArrayList<>();
        String extra = activeOnly ? " AND pa.status = 'ACTIVE' AND pa.valid_from <= now() AND (pa.valid_to IS NULL OR pa.valid_to >= now())" : "";
        try (PreparedStatement ps = c.prepareStatement(AUTH_SELECT + "WHERE pa.resident_id = ?" + extra + " ORDER BY pa.valid_from DESC")) {
            ps.setObject(1, residentId);
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) out.add(auth(rs)); }
        }
        return out;
    }

    public static ParcelAuthorization findAuthorization(Connection c, UUID authorizationId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(AUTH_SELECT + "WHERE pa.authorization_id = ?")) {
            ps.setObject(1, authorizationId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? auth(rs) : null; }
        }
    }

    /**
     * Ủy quyền ACTIVE còn hiệu lực cho người nhận (cư dân) với bưu phẩm này; null nếu không có.
     * Ưu tiên ủy quyền riêng cho bưu phẩm, rồi ủy quyền chung.
     */
    public static UUID activeAuthorizationFor(Connection c, UUID ownerResidentId, UUID delegateResidentId, UUID parcelId) throws SQLException {
        if (ownerResidentId == null || delegateResidentId == null) return null;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT authorization_id FROM parcel_authorization WHERE resident_id = ? AND authorized_resident_id = ? "
                        + "AND status = 'ACTIVE' AND valid_from <= now() AND (valid_to IS NULL OR valid_to >= now()) "
                        + "AND (parcel_id IS NULL OR parcel_id = ?) ORDER BY (parcel_id IS NULL) ASC, valid_from DESC LIMIT 1")) {
            ps.setObject(1, ownerResidentId);
            ps.setObject(2, delegateResidentId);
            ps.setObject(3, parcelId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? Sql.uuid(rs, 1) : null; }
        }
    }

    public static UUID insertAuthorization(Connection c, UUID residentId, UUID delegateResidentId, String delegateName, String phone,
                                           String idNumber, UUID parcelId, LocalDateTime validTo, String note, UUID createdBy) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO parcel_authorization(resident_id, authorized_resident_id, authorized_name, authorized_phone, authorized_id_number, "
                        + "parcel_id, valid_to, status, note, created_by) VALUES (?,?,?,?,?,?,?,'ACTIVE',?,?) RETURNING authorization_id")) {
            ps.setObject(1, residentId);
            ps.setObject(2, delegateResidentId);
            ps.setString(3, delegateName);
            ps.setString(4, phone);
            ps.setString(5, idNumber);
            ps.setObject(6, parcelId);
            ps.setTimestamp(7, Timestamp.valueOf(validTo));
            ps.setString(8, note);
            ps.setObject(9, createdBy);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return Sql.uuid(rs, 1); }
        }
    }

    public static int revokeAuthorization(Connection c, UUID authorizationId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE parcel_authorization SET status = 'REVOKED' WHERE authorization_id = ? AND status = 'ACTIVE'")) {
            ps.setObject(1, authorizationId);
            return ps.executeUpdate();
        }
    }

    // ------------------------------------------------------------------ tra cứu phụ trợ

    /** Cư dân (tối thiểu) theo id; null nếu không có. {@code status} ở phần tử cuối trong mảng phụ. */
    public record ResidentRef(UUID residentId, String code, String fullName, String status, UUID apartmentId, String apartmentCode) {}

    public static ResidentRef findResident(Connection c, UUID residentId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT r.resident_id, r.resident_code, r.full_name, r.status, r.apartment_id, a.apartment_code "
                        + "FROM resident r LEFT JOIN apartment a ON a.apartment_id = r.apartment_id WHERE r.resident_id = ?")) {
            ps.setObject(1, residentId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new ResidentRef(Sql.uuid(rs, 1), rs.getString(2), rs.getString(3), rs.getString(4),
                        Sql.uuid(rs, 5), rs.getString(6)) : null;
            }
        }
    }

    public static boolean apartmentExists(Connection c, UUID apartmentId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM apartment WHERE apartment_id = ?")) {
            ps.setObject(1, apartmentId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }

    public static List<ResidentOption> lookupResidents(Connection c, String keyword, int limit) throws SQLException {
        List<ResidentOption> out = new ArrayList<>();
        StringBuilder sql = new StringBuilder(
                "SELECT r.resident_id, r.resident_code, r.full_name, r.apartment_id, a.apartment_code "
                        + "FROM resident r LEFT JOIN apartment a ON a.apartment_id = r.apartment_id WHERE r.status = 'ACTIVE'");
        List<Object> args = new ArrayList<>();
        if (!Sql.blank(keyword)) {
            sql.append(" AND (r.full_name ILIKE ? ESCAPE '\\' OR r.resident_code ILIKE ? ESCAPE '\\' OR a.apartment_code ILIKE ? ESCAPE '\\')");
            String k = Sql.like(keyword);
            args.add(k); args.add(k); args.add(k);
        }
        sql.append(" ORDER BY r.full_name LIMIT ?");
        try (PreparedStatement ps = c.prepareStatement(sql.toString())) {
            int i = Sql.bind(ps, args, 1);
            ps.setInt(i, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(new ResidentOption(Sql.uuid(rs, 1), rs.getString(2), rs.getString(3), Sql.uuid(rs, 4), rs.getString(5)));
            }
        }
        return out;
    }

    public static List<ApartmentOption> lookupApartments(Connection c, String keyword, int limit) throws SQLException {
        List<ApartmentOption> out = new ArrayList<>();
        StringBuilder sql = new StringBuilder(
                "SELECT a.apartment_id, a.apartment_code, b.building_code FROM apartment a JOIN building b ON b.building_id = a.building_id "
                        + "WHERE a.status = 'ACTIVE'");
        List<Object> args = new ArrayList<>();
        if (!Sql.blank(keyword)) { sql.append(" AND a.apartment_code ILIKE ? ESCAPE '\\'"); args.add(Sql.like(keyword)); }
        sql.append(" ORDER BY a.apartment_code LIMIT ?");
        try (PreparedStatement ps = c.prepareStatement(sql.toString())) {
            int i = Sql.bind(ps, args, 1);
            ps.setInt(i, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(new ApartmentOption(Sql.uuid(rs, 1), rs.getString(2), rs.getString(3)));
            }
        }
        return out;
    }

    /** Thẻ theo id: (status, resident_id, card_number) hoặc null. */
    public record CardRef(UUID cardId, String status, UUID residentId, String cardNumber) {}

    public static CardRef findCard(Connection c, UUID cardId) throws SQLException {
        if (cardId == null) return null;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT card_id, status, resident_id, card_number FROM resident_card WHERE card_id = ?")) {
            ps.setObject(1, cardId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new CardRef(Sql.uuid(rs, 1), rs.getString(2), Sql.uuid(rs, 3), rs.getString(4)) : null;
            }
        }
    }

    /** Có challenge CARD_AUTHENTICATED (op PARCEL_HANDOVER) đã dùng gần đây cho thẻ này không (chống dựng CardAuthResult giả). */
    public static boolean recentAuthentication(Connection c, UUID cardId, int withinSeconds) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM card_challenge WHERE card_id = ? AND operation = 'PARCEL_HANDOVER' AND result = 'CARD_AUTHENTICATED' "
                        + "AND used_at IS NOT NULL AND used_at >= now() - make_interval(secs => ?) LIMIT 1")) {
            ps.setObject(1, cardId);
            ps.setInt(2, withinSeconds);
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }

    /** Bằng chứng chữ ký bàn giao: VERIFIED, đúng thẻ, đúng thao tác, transaction_id = parcelId, chưa gắn với lần bàn giao nào. */
    public record SignatureRef(UUID signatureId, UUID cardId, String operation, String verifyStatus, UUID transactionId,
                               byte[] payload, boolean alreadyUsed, boolean recent) {}

    public static SignatureRef findSignature(Connection c, UUID signatureId) throws SQLException {
        if (signatureId == null) return null;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT s.signature_id, s.card_id, s.operation, s.verify_status, s.transaction_id, s.payload, "
                        + "EXISTS (SELECT 1 FROM parcel_handover h WHERE h.signature_id = s.signature_id), "
                        + "s.created_at >= now() - interval '10 minutes' "
                        + "FROM signature_record s WHERE s.signature_id = ?")) {
            ps.setObject(1, signatureId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new SignatureRef(Sql.uuid(rs, 1), Sql.uuid(rs, 2), rs.getString(3), rs.getString(4),
                        Sql.uuid(rs, 5), rs.getBytes(6), rs.getBoolean(7), rs.getBoolean(8)) : null;
            }
        }
    }

    /** Cập nhật cư dân/căn hộ cho bưu phẩm NEEDS_REVIEW và đưa về RECEIVED. */
    public static void resolveReview(Connection c, UUID parcelId, UUID residentId, UUID apartmentId, String recipientName) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE parcel SET resident_id = ?, apartment_id = ?, recipient_name = COALESCE(?, recipient_name), status = 'RECEIVED' "
                        + "WHERE parcel_id = ? AND status = 'NEEDS_REVIEW'")) {
            ps.setObject(1, residentId);
            ps.setObject(2, apartmentId);
            ps.setString(3, recipientName);
            ps.setObject(4, parcelId);
            ps.executeUpdate();
        }
    }
}
