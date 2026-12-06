package com.smartresident.cards.model;

import java.util.List;
import java.util.UUID;

/**
 * Kết quả khóa/thu hồi/mở khóa thẻ. DB luôn được cập nhật trước; phần chip là tùy chọn:
 * {@code chipInReader}: thẻ cùng card_id đang nằm trong reader; {@code chipSynced}: trạng thái chip đã được đổi cho khớp
 * (khóa: BLOCKED; mở khóa: ACTIVE); {@code warnings}: cảnh báo hiển thị cho người dùng (vd không khóa được chip) —
 * lỗi chip KHÔNG làm hỏng việc khóa DB.
 */
public record LifecycleResult(UUID cardId, String cardNumber, String newStatus, boolean chipInReader, boolean chipSynced,
                              List<String> warnings) {
    public LifecycleResult {
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }

    /** Tương thích cách gọi "chipLocked" trong đặc tả: chip đã bị khóa cùng DB. */
    public boolean chipLocked() { return chipSynced && ("BLOCKED".equals(newStatus) || "REVOKED".equals(newStatus)); }
}
