package com.smartresident.ui.shell;

import com.smartresident.security.Permission;
import com.smartresident.security.Session;

/** 16 mục sidebar (ARCHITECTURE §5): nhãn, icon FA, quyền hiển thị, lớp màn hình trong com.smartresident.ui.screens. */
public enum NavItem {
    DASHBOARD("Dashboard", "gauge", Permission.DASHBOARD_VIEW, "DashboardScreen"),
    RESIDENTS("Cư dân", "users", Permission.RESIDENT_VIEW, "ResidentScreen"),
    APARTMENTS("Căn hộ", "building", Permission.APARTMENT_VIEW, "ApartmentScreen"),
    CARDS("Thẻ thông minh", "id-card", Permission.CARD_VIEW, "CardScreen"),
    CARD_VERIFY("Xác thực thẻ", "shield-halved", Permission.CARD_VERIFY, "CardVerifyScreen"),
    CARD_SELF("Thẻ của tôi", "id-badge", Permission.CARD_SELF, "ResidentCardScreen"),
    RECOVERY("Khôi phục thẻ", "rotate-left", Permission.RECOVERY_REQUEST, "RecoveryScreen"),
    FACILITIES("Tiện ích", "spa", Permission.FACILITY_VIEW, "FacilityScreen"),
    BOOKINGS("Booking / Check-in", "calendar-check", Permission.FACILITY_VIEW, "BookingScreen"),
    WALLET("Ví & thanh toán", "wallet", Permission.WALLET_VIEW, "WalletScreen"),
    PARCELS("Bưu phẩm", "box", Permission.PARCEL_VIEW, "ParcelScreen"),
    SERVICE_REQUESTS("Yêu cầu dịch vụ", "headset", Permission.SERVICE_REQUEST_VIEW, "ServiceRequestScreen"),
    USERS("Người dùng & phân quyền", "user-gear", Permission.USER_MANAGE, "UserScreen"),
    REPORTS("Báo cáo", "chart-column", Permission.REPORT_VIEW, "ReportScreen"),
    AUDIT("Audit log", "scroll", Permission.AUDIT_VIEW, "AuditScreen"),
    SETTINGS("Cấu hình", "gear", Permission.CONFIG_MANAGE, "SettingsScreen");

    public static final String SCREEN_PACKAGE = "com.smartresident.ui.screens.";

    private final String label, icon, screenClass;
    private final Permission permission;

    NavItem(String label, String icon, Permission permission, String screenClass) {
        this.label = label;
        this.icon = icon;
        this.permission = permission;
        this.screenClass = screenClass;
    }

    public String id() { return name(); }
    public String label() { return label; }
    public String icon() { return icon; }
    public Permission permission() { return permission; }
    public String screenClassName() { return screenClass; }
    public String fullClassName() { return SCREEN_PACKAGE + screenClass; }

    /** Phiên hiện tại có quyền xem mục này không. */
    public boolean visibleFor(Session s) { return s != null && s.has(permission); }
}
