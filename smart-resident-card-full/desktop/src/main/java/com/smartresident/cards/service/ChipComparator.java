package com.smartresident.cards.service;

import com.smartresident.card.CardInfo;
import com.smartresident.card.CardService;
import com.smartresident.card.KeyInfo;
import com.smartresident.cards.model.CardRecord;
import com.smartresident.cards.model.ChipMatch;
import com.smartresident.cards.model.KeyRecord;
import com.smartresident.crypto.PublicKeys;
import com.smartresident.error.AppException;

import java.util.ArrayList;
import java.util.List;

/** Đối chiếu dữ liệu chip với DB (card_id, key_id, fingerprint). Không ném lỗi chip: không đọc được => NOT_READ. */
final class ChipComparator {
    private ChipComparator() {}

    static ChipMatch compare(CardRecord db, KeyRecord dbKey, CardService svc) {
        CardInfo info;
        KeyInfo key = null;
        try {
            info = svc.getCardInfo();
            if (!info.isBlank()) {
                try {
                    key = svc.getKeyInfo();
                } catch (AppException e) {
                    key = null;   // chưa có khóa trên chip
                }
            }
        } catch (AppException e) {
            return new ChipMatch(ChipMatch.Status.NOT_READ, "Chưa đọc được chip: " + e.getMessage(), List.of(), null);
        } catch (RuntimeException e) {
            return new ChipMatch(ChipMatch.Status.NOT_READ, "Chưa đọc được chip.", List.of(), null);
        }
        List<String> diff = new ArrayList<>();
        if (info.isBlank()) {
            diff.add("Chip là thẻ trống (chưa cá thể hóa), không phải thẻ " + db.cardNumber() + ".");
        } else if (!info.cardId().equals(db.cardId())) {
            diff.add("card_id trên chip (" + info.cardId() + ") khác hồ sơ thẻ " + db.cardNumber() + ".");
        } else if (dbKey != null) {
            if (key == null) {
                diff.add("Chip chưa có khóa nhưng hệ thống đã đăng ký khóa " + dbKey.keyLabel() + ".");
            } else {
                if (!key.keyId().equals(dbKey.keyId())) {
                    diff.add("key_id trên chip khác khóa " + dbKey.keyLabel() + " đã đăng ký.");
                }
                String chipFp = PublicKeys.hex(key.fingerprint()).toLowerCase();
                if (!chipFp.equalsIgnoreCase(dbKey.fingerprint())) {
                    diff.add("Fingerprint khóa công khai trên chip khác dữ liệu hệ thống.");
                }
            }
        }
        if (!diff.isEmpty()) {
            return new ChipMatch(ChipMatch.Status.MISMATCH, "Chip và dữ liệu hệ thống KHÔNG khớp. Các thao tác nhạy cảm bị chặn.", diff, info);
        }
        List<String> notes = new ArrayList<>();
        notes.add("Trạng thái trên chip: " + info.stateName() + ".");
        return new ChipMatch(ChipMatch.Status.MATCH, "Chip khớp với dữ liệu hệ thống.", notes, info);
    }
}
