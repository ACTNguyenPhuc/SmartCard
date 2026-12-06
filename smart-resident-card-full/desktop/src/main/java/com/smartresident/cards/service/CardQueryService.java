package com.smartresident.cards.service;

import com.smartresident.card.CardManager;
import com.smartresident.card.CardService;
import com.smartresident.cards.model.CardDetail;
import com.smartresident.cards.model.CardRecord;
import com.smartresident.cards.model.CardRow;
import com.smartresident.cards.model.ChipMatch;
import com.smartresident.cards.model.KeyRecord;
import com.smartresident.cards.repo.CardRepository;
import com.smartresident.crypto.PublicKeys;
import com.smartresident.db.Db;
import com.smartresident.db.Page;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.resident.repo.SqlUtil;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;

import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Tra cứu thẻ (FR-07, quyền CARD_VIEW): danh sách có phân trang, chi tiết (cư dân, căn hộ, khóa, public key dạng kỹ thuật,
 * lịch sử vòng đời) và đối chiếu chip–DB. Không bao giờ trả private key/PIN.
 */
public class CardQueryService {

    public static final Set<String> STATUSES =
            Set.of("PREPARING", "PENDING", "ACTIVE", "BLOCKED", "REVOKED", "PERSONALIZATION_FAILED");

    private final CardRepository repo = new CardRepository();
    private final Supplier<CardService> cards;

    /** Dùng CardManager.get().service() (reader đang chọn). */
    public CardQueryService() { this(() -> CardManager.get().service()); }

    /** Cho test / thẻ ảo cố định. */
    public CardQueryService(Supplier<CardService> cards) { this.cards = cards; }

    /** keyword khớp số thẻ / nhãn khóa (K-03) / key_id / card_id / mã hoặc tên cư dân; status null = tất cả. page từ 1. */
    public Page<CardRow> search(String keyword, String status, int page, int pageSize) {
        Guard.require(Permission.CARD_VIEW);
        int size = Page.clampSize(pageSize);
        int pg = Math.max(1, page);
        String st = SqlUtil.trimToNull(status);
        if (st != null) {
            st = st.toUpperCase();
            if (!STATUSES.contains(st)) throw new AppException(ErrorCode.VALIDATION_ERROR, "Trạng thái thẻ không hợp lệ.");
        }
        String kw = SqlUtil.trimToNull(keyword);
        String fst = st;
        return Db.tx(c -> new Page<>(repo.search(c, kw, fst, size, Page.offset(pg, size)), repo.count(c, kw, fst), pg, size));
    }

    public CardDetail detail(UUID cardId) {
        Guard.require(Permission.CARD_VIEW);
        return Db.tx(c -> {
            CardRecord k = repo.find(c, cardId, false);
            if (k == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy thẻ.");
            String[] res = repo.residentInfo(c, k.residentId());
            String[] notes = repo.notes(c, cardId);
            KeyRecord key = repo.currentKey(c, cardId);
            String pubHex = null, pubShort = null, fp = null;
            if (key != null) {
                byte[] raw = PublicKeys.spkiToRawPoint(key.publicKey());
                pubHex = PublicKeys.format(raw);
                pubShort = PublicKeys.format(java.util.Arrays.copyOf(raw, 3)) + " …";
                fp = PublicKeys.format(PublicKeys.parseHex(key.fingerprint()));
            }
            return new CardDetail(k.cardId(), k.cardNumber(), k.status(), k.residentId(),
                    res == null ? null : res[0], res == null ? null : res[1], res == null ? null : res[2],
                    key == null ? null : key.keyId(), key == null ? null : key.keyLabel(), key == null ? null : key.status(),
                    key == null ? null : key.algorithm(), key == null ? null : key.keySize(),
                    k.appletVersion(), k.issuedAt(), k.activatedAt(), k.blockedAt(), k.revokedAt(),
                    k.blockReason(), notes[0], notes[1], pubHex, pubShort, fp, repo.history(c, cardId));
        });
    }

    /**
     * Đọc chip (reader đang chọn) và đối chiếu với DB. Không đọc được chip -> NOT_READ (không lỗi).
     * MISMATCH => UI cảnh báo và khóa thao tác nhạy cảm. Gọi từ thread nền.
     */
    public ChipMatch compareWithChip(UUID cardId) {
        Guard.require(Permission.CARD_VIEW);
        CardRecord[] rec = new CardRecord[1];
        KeyRecord[] key = new KeyRecord[1];
        Db.txVoid(c -> {
            rec[0] = repo.find(c, cardId, false);
            if (rec[0] != null) key[0] = repo.currentKey(c, cardId);
        });
        if (rec[0] == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy thẻ.");
        CardService svc;
        try {
            svc = cards.get();
        } catch (AppException e) {
            return new ChipMatch(ChipMatch.Status.NOT_READ, "Chưa đọc được chip: " + e.getMessage(), java.util.List.of(), null);
        }
        return ChipComparator.compare(rec[0], key[0], svc);
    }
}
