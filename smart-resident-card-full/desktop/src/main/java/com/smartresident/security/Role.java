package com.smartresident.security;

/** Vai trò (đặc tả mục 3.2: 6 vai trò nhân viên + RESIDENT của v2). Mã lưu trong app_role.role_code. */
public enum Role {
    ADMIN("Quản trị hệ thống"),
    MANAGER("Ban quản lý"),
    RECEPTION("Lễ tân"),
    SECURITY("Nhân viên an ninh"),
    FINANCE("Thu ngân / tài chính"),
    FACILITY("Nhân viên tiện ích"),
    /** Cư dân (tài khoản tự phục vụ thẻ). PHẢI đứng CUỐI enum: AuthService chọn vai trò chính theo ordinal nhỏ nhất. */
    RESIDENT("Cư dân");

    private final String label;
    Role(String label) { this.label = label; }
    public String label() { return label; }

    /** Vai trò nhân viên (mọi vai trò trừ RESIDENT). */
    public boolean isStaff() { return this != RESIDENT; }

    public static Role fromCode(String code) {
        if (code == null) throw new IllegalArgumentException("role code null");
        String c = code.trim().toUpperCase();
        if (c.equals("FACILITY_STAFF")) c = "FACILITY";
        return Role.valueOf(c);
    }
}
