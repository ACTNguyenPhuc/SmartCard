package com.smartresident.resident.model;

import java.util.UUID;

/** Thông tin tối thiểu của cư dân cho combobox ở các màn hình khác (quyền RESIDENT_LOOKUP). */
public record ResidentLookup(UUID id, String code, String fullName, String apartmentCode, String status) {
    /** Nhãn hiển thị, vd "CD-0001 — Trần Minh Anh (A-1205)". */
    public String label() {
        return code + " — " + fullName + (apartmentCode == null ? "" : " (" + apartmentCode + ")");
    }
}
