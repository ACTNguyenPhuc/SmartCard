package com.smartresident.admin;

import java.util.UUID;

/** Quyền (permission). */
public record PermissionInfo(UUID permissionId, String permissionCode, String description) {}
