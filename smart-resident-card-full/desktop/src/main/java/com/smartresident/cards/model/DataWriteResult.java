package com.smartresident.cards.model;

import java.util.List;

/**
 * Kết quả bước ghi dữ liệu lúc cấp thẻ: thông tin cư dân và ảnh đã ghi lên thẻ chưa, bản sao lưu bản mã đã lưu ở backend chưa.
 * {@code warnings}: vd "cư dân chưa có ảnh" (không chặn việc cấp thẻ).
 */
public record DataWriteResult(boolean infoWritten, boolean photoWritten, boolean backupSaved, List<String> warnings) {
    public DataWriteResult {
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }
}
