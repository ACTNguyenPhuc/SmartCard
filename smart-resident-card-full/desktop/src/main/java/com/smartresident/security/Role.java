package com.smartresident.security;

/** Vai trò nhân viên (đặc tả mục 3.2). Mã lưu trong app_role.role_code. */
public enum Role {
    ADMIN("Quản trị hệ thống"),
    MANAGER("Ban quản lý"),
    RECEPTION("Lễ tân"),
    SECURITY("Nhân viên an ninh"),
    FINANCE("Thu ngân / tài chính"),
    FACILITY("Nhân viên tiện ích");

    private final String label;
    Role(String label) { this.label = label; }
    public String label() { return label; }

    public static Role fromCode(String code) {
        if (code == null) throw new IllegalArgumentException("role code null");
        String c = code.trim().toUpperCase();
        if (c.equals("FACILITY_STAFF")) c = "FACILITY";
        return Role.valueOf(c);
    }
}
