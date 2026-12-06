package com.smartresident.report.service;

import com.smartresident.db.Db;
import com.smartresident.report.model.DashboardKpis;
import com.smartresident.report.model.DashboardSection;
import com.smartresident.report.model.DayPoint;
import com.smartresident.report.model.RecentTransaction;
import com.smartresident.report.model.UpcomingBooking;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.security.Session;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Dashboard (FR-25, UI-02). Cần DASHBOARD_VIEW (mọi vai trò); từng khối yêu cầu thêm quyền nghiệp vụ, khối không đủ quyền
 * trả về null (UI ẩn khối), xem {@link DashboardSection}. Theo vai trò:
 * <ul>
 *   <li>Admin/Manager: tất cả khối trừ giao dịch ví với Manager (Manager không có WALLET_VIEW);</li>
 *   <li>Reception: cư dân, bưu phẩm chờ nhận; Security: cư dân, thẻ, booking; Finance: cư dân, giao dịch + giao dịch gần đây;
 *       Facility: cư dân, booking + booking sắp tới.</li>
 * </ul>
 * Mọi truy vấn là đếm/ LIMIT trên chỉ mục, nhanh với dữ liệu demo (NFR-01). Mỗi kết quả có thời điểm truy vấn.
 */
public class DashboardService {

    /** Các khối người dùng hiện tại được xem. */
    public Set<DashboardSection> visibleSections() {
        Session s = Guard.require(Permission.DASHBOARD_VIEW);
        Set<DashboardSection> out = EnumSet.noneOf(DashboardSection.class);
        for (DashboardSection d : DashboardSection.values()) if (s.has(d.required())) out.add(d);
        return out;
    }

