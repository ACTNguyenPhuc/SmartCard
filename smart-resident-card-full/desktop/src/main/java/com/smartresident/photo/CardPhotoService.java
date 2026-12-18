package com.smartresident.photo;

import com.smartresident.cardauth.CardAuthFlow;
import com.smartresident.audit.Audit;
import com.smartresident.card.CardInfo;
import com.smartresident.card.CardManager;
import com.smartresident.card.CardService;
import com.smartresident.card.PhotoCardInfo;
import com.smartresident.cards.model.CardRecord;
import com.smartresident.cards.repo.CardRepository;
import com.smartresident.cards.service.CardBackupSync;
import com.smartresident.db.Db;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;

import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Đồng bộ ảnh cư dân từ PostgreSQL lên Java Card (bản 64×64 xám JPEG, chia nhiều APDU). Quyền: RESIDENT_UPDATE.
 * Mọi lệnh gọi thẻ là I/O chặn: chạy ngoài EDT ({@code Async}).
 *
 * <p>Điều kiện: thẻ trong đầu đọc phải là thẻ sống của đúng cư dân, chip INITIALIZED/ACTIVE và PIN đã xác thực
 * (truyền {@code pin} hoặc đã verify trước). Trước khi ghi: kiểm tra bộ nhớ bền còn trống; ảnh trùng với ảnh đang có trên thẻ thì
 * không ghi lại (tiết kiệm số lần ghi EEPROM). Sau khi ghi thẻ tự băm SHA-256 và so với mã băm do máy gửi.
 */
public class CardPhotoService {

    /**
     * Kết quả đồng bộ. {@code written} false = thẻ đã có đúng ảnh này nên không ghi lại. {@code backupSaved}: bản sao lưu bản mã của
     * ảnh ở backend đã được làm mới cho khớp thẻ; nếu false thì {@code warnings} nói rõ lý do (việc ghi thẻ vẫn thành công).
     */
    public record SyncResult(String cardNumber, boolean written, int photoBytes, int cardFreeBytes, int chunks,
                             boolean backupSaved, java.util.List<String> warnings) {
        public SyncResult {
            warnings = warnings == null ? java.util.List.of() : java.util.List.copyOf(warnings);
        }

        public SyncResult(String cardNumber, boolean written, int photoBytes, int cardFreeBytes, int chunks) {
            this(cardNumber, written, photoBytes, cardFreeBytes, chunks, true, java.util.List.of());
        }
    }

    /** Kết quả kiểm tra thẻ trong đầu đọc trước khi ghi ảnh. */
    public record CardCheck(String cardNumber, UUID cardId, int pinTriesLeft, PhotoCardInfo photo) {}

    private final CardRepository cardsRepo = new CardRepository();
    private final PhotoRepository photos = new PhotoRepository();
    private final Supplier<CardService> cards;

    public CardPhotoService() { this(() -> CardManager.get().service()); }

    /** Cho test: CardService cố định. */
    public CardPhotoService(Supplier<CardService> cards) { this.cards = cards; }

    /**
     * Ghi ảnh của {@code residentId} (trong DB) lên thẻ đang nằm trong đầu đọc.
     *
     * @param pin PIN của chủ thẻ để mở phiên ghi (xóa mảng sau khi dùng là việc của người gọi); null nếu phiên PIN đã xác thực
     * @throws AppException NOT_FOUND (chưa có ảnh), CARD_MISMATCH (thẻ không phải của cư dân), INVALID_STATE (chưa PIN / thẻ khóa),
     *                      PIN_INVALID/PIN_BLOCKED, CARD_ERROR (không đủ bộ nhớ, lỗi ghi), lỗi đầu đọc
     */
    public SyncResult syncToCard(UUID residentId, char[] pin) {
        Guard.require(Permission.RESIDENT_UPDATE);
        ResidentPhoto photo = Db.tx(c -> photos.find(c, residentId));
        if (photo == null) throw new AppException(ErrorCode.NOT_FOUND, "Cư dân chưa có ảnh trong hệ thống.");

        CardService svc = cards.get();
        CardInfo info = svc.getCardInfo();
        CardRecord rec = ownCard(residentId, info);
        if (pin != null) CardAuthFlow.verifyPinThenCardAuth(svc, pin);

        PhotoCardInfo before = svc.getPhotoInfo();
        boolean same = before.hasPhoto() && Arrays.equals(before.tag(), PhotoCodec.tagOf(photo.cardData()));
        int chunks = 0;
        PhotoCardInfo after = before;
        if (!same) {
            chunks = (photo.cardData().length + com.smartresident.card.Apdu.PHOTO_CHUNK - 1) / com.smartresident.card.Apdu.PHOTO_CHUNK;
            after = svc.writePhoto(photo.cardData());   // kiểm tra bộ nhớ trước khi ghi; lỗi nếu thiếu chỗ
        }
        final PhotoCardInfo done = after;
        final boolean written = !same;
        Db.txVoid(c -> {
            boolean marked = photos.markSynced(c, residentId, rec.cardId(), photo.cardSha256());
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("card", rec.cardNumber());
            d.put("written", written);
            d.put("bytes", photo.cardData().length);
            d.put("tag", HexFormat.of().formatHex(PhotoCodec.tagOf(photo.cardData())));
            d.put("cardFreeBytes", done.freeMemory());
            if (!marked) d.put("note", "Ảnh đã đổi trong lúc ghi; cần ghi lại");
            Audit.logCritical(c, "CARD_PHOTO_WRITE", "CARD", rec.cardNumber(), Audit.SUCCESS, d);
        });
        String warn = CardBackupSync.refreshQuietly(svc, rec.cardId(), com.smartresident.card.Apdu.OBJ_PHOTO, "ảnh");
        return new SyncResult(rec.cardNumber(), written, photo.cardData().length, done.freeMemory(), chunks, warn == null,
                warn == null ? java.util.List.of() : java.util.List.of(warn));
    }

