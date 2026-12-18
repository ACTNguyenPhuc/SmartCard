package com.smartresident.security;

import java.util.EnumSet;
import java.util.Set;

import static com.smartresident.security.Role.*;

/**
 * Danh mục quyền (permission.permission_code) và ma trận role -> permission (đặc tả 3.2).
 * Đây là NGUỒN SỰ THẬT duy nhất; database/seed.sql phải seed đúng bảng này.
 * Kiểm tra quyền thật ở service layer: Guard.require(Permission.X). UI chỉ ẩn/hiện nút.
 * Lưu ý: CARD_SELF chỉ thuộc RESIDENT (ADMIN không có) - cư dân chỉ thao tác trên thẻ của chính mình.
 */
public enum Permission {
    // --- Quản trị ---
    USER_MANAGE("Quản lý user / role", ADMIN),
    CONFIG_MANAGE("Cấu hình hệ thống", ADMIN),
    AUDIT_VIEW("Xem audit log (theo phạm vi)", ADMIN, MANAGER),
    AUDIT_VIEW_ALL("Xem toàn bộ audit log", ADMIN),

    // --- Cư dân / căn hộ ---
    RESIDENT_LOOKUP("Tra cứu cư dân (thông tin tối thiểu)", ADMIN, MANAGER, RECEPTION, SECURITY, FINANCE, FACILITY),
    RESIDENT_VIEW("Xem hồ sơ cư dân", ADMIN, MANAGER),
    RESIDENT_CREATE("Tạo cư dân", ADMIN, MANAGER),
    RESIDENT_UPDATE("Sửa cư dân / đổi trạng thái", ADMIN, MANAGER),
    APARTMENT_VIEW("Xem căn hộ", ADMIN, MANAGER),
    APARTMENT_MANAGE("Quản lý căn hộ", ADMIN, MANAGER),

    // --- Thẻ ---
    CARD_READ("Kết nối reader / đọc thẻ", ADMIN, MANAGER, RECEPTION, SECURITY, FINANCE, FACILITY),
    CARD_VERIFY("Xác thực PIN / challenge", ADMIN, MANAGER, RECEPTION, SECURITY, FINANCE, FACILITY),
    CARD_VIEW("Xem danh sách / chi tiết thẻ", ADMIN, MANAGER, SECURITY),
    CARD_ISSUE("Cấp phát / cá thể hóa thẻ", ADMIN, MANAGER),
    CARD_BLOCK("Khóa thẻ", ADMIN, MANAGER, SECURITY),
    CARD_REVOKE("Thu hồi thẻ", ADMIN, MANAGER, SECURITY),
    CARD_UNBLOCK("Mở khóa PIN", ADMIN),
    CARD_SELF("Cư dân tự xem thẻ của mình / đổi PIN", RESIDENT),

    // --- Khôi phục khóa khi mất thẻ (docs/KEY_MANAGEMENT.md mục 5, 6) ---
    RECOVERY_REQUEST("Tạo yêu cầu khôi phục thẻ (kèm xác minh danh tính)", ADMIN, MANAGER, RECEPTION),
    RECOVERY_APPROVE("Phê duyệt / từ chối yêu cầu khôi phục", ADMIN),
    RECOVERY_EXECUTE("Thực hiện khôi phục Master Key sang thẻ mới", ADMIN),
    RECOVERY_KEY_MANAGE("Quản lý vòng đời khóa Recovery", ADMIN),

    // --- Tiện ích ---
    FACILITY_VIEW("Xem tiện ích / booking", ADMIN, MANAGER, SECURITY, FACILITY),
    FACILITY_MANAGE("Quản lý danh mục tiện ích", ADMIN, MANAGER),
    BOOKING_MANAGE("Tạo / hủy booking", ADMIN, MANAGER, SECURITY, FACILITY),
    FACILITY_CHECKIN("Check-in / check-out", ADMIN, MANAGER, SECURITY, FACILITY),
    FACILITY_OVERRIDE("Override check-in (có lý do)", ADMIN, MANAGER),

    // --- Ví / giao dịch ---
    WALLET_VIEW("Xem ví / giao dịch", ADMIN, FINANCE),
    WALLET_MANAGE("Tạo / quản lý ví", ADMIN, FINANCE),
    WALLET_TOPUP("Nạp tiền ví", ADMIN, FINANCE),
    WALLET_PAY("Thanh toán bằng thẻ", ADMIN, FINANCE),
    WALLET_REVERSE("Đảo giao dịch (REVERSAL)", ADMIN, FINANCE),
    FINANCE_REPORT("Báo cáo / đối soát tài chính", ADMIN, FINANCE),

    // --- Bưu phẩm ---
    PARCEL_VIEW("Xem bưu phẩm", ADMIN, MANAGER, RECEPTION),
    PARCEL_CREATE("Tiếp nhận bưu phẩm", ADMIN, MANAGER, RECEPTION),
    PARCEL_HANDOVER("Bàn giao bưu phẩm", ADMIN, MANAGER, RECEPTION),
    PARCEL_UNDO("Hoàn tác bàn giao", ADMIN, MANAGER),

    // --- Yêu cầu dịch vụ ---
    SERVICE_REQUEST_VIEW("Xem yêu cầu dịch vụ", ADMIN, MANAGER, RECEPTION, FACILITY),
    SERVICE_REQUEST_CREATE("Tạo yêu cầu dịch vụ", ADMIN, MANAGER, RECEPTION, FACILITY),
    SERVICE_REQUEST_UPDATE("Cập nhật / đổi trạng thái yêu cầu", ADMIN, MANAGER, RECEPTION, FACILITY),
    SERVICE_REQUEST_ASSIGN("Phân công yêu cầu", ADMIN, MANAGER),

    // --- Báo cáo / dashboard ---
    DASHBOARD_VIEW("Xem dashboard", ADMIN, MANAGER, RECEPTION, SECURITY, FINANCE, FACILITY),
    REPORT_VIEW("Xem báo cáo (theo phạm vi vai trò)", ADMIN, MANAGER, RECEPTION, SECURITY, FINANCE, FACILITY),
    REPORT_ALL("Xem mọi báo cáo", ADMIN, MANAGER);

    private final String description;
    private final Set<Role> roles;

    Permission(String description, Role first, Role... rest) {
        this.description = description;
        this.roles = EnumSet.of(first, rest);
    }

    public String code() { return name(); }
    public String description() { return description; }
    public Set<Role> roles() { return EnumSet.copyOf(roles); }
    public boolean grantedTo(Role role) { return roles.contains(role); }
}
