package com.smartresident.parcel.model;

import java.util.UUID;

/** Kết quả bàn giao thành công: bưu phẩm (đã DELIVERED), mã bản ghi bàn giao, có qua ủy quyền không, chữ ký (nếu có). */
public record HandoverResult(ParcelRow parcel, UUID handoverId, boolean viaAuthorization, UUID signatureId) {}