    /**
     * Kiểm tra (chưa ghi gì, chưa cần PIN) thẻ trong đầu đọc có dùng được để ghi ảnh của cư dân không; trả mã thẻ, số lần thử PIN
     * còn lại và tình trạng ảnh/bộ nhớ trên thẻ. Lỗi như {@link #syncToCard}. Dùng để UI báo sớm trước khi hỏi PIN.
     */
    public CardCheck checkCard(UUID residentId) {
        Guard.require(Permission.RESIDENT_UPDATE);
        CardService svc = cards.get();
        CardInfo info = svc.getCardInfo();
        CardRecord rec = ownCard(residentId, info);
        return new CardCheck(rec.cardNumber(), rec.cardId(), info.pinTriesLeft(), svc.getPhotoInfo());
    }

    /** Thẻ (theo thông tin chip) phải là thẻ SỐNG của đúng cư dân và chip phải INITIALIZED/ACTIVE. */
    private CardRecord ownCard(UUID residentId, CardInfo info) {
        CardRecord rec = Db.tx(c -> cardsRepo.find(c, info.cardId(), false));
        if (rec == null || !rec.residentId().equals(residentId)) {
            throw new AppException(ErrorCode.CARD_MISMATCH, "Thẻ trong đầu đọc không phải thẻ của cư dân này nên không ghi ảnh.");
        }
        if (!rec.live()) {
            throw new AppException(ErrorCode.CARD_REVOKED, "Thẻ " + rec.cardNumber() + " không còn hiệu lực, không thể ghi ảnh.");
        }
        if (info.state() != com.smartresident.card.Apdu.STATE_INITIALIZED && info.state() != com.smartresident.card.Apdu.STATE_ACTIVE) {
            throw new AppException(ErrorCode.CARD_BLOCKED, "Chip đang ở trạng thái " + info.stateName() + ", không thể ghi ảnh.");
        }
        return rec;
    }

    /** Thông tin ảnh/bộ nhớ trên thẻ trong đầu đọc (không cần PIN). */
    public PhotoCardInfo inspectCard() {
        Guard.require(Permission.CARD_READ);
        return cards.get().getPhotoInfo();
    }

    /**
     * Đọc ảnh JPEG 64×64 đang lưu trên thẻ: thẻ giải mã từng khối bằng DEK nên CẦN PIN đã xác thực và đã đổi PIN mặc định
     * (lỗi PIN_CHANGE_REQUIRED / INVALID_STATE nếu chưa). NOT_FOUND nếu thẻ chưa có ảnh.
     */
    public byte[] readCardPhoto() {
        Guard.require(Permission.CARD_READ);
        return cards.get().readPhoto();
    }

    /** Xóa ảnh trên thẻ (cần PIN đã xác thực) để giải phóng bộ nhớ; xóa luôn dấu đồng bộ trong DB. */
    public void clearCardPhoto(UUID residentId, char[] pin) {
        Guard.require(Permission.RESIDENT_UPDATE);
        CardService svc = cards.get();
        CardInfo info = svc.getCardInfo();
        CardRecord rec = ownCard(residentId, info);
        if (pin != null) CardAuthFlow.verifyPinThenCardAuth(svc, pin);
        svc.deletePhoto();
        Db.txVoid(c -> {
            photos.clearSynced(c, residentId);
            // bản sao lưu bản mã của ảnh không còn khớp thẻ: xóa để khôi phục thẻ không "hồi sinh" ảnh đã gỡ
            try (java.sql.PreparedStatement ps = c.prepareStatement("DELETE FROM card_data_backup WHERE card_id = ? AND obj_type = 2")) {
                ps.setObject(1, rec.cardId());
                ps.executeUpdate();
            }
            Audit.logCritical(c, "CARD_PHOTO_CLEAR", "CARD", rec.cardNumber(), Audit.SUCCESS, Map.of());
        });
    }
}
