package com.smartresident.cards.service;

import com.smartresident.card.CardService;
import com.smartresident.card.ObjectBackup;
import com.smartresident.db.Db;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.recovery.EscrowService;

import java.util.UUID;

/**
 * Giữ bản sao BẢN MÃ dữ liệu thẻ ở backend (bảng card_data_backup) luôn khớp với thẻ: đọc nguyên văn vùng lưu bằng OBJ_RAW_READ
 * (không cần PIN, chỉ là bản mã AES-256-GCM) rồi upsert. Gọi sau mỗi lần ghi thông tin/ảnh lên thẻ để khi mất thẻ còn có bản mã
 * tương ứng ghi sang thẻ mới (docs/KEY_MANAGEMENT.md §4). Quyền: CARD_ISSUE (do {@link EscrowService#saveBackup} kiểm tra).
 */
public final class CardBackupSync {
    private CardBackupSync() {}

    /**
     * Đọc bản mã của đối tượng {@code type} ({@code Apdu.OBJ_INFO}/{@code OBJ_PHOTO}) trên chip và lưu cho {@code cardId}.
     * @throws AppException nếu không đọc được chip hoặc không lưu được DB (người gọi quyết định là lỗi hay chỉ cảnh báo)
     */
    public static void refresh(CardService svc, UUID cardId, int type) {
        ObjectBackup b = svc.readObjectRaw(type);
        EscrowService escrow = new EscrowService();
        Db.txVoid(c -> escrow.saveBackup(c, cardId, type, b.len(), b.tag8(), b.raw()));
    }

    /** Như {@link #refresh} nhưng trả thông báo cảnh báo (tiếng Việt) thay vì ném lỗi; null nếu thành công. */
    public static String refreshQuietly(CardService svc, UUID cardId, int type, String what) {
        try {
            refresh(svc, cardId, type);
            return null;
        } catch (AppException e) {
            return "Đã ghi " + what + " lên thẻ nhưng chưa cập nhật được bản sao lưu bản mã ở hệ thống (" + e.getMessage()
                    + "). Khôi phục thẻ khi mất có thể thiếu " + what + "; hãy ghi lại.";
        } catch (RuntimeException e) {
            return "Đã ghi " + what + " lên thẻ nhưng không lưu được bản sao lưu bản mã (" + ErrorCode.INTERNAL_ERROR.defaultMessage() + ").";
        }
    }
}
