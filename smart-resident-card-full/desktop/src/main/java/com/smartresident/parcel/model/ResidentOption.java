package com.smartresident.parcel.model;

import java.util.UUID;

/** Cư dân (thông tin tối thiểu) để chọn khi tiếp nhận bưu phẩm / ủy quyền. */
public record ResidentOption(UUID residentId, String residentCode, String fullName, UUID apartmentId, String apartmentCode) {
    @Override public String toString() { return residentCode + " - " + fullName + (apartmentCode == null ? "" : " (" + apartmentCode + ")"); }
}
