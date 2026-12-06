package com.smartresident.admin;

import java.util.List;

/**
 * Ma trận role x permission đọc từ DB (UI-12b). {@code granted[p][r]} = role thứ r có quyền thứ p
 * (chỉ số theo thứ tự của {@link #roles()} / {@link #permissions()}).
 */
public record PermissionMatrix(List<RoleInfo> roles, List<PermissionInfo> permissions, boolean[][] granted) {

    public PermissionMatrix {
        roles = List.copyOf(roles);
        permissions = List.copyOf(permissions);
    }

    public boolean granted(int permissionIndex, int roleIndex) { return granted[permissionIndex][roleIndex]; }

    public boolean has(String roleCode, String permissionCode) {
        int r = -1, p = -1;
        for (int i = 0; i < roles.size(); i++) if (roles.get(i).roleCode().equals(roleCode)) { r = i; break; }
        for (int i = 0; i < permissions.size(); i++) if (permissions.get(i).permissionCode().equals(permissionCode)) { p = i; break; }
        return r >= 0 && p >= 0 && granted[p][r];
    }
}