    public DashboardKpis kpis() {
        Session s = Guard.require(Permission.DASHBOARD_VIEW);
        boolean res = s.has(DashboardSection.RESIDENTS.required());
        boolean card = s.has(DashboardSection.CARDS.required());
        boolean bk = s.has(DashboardSection.BOOKINGS.required());
        boolean tx = s.has(DashboardSection.TRANSACTIONS.required());
        boolean pc = s.has(DashboardSection.PARCELS.required());
        return Db.tx(c -> {
            Long residents = res ? one(c, "SELECT count(*) FROM resident WHERE status = 'ACTIVE'") : null;
            Long active = null, blocked = null;
            if (card) {
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT count(*) FILTER (WHERE status = 'ACTIVE'), count(*) FILTER (WHERE status = 'BLOCKED') FROM resident_card");
                     ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    active = rs.getLong(1);
                    blocked = rs.getLong(2);
                }
            }
            Long bookings = bk ? one(c, "SELECT count(*) FROM facility_booking WHERE start_at >= CURRENT_DATE "
                    + "AND start_at < CURRENT_DATE + 1 AND status <> 'CANCELLED'") : null;
            Long txs = tx ? one(c, "SELECT count(*) FROM wallet_transaction WHERE created_at >= CURRENT_DATE "
                    + "AND created_at < CURRENT_DATE + 1") : null;
            Long parcels = pc ? one(c, "SELECT count(*) FROM parcel WHERE status = 'RECEIVED'") : null;
            return new DashboardKpis(residents, active, blocked, bookings, txs, parcels, LocalDateTime.now());
        });
    }

    /** Booking PENDING/CONFIRMED chưa kết thúc, sớm nhất trước; null nếu không có FACILITY_VIEW. */
    public List<UpcomingBooking> upcomingBookings(int limit) {
        Session s = Guard.require(Permission.DASHBOARD_VIEW);
        if (!s.has(DashboardSection.UPCOMING_BOOKINGS.required())) return null;
        int n = clamp(limit);
        return Db.tx(c -> {
            List<UpcomingBooking> out = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT b.booking_code, r.full_name, f.name, b.start_at, b.end_at, b.status "
                            + "FROM facility_booking b JOIN resident r ON r.resident_id = b.resident_id "
                            + "JOIN facility f ON f.facility_id = b.facility_id "
                            + "WHERE b.status IN ('PENDING','CONFIRMED') AND b.end_at >= now() "
                            + "ORDER BY b.start_at ASC, b.booking_code ASC LIMIT ?")) {
                ps.setInt(1, n);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) out.add(new UpcomingBooking(rs.getString(1), rs.getString(2), rs.getString(3),
                            ts(rs, 4), ts(rs, 5), rs.getString(6)));
                }
            }
            return out;
        });
    }

    /** Giao dịch ví mới nhất; null nếu không có WALLET_VIEW (vd Reception, Manager). */
    public List<RecentTransaction> recentTransactions(int limit) {
        Session s = Guard.require(Permission.DASHBOARD_VIEW);
        if (!s.has(DashboardSection.RECENT_TRANSACTIONS.required())) return null;
        int n = clamp(limit);
        return Db.tx(c -> {
            List<RecentTransaction> out = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT tx_code, type, CASE direction WHEN 'CREDIT' THEN amount ELSE -amount END, created_at, status "
                            + "FROM wallet_transaction ORDER BY created_at DESC, tx_code DESC LIMIT ?")) {
                ps.setInt(1, n);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        BigDecimal amt = rs.getBigDecimal(3);
                        out.add(new RecentTransaction(rs.getString(1), rs.getString(2), amt, ts(rs, 4), rs.getString(5)));
                    }
                }
            }
            return out;
        });
    }

    /**
     * Số booking (không tính CANCELLED) theo ngày, từ 3 ngày trước đến 3 ngày sau hôm nay (7 điểm, hôm nay ở giữa);
     * null nếu không có FACILITY_VIEW.
     */
    public List<DayPoint> bookingTrend() {
        Session s = Guard.require(Permission.DASHBOARD_VIEW);
        if (!s.has(DashboardSection.BOOKINGS.required())) return null;
        return Db.tx(c -> {
            List<DayPoint> out = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT d::date, count(b.status) FILTER (WHERE b.status <> 'CANCELLED') "
                            + "FROM generate_series(CURRENT_DATE - 3, CURRENT_DATE + 3, interval '1 day') d "
                            + "LEFT JOIN facility_booking b ON b.start_at >= d AND b.start_at < d + interval '1 day' "
                            + "GROUP BY d ORDER BY d");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(new DayPoint(rs.getDate(1).toLocalDate(), rs.getLong(2), 0));
            }
            return out;
        });
    }

    /**
     * Tiền vào (a = CREDIT) / tiền ra (b = DEBIT) của giao dịch APPROVED theo ngày, 7 ngày gần nhất (hôm nay ở cuối);
     * null nếu không có WALLET_VIEW.
     */
    public List<DayPoint> walletTrend() {
        Session s = Guard.require(Permission.DASHBOARD_VIEW);
        if (!s.has(DashboardSection.TRANSACTIONS.required())) return null;
        return Db.tx(c -> {
            List<DayPoint> out = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT d::date, COALESCE(sum(t.amount) FILTER (WHERE t.direction = 'CREDIT'), 0), "
                            + "COALESCE(sum(t.amount) FILTER (WHERE t.direction = 'DEBIT'), 0) "
                            + "FROM generate_series(CURRENT_DATE - 6, CURRENT_DATE, interval '1 day') d "
                            + "LEFT JOIN wallet_transaction t ON t.status = 'APPROVED' AND t.created_at >= d "
                            + "AND t.created_at < d + interval '1 day' GROUP BY d ORDER BY d");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(new DayPoint(rs.getDate(1).toLocalDate(),
                        rs.getBigDecimal(2).doubleValue(), rs.getBigDecimal(3).doubleValue()));
            }
            return out;
        });
    }

    /** Số thẻ theo trạng thái (ACTIVE, BLOCKED, PENDING...), chỉ trạng thái có thẻ; null nếu không có CARD_VIEW. */
    public Map<String, Long> cardStatusBreakdown() {
        Session s = Guard.require(Permission.DASHBOARD_VIEW);
        if (!s.has(DashboardSection.CARDS.required())) return null;
        return Db.tx(c -> {
            Map<String, Long> out = new LinkedHashMap<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT status, count(*) FROM resident_card GROUP BY status ORDER BY count(*) DESC, status");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.put(rs.getString(1), rs.getLong(2));
            }
            return out;
        });
    }

    private static int clamp(int limit) { return limit <= 0 ? 5 : Math.min(limit, 50); }

    private static Long one(Connection c, String sql) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static LocalDateTime ts(ResultSet rs, int i) throws SQLException {
        Timestamp t = rs.getTimestamp(i);
        return t == null ? null : t.toLocalDateTime();
    }
}
