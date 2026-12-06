package com.smartresident.resident.model;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Dữ liệu tạo/sửa cư dân. {@code code} null/rỗng khi tạo = để DB sinh (CD-xxxx); khi sửa bị bỏ qua (không đổi mã).
 * {@code status} null = ACTIVE khi tạo; khi sửa null = giữ nguyên.
 */
public record ResidentInput(String code, String fullName, LocalDate dateOfBirth, String idNumber, String phone,
                            String email, String status, UUID apartmentId, String relation) {}
