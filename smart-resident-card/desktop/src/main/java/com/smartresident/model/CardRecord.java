package com.smartresident.model;

import java.time.LocalDateTime;

public record CardRecord(int id, int residentId, String residentCode, String residentName,
                         String puk, String status, LocalDateTime issuedAt) {
    public static final String ACTIVE = "ACTIVE";
    public static final String LOCKED = "LOCKED";
    public static final String REVOKED = "REVOKED";
}
