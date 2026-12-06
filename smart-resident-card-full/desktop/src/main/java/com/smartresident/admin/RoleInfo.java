package com.smartresident.admin;

import java.util.UUID;

/** Vai trò (app_role). */
public record RoleInfo(UUID roleId, String roleCode, String roleName, String description) {}
