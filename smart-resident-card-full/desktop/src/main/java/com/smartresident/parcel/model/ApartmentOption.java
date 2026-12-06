package com.smartresident.parcel.model;

import java.util.UUID;

/** Căn hộ để chọn khi tiếp nhận bưu phẩm. */
public record ApartmentOption(UUID apartmentId, String apartmentCode, String buildingCode) {
    @Override public String toString() { return apartmentCode; }
}
