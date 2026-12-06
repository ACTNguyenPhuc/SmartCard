package com.smartresident.resident.model;

import java.util.UUID;

/** Tòa nhà (bảng building). status: ACTIVE | INACTIVE. */
public record Building(UUID id, String code, String name, String address, String status) {

    /** Nhãn hiển thị cho combobox, vd "A — Tòa A". */
    public String label() { return code + " — " + name; }
}
