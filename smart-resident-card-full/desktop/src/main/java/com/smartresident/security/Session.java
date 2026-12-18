package com.smartresident.security;

import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

/**
 * Phiên làm việc trong bộ nhớ (FR-01/02). Một phiên tại một thời điểm.
 * AuthService.login() gọi {@link #start}; logout() gọi {@link #end}.
 */
public final class Session {
    private static volatile Session current;

    private final UUID userId;
    private final String username;
    private final String fullName;
    private final Role role;
    private volatile Set<Permission> permissions;
    private final LocalDateTime loginAt = LocalDateTime.now();
    private final String workstation;
    private volatile UUID sessionRecordId;   // user_session.session_id nếu có ghi vào DB
    private final UUID residentId;                    // app_user.resident_id (tài khoản RESIDENT), nếu có
    private volatile boolean mustChangePassword;      // app_user.must_change_password: bắt buộc đổi mật khẩu tạm

    private Session(UUID userId, String username, String fullName, Role role, String workstation,
                    UUID residentId, boolean mustChangePassword) {
        this.residentId = residentId;
        this.mustChangePassword = mustChangePassword;
        this.userId = userId;
        this.username = username;
        this.fullName = fullName;
        this.role = role;
        this.workstation = workstation;
        this.permissions = com.smartresident.admin.PermissionStore.effective(role);   // quyền hiệu lực (DB), mặc định nếu lỗi
    }

    /** Áp dụng ngay quyền mới (khi ma trận phân quyền của vai trò này vừa được chỉnh sửa). */
    public void refreshPermissions(Set<Permission> p) { this.permissions = p.isEmpty() ? EnumSet.noneOf(Permission.class) : EnumSet.copyOf(p); }

    public static Session start(UUID userId, String username, String fullName, Role role, String workstation) {
        return start(userId, username, fullName, role, workstation, null, false);
    }

    /** Bắt đầu phiên kèm liên kết cư dân và cờ "phải đổi mật khẩu" (AuthService.login dùng). */
    public static Session start(UUID userId, String username, String fullName, Role role, String workstation,
                                UUID residentId, boolean mustChangePassword) {
        Session s = new Session(userId, username, fullName, role, workstation, residentId, mustChangePassword);
        current = s;
        return s;
    }

    /** Hủy phiên: sau đó current() == null và mọi Guard.require đều từ chối. */
    public static void end() { current = null; }

    public static Session current() { return current; }
    public static boolean isActive() { return current != null; }

    public UUID userId() { return userId; }
    public String username() { return username; }
    public String fullName() { return fullName; }
    public Role role() { return role; }
    public LocalDateTime loginAt() { return loginAt; }
    public String workstation() { return workstation; }
    public UUID sessionRecordId() { return sessionRecordId; }
    public void sessionRecordId(UUID id) { this.sessionRecordId = id; }
    /** Cư dân gắn với tài khoản (chỉ tài khoản RESIDENT); null với nhân viên. */
    public UUID residentId() { return residentId; }
    /** true: đang dùng mật khẩu tạm; Guard.require từ chối mọi thao tác tới khi AuthService.changePassword xong. */
    public boolean mustChangePassword() { return mustChangePassword; }
    /** Chỉ AuthService.changePassword gọi sau khi đã ghi DB thành công. */
    public void clearMustChangePassword() { this.mustChangePassword = false; }
    public boolean has(Permission p) { return permissions.contains(p); }
    public Set<Permission> permissions() { Set<Permission> p = permissions; return p.isEmpty() ? EnumSet.noneOf(Permission.class) : EnumSet.copyOf(p); }
}
