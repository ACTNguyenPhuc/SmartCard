package com.smartresident.parcel.model;

import java.util.List;

/** Chi tiết bưu phẩm: dòng chính, lịch sử bàn giao (mới nhất trước, gồm REJECTED/UNDONE) và ủy quyền liên quan. */
public record ParcelDetail(ParcelRow parcel, List<HandoverRecord> handovers, List<ParcelAuthorization> authorizations) {
    public ParcelDetail {
        handovers = handovers == null ? List.of() : List.copyOf(handovers);
        authorizations = authorizations == null ? List.of() : List.copyOf(authorizations);
    }
}
