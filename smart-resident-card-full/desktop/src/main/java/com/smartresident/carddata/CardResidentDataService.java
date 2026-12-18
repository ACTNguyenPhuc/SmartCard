package com.smartresident.carddata;

import com.smartresident.cardauth.CardAuthFlow;
import com.smartresident.audit.Audit;
import com.smartresident.card.Apdu;
import com.smartresident.card.CardInfo;
import com.smartresident.card.CardManager;
import com.smartresident.card.CardResidentData;
import com.smartresident.card.CardService;
import com.smartresident.card.InfoCardStatus;
import com.smartresident.cards.model.CardRecord;
import com.smartresident.cards.repo.CardRepository;
import com.smartresident.cards.service.CardBackupSync;
import com.smartresident.db.Db;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Thông tin cư dân trên thẻ (mã hóa AES-256-GCM theo khối 192 B trong applet; DEK chỉ mở được sau khi nhập PIN và đã đổi PIN mặc định):
 * <ul>
 *   <li>{@link #syncToCard}: lấy thông tin hiện tại trong PostgreSQL, ghi lên thẻ (cần PIN; ghi được cả khi chủ thẻ chưa đổi PIN mặc định) — dùng cả cho "thay đổi thông tin";</li>
 *   <li>{@link #readFromCard}: nhập PIN (đã đổi PIN mặc định), thẻ giải mã và trả thông tin;</li>
 *   <li>{@link #readCiphertext}: bản mã thô trên thẻ ({@code prefix[8] || (ct || tag)*}, không cần PIN) để minh họa dữ liệu đã được mã hóa.</li>
 * </ul>
 * PIN không bao giờ lưu/ghi log. Mọi lệnh thẻ là I/O chặn: chạy ngoài EDT ({@code Async}).
 */
public class CardResidentDataService {

    /**
     * Kết quả ghi. {@code written} false = thẻ đã có đúng nội dung này nên không ghi lại. {@code backupSaved}: bản sao lưu bản mã ở
     * backend đã được làm mới cho khớp thẻ; nếu false thì {@code warnings} nói rõ lý do (việc ghi thẻ vẫn thành công).
     */
    public record SyncResult(String cardNumber, boolean written, int bytes, int cipherBytes, boolean backupSaved,
                             java.util.List<String> warnings) {
        public SyncResult {
            warnings = warnings == null ? java.util.List.of() : java.util.List.copyOf(warnings);
        }

        public SyncResult(String cardNumber, boolean written, int bytes, int cipherBytes) {
            this(cardNumber, written, bytes, cipherBytes, true, java.util.List.of());
        }
    }

    /** Thẻ trong đầu đọc (đã kiểm tra) + tình trạng thông tin trên thẻ. */
    public record CardCheck(String cardNumber, UUID cardId, int pinTriesLeft, InfoCardStatus info) {}

    private final CardRepository cardsRepo = new CardRepository();
    private final Supplier<CardService> cards;

    public CardResidentDataService() { this(() -> CardManager.get().service()); }

    /** Cho test: CardService cố định. */
    public CardResidentDataService(Supplier<CardService> cards) { this.cards = cards; }

    /** Thông tin cư dân hiện có trong CSDL (đã đóng gói trường). */
    public CardResidentData load(UUID residentId) {
        Guard.require(Permission.RESIDENT_VIEW);
        return Db.tx(c -> {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT r.resident_code, r.full_name, r.date_of_birth, r.id_number, r.phone, r.email, r.relation, "
                            + "a.apartment_code FROM resident r LEFT JOIN apartment a ON a.apartment_id = r.apartment_id "
                            + "WHERE r.resident_id = ?")) {
                ps.setObject(1, residentId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy cư dân.");
                    return new CardResidentData(rs.getString(1), rs.getString(2),
                            rs.getObject(3) == null ? null : rs.getDate(3).toLocalDate().toString(),
                            rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8));
                }
            }
        });
    }

    /** Kiểm tra thẻ trong đầu đọc là thẻ sống của đúng cư dân (chưa ghi gì, chưa cần PIN). */
    public CardCheck checkCard(UUID residentId) {
        Guard.require(Permission.RESIDENT_UPDATE);
        CardService svc = cards.get();
        CardInfo info = svc.getCardInfo();
        CardRecord rec = ownCard(residentId, info);
        return new CardCheck(rec.cardNumber(), rec.cardId(), info.pinTriesLeft(), svc.getInfoStatus());
    }

    /**
     * Ghi thông tin của {@code residentId} (từ DB) lên thẻ đang ở đầu đọc.
     *
     * @param pin PIN chủ thẻ (người gọi tự xóa mảng); null nếu phiên PIN đã xác thực
     * @throws AppException CARD_MISMATCH (không phải thẻ của cư dân), CARD_REVOKED/CARD_BLOCKED, PIN_INVALID/PIN_BLOCKED,
     *                      VALIDATION_ERROR (trường quá dài), CARD_ERROR (lỗi ghi), lỗi đầu đọc
     */
    public SyncResult syncToCard(UUID residentId, char[] pin) {
        Guard.require(Permission.RESIDENT_UPDATE);
        byte[] blob = load(residentId).encode();
        CardService svc = cards.get();
        CardInfo info = svc.getCardInfo();
        CardRecord rec = ownCard(residentId, info);
        if (pin != null) CardAuthFlow.verifyPinThenCardAuth(svc, pin);

        // thẻ đã có đúng nội dung này thì không ghi lại (tiết kiệm lần ghi EEPROM); đọc lại cần PIN đã verify VÀ đã đổi PIN mặc định
        // (chưa đổi: thẻ trả PIN_CHANGE_REQUIRED -> coi như khác, cứ ghi mới — ghi vẫn được phép)
        boolean same = false;
        InfoCardStatus before = svc.getInfoStatus();
        if (before.present() && before.length() == blob.length) {
            try {
                byte[] cur = svc.readInfo();
                same = Arrays.equals(cur, blob);
                Arrays.fill(cur, (byte) 0);
            } catch (AppException ignored) { /* đọc lại không được: cứ ghi mới */ }
        }
        InfoCardStatus after = before;
        if (!same) after = svc.writeInfo(blob);
        final boolean written = !same;
        final InfoCardStatus done = after;
        Db.txVoid(c -> {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("card", rec.cardNumber());
            d.put("written", written);
            d.put("bytes", blob.length);
            d.put("encryption", "AES-256-GCM khối 192 B (DEK bọc bởi MK, MK bọc bởi KEK từ PIN)");
            Audit.logCritical(c, "CARD_INFO_WRITE", "CARD", rec.cardNumber(), Audit.SUCCESS, d);
        });
        int cipher = Apdu.objectStorageSize(done.length());
        // bản sao lưu bản mã ở backend phải khớp thẻ; lỗi ở đây KHÔNG làm hỏng việc ghi thẻ nhưng được báo bằng cảnh báo
        String warn = CardBackupSync.refreshQuietly(svc, rec.cardId(), Apdu.OBJ_INFO, "thông tin cư dân");
        return new SyncResult(rec.cardNumber(), written, blob.length, cipher, warn == null,
                warn == null ? java.util.List.of() : java.util.List.of(warn));
    }

    /** Nhập PIN → thẻ giải mã → thông tin cư dân đang lưu trên thẻ trong đầu đọc. */
    public CardResidentData readFromCard(char[] pin) {
        Guard.require(Permission.CARD_VERIFY);
        CardService svc = cards.get();
        if (pin != null) CardAuthFlow.verifyPinThenCardAuth(svc, pin);
        byte[] blob = svc.readInfo();
        try {
            return CardResidentData.decode(blob);
        } finally {
            Arrays.fill(blob, (byte) 0);
        }
    }

    /** Trạng thái thông tin trên thẻ (không cần PIN). */
    public InfoCardStatus status() {
        Guard.require(Permission.CARD_READ);
        return cards.get().getInfoStatus();
    }

    /** Bản mã đúng như lưu trên thẻ: {@code prefix[8] || (ct_i || tag_i)*} (không cần PIN). NOT_FOUND nếu thẻ chưa có thông tin. */
    public byte[] readCiphertext() {
        Guard.require(Permission.CARD_READ);
        return cards.get().readInfoRaw();
    }

    /** Thẻ phải là thẻ SỐNG của đúng cư dân và chip phải INITIALIZED/ACTIVE. */
    private CardRecord ownCard(UUID residentId, CardInfo info) {
        CardRecord rec = Db.tx(c -> cardsRepo.find(c, info.cardId(), false));
        if (rec == null || !rec.residentId().equals(residentId)) {
            throw new AppException(ErrorCode.CARD_MISMATCH, "Thẻ trong đầu đọc không phải thẻ của cư dân này nên không ghi thông tin.");
        }
        if (!rec.live()) {
            throw new AppException(ErrorCode.CARD_REVOKED, "Thẻ " + rec.cardNumber() + " không còn hiệu lực, không thể ghi thông tin.");
        }
        if (info.state() != Apdu.STATE_INITIALIZED && info.state() != Apdu.STATE_ACTIVE) {
            throw new AppException(ErrorCode.CARD_BLOCKED, "Chip đang ở trạng thái " + info.stateName() + ", không thể ghi thông tin.");
        }
        return rec;
    }
}
