package com.smartresident.parcel.model;

import java.util.List;

/** Kết quả tiếp nhận: bưu phẩm đã tạo + các cảnh báo (vd mã vận đơn từng xuất hiện ở bưu phẩm đã bàn giao/hoàn). */
public record ReceiveResult(ParcelRow parcel, List<String> warnings) {
    public ReceiveResult { warnings = warnings == null ? List.of() : List.copyOf(warnings); }
    public boolean hasWarnings() { return !warnings.isEmpty(); }
}
