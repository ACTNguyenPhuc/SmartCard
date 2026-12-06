package com.smartresident.resident.model;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/** Hồ sơ cư dân (bảng resident). status: ACTIVE | INACTIVE | SUSPENDED. */
public record Resident(UUID id, String code, String fullName, LocalDate dateOfBirth, String idNumber, String phone,
                       String email, String status, UUID apartmentId, String relation,
                       LocalDateTime createdAt, LocalDateTime updatedAt) {}
