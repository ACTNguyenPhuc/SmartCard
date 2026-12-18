package com.smartresident.cards.model;

import com.smartresident.resident.service.ResidentAccountService.AccountResult;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Kết quả cấp phát thành công (sau bước 10).
 * <ul>
 *   <li>{@code secrets}: PIN mặc định + PUK (bản sao riêng của kết quả, không bị phiên xóa) - UI hiển thị MỘT LẦN rồi {@link #wipe()}.</li>
 *   <li>{@code account}: tài khoản RESIDENT (có thể null nếu không tạo/không cần); {@code account.temporaryPassword()} chỉ khác null khi
 *       tài khoản vừa được tạo.</li>
 *   <li>{@code warnings}: cảnh báo không làm hỏng việc cấp thẻ (vd cư dân chưa có ảnh nên không ghi ảnh lên thẻ).</li>
 * </ul>
 */
public record IssueResult(UUID cardId, String cardNumber, UUID keyId, String keyLabel, String fingerprint,
                          String residentCode, String residentName, LocalDateTime activatedAt,
                          InitialSecrets secrets, AccountResult account, List<String> warnings) {

    public IssueResult {
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }

    /** Tương thích mã cũ / chế độ xem trước của UI (không có bí mật, không có tài khoản). */
    public IssueResult(UUID cardId, String cardNumber, UUID keyId, String keyLabel, String fingerprint,
                       String residentCode, String residentName, LocalDateTime activatedAt) {
        this(cardId, cardNumber, keyId, keyLabel, fingerprint, residentCode, residentName, activatedAt, null, null, List.of());
    }

    /** Xóa PIN/PUK và mật khẩu tạm khỏi bộ nhớ. UI gọi ngay sau khi hiển thị/xuất file. */
    public void wipe() {
        if (secrets != null) secrets.wipe();
        if (account != null) account.wipe();
    }

    @Override
    public String toString() {
        return "IssueResult[card=" + cardNumber + ", key=" + keyLabel + ", account=" + account + "]";   // không in bí mật
    }
}
