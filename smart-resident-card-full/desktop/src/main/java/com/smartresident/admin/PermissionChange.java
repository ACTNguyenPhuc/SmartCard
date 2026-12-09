package com.smartresident.admin;

/** Một thay đổi ô ma trận: cấp ({@code grant = true}) hoặc thu hồi quyền cho vai trò. */
public record PermissionChange(String roleCode, String permissionCode, boolean grant) {}
