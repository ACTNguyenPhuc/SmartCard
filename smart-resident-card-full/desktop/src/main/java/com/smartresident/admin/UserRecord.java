package com.smartresident.admin;

import java.time.LocalDateTime;
import java.util.UUID;

/** Một tài khoản nhân viên (không bao giờ chứa password_hash). roleCode = vai trò chính (cao nhất) hoặc null. */
public record UserRecord(UUID userId, String username, String fullName, String email, String phone, String status,
                         String roleCode, String roleName, int failedLoginCount, LocalDateTime lockedAt,
                         LocalDateTime lastLoginAt, LocalDateTime createdAt) {}
