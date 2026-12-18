package com.smartresident.cards.service;

import com.smartresident.audit.Audit;
import com.smartresident.card.Apdu;
import com.smartresident.card.CardInfo;
import com.smartresident.card.CardManager;
import com.smartresident.card.CardResidentData;
import com.smartresident.card.CardService;
import com.smartresident.cardauth.CardAuthFlow;
import com.smartresident.cardauth.CardAuthResult;
import com.smartresident.cardauth.CardAuthService;
import com.smartresident.cards.model.CardRecord;
import com.smartresident.cards.model.KeyRecord;
import com.smartresident.cards.model.ResidentCardInfo;
import com.smartresident.cards.repo.CardRepository;
import com.smartresident.db.Db;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.security.Session;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Cư dân tự phục vụ trên thẻ CỦA MÌNH (quyền CARD_SELF, tài khoản RESIDENT liên kết cư dân qua {@code Session.residentId()}):
 * <ul>
 *   <li>{@link #view()}: số thẻ, trạng thái, ngày cấp, khóa xác thực (DB) và, nếu chip của chính cư dân này đang nằm trong đầu đọc,
 *       trạng thái chip trực tiếp (state, số lần thử PIN/PUK, kdfIter, cờ PIN_MUST_CHANGE);</li>
 *   <li>{@link #authenticateCard(char[])}: nhập PIN (mở khóa riêng RSA trên thẻ) rồi thẻ ký challenge RSA-PSS: chứng minh thẻ thật + người cầm biết PIN;</li>
 *   <li>{@link #changePin}: xác thực CHỦ THẺ bằng PIN hiện tại rồi đặt PIN mới (không phải PIN mặc định, không dễ đoán); lần đổi đầu tiên
 *       gỡ cờ PIN_MUST_CHANGE trên chip và ghi {@code pin_changed_at};</li>
 *   <li>{@link #readCardData}: nhập PIN -> thẻ giải mã dữ liệu cư dân + ảnh (AES-256-GCM trong chip). Bị chặn bằng PIN_CHANGE_REQUIRED
 *       cho tới khi cư dân đổi PIN mặc định (PIN mặc định là hằng số công khai).</li>
 * </ul>
 * Mọi thao tác chỉ thực hiện được trên đúng thẻ của cư dân; thẻ của người khác hoặc thẻ lạ bị từ chối (CARD_MISMATCH). Mảng PIN do người
 * gọi truyền vào bị xóa khi hàm trả về (kể cả khi lỗi). Lệnh chạm thẻ/DB là I/O chặn: chạy ngoài EDT.
 */
public class ResidentCardService {

    private final CardRepository repo = new CardRepository();
    private final Supplier<CardService> cards;
    private final CardAuthFlow authFlow;

    /** Dùng CardManager.get() (reader đang chọn). */
    public ResidentCardService() { this(() -> CardManager.get().service()); }

    /** Cho test: CardService cố định. */
    public ResidentCardService(Supplier<CardService> cards) {
        this.cards = cards;
        this.authFlow = new CardAuthFlow(cards, new CardAuthService());
    }

    /** Thẻ DB của cư dân + khóa hiện tại + thời điểm đổi PIN. */
    private record Own(CardRecord card, KeyRecord key, LocalDateTime pinChangedAt, String residentCode, String residentName) {}

    // ---------------------------------------------------------------------------------------- xem

    /**
     * Thẻ của cư dân đang đăng nhập (thẻ sống, nếu không có thì thẻ gần nhất, vd đã thu hồi). Không cần thẻ trong đầu đọc: nếu không đọc
     * được chip thì {@code chip} = null và {@code chipMessage} nói rõ. {@code pinChangeRequired} chỉ true với thẻ ACTIVE.
     * @throws AppException NOT_FOUND nếu cư dân chưa có thẻ nào; INVALID_STATE nếu tài khoản chưa liên kết cư dân
     */
    public ResidentCardView view() {
        Session s = Guard.require(Permission.CARD_SELF);
        Own own = loadOwn(residentOf(s));
        CardInfo chip = null;
        boolean present = false, matches = false;
        String message = null;
        try {
            CardService svc = cards.get();
            CardInfo info = svc.getCardInfo();
            present = true;
            if (info.isBlank()) {
                message = "Thẻ trong đầu đọc là thẻ trống, không phải thẻ của bạn.";
            } else if (info.cardId().equals(own.card().cardId())) {
                matches = true;
                chip = info;
            } else {
                message = "Thẻ trong đầu đọc không phải thẻ của bạn.";
            }
        } catch (AppException e) {
            message = e.getMessage();   // CARD_NOT_PRESENT / READER_NOT_FOUND / lỗi đọc: không chặn việc xem thông tin từ DB
        }
        boolean active = "ACTIVE".equals(own.card().status());
        boolean needChange = active && (own.pinChangedAt() == null || (chip != null && chip.pinMustChange()));
        CardRecord c = own.card();
        KeyRecord k = own.key();
        return new ResidentCardView(c.cardId(), c.cardNumber(), c.status(), c.issuedAt(), c.activatedAt(), own.pinChangedAt(),
                k == null ? null : k.keyId(), k == null ? null : k.keyLabel(), k == null ? null : k.algorithm(),
                k == null ? null : k.fingerprint(), k == null ? null : k.status(), own.residentCode(), own.residentName(),
                present, matches, chip, needChange, message);
    }

    // ---------------------------------------------------------------------------------------- xác thực thẻ

    /**
     * Xác thực THẺ của cư dân: VERIFY_PIN (thẻ giải mã khóa riêng RSA đã bọc bằng MK) rồi RSA-PSS challenge–response
     * (CardAuthFlow.authenticateCard). Thẻ trong đầu đọc phải đúng là thẻ ACTIVE của cư dân này, ngược lại CARD_MISMATCH (không gửi PIN,
     * không phát challenge). PIN sai: PIN_INVALID kèm số lần còn lại / PIN_BLOCKED (có audit), chưa phát challenge. Vẫn dùng được khi
     * cư dân chưa đổi PIN mặc định (CARD_AUTH được phép khi PIN_MUST_CHANGE). PIN bị xóa khi hàm trả về.
     */
    public CardAuthResult authenticateCard(char[] pin) {
        try {
            Session s = Guard.require(Permission.CARD_SELF);
            Own own = loadOwn(residentOf(s));
            requireOwnChip(own, true);
            if (pin == null || pin.length == 0) throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng nhập PIN.");
            try {
                return authFlow.authenticateCard(pin);
            } catch (AppException e) {
                if (e.code() == ErrorCode.PIN_INVALID || e.code() == ErrorCode.PIN_BLOCKED) {
                    Map<String, Object> d = new LinkedHashMap<>();
                    d.put("retriesLeft", e.code() == ErrorCode.PIN_BLOCKED ? 0 : e.retriesLeft());
                    Audit.log(e.code() == ErrorCode.PIN_BLOCKED ? "PIN_BLOCKED" : "PIN_INVALID", "CARD", own.card().cardNumber(), Audit.DENIED, d);
                }
                throw e;
            }
        } finally {
            wipe(pin);
        }
    }

    // ---------------------------------------------------------------------------------------- đổi PIN

    /**
     * Đổi PIN: VERIFY_PIN(PIN hiện tại; sai -> PIN_INVALID kèm số lần còn lại, hết lượt -> PIN_BLOCKED) rồi CHANGE_PIN. PIN mới theo
     * {@link PinPolicy#validateNewPin} (6–8 chữ số, không dễ đoán, KHÔNG phải PIN mặc định) và khác PIN hiện tại; kiểm TRƯỚC khi gửi
     * PIN cho thẻ để không tốn lượt thử. {@code MK/DEK/dữ liệu mã hóa} không đổi. Thành công: {@code pin_changed_at = now()} và audit
     * CARD_PIN_CHANGED (không chứa PIN). Cả hai mảng bị xóa khi trả về.
     */
    public void changePin(char[] currentPin, char[] newPin) {
        try {
            Session s = Guard.require(Permission.CARD_SELF);
            PinPolicy.validateNewPin(newPin);
            if (currentPin == null || currentPin.length == 0) throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng nhập PIN hiện tại.");
            if (Arrays.equals(currentPin, newPin)) throw new AppException(ErrorCode.VALIDATION_ERROR, "PIN mới phải khác PIN hiện tại.");
            Own own = loadOwn(residentOf(s));
            CardInfo info = requireOwnChip(own, true);
            final boolean first = own.pinChangedAt() == null || info.pinMustChange();
            CardService svc = cards.get();
            try {
                try {
                    CardAuthFlow.verifyPinThenCardAuth(svc, currentPin);
                } catch (AppException e) {
                    if (e.code() == ErrorCode.PIN_INVALID || e.code() == ErrorCode.PIN_BLOCKED) {
                        Map<String, Object> d = new LinkedHashMap<>();
                        d.put("retriesLeft", e.code() == ErrorCode.PIN_BLOCKED ? 0 : e.retriesLeft());
                        Audit.log(e.code() == ErrorCode.PIN_BLOCKED ? "PIN_BLOCKED" : "PIN_INVALID", "CARD", own.card().cardNumber(), Audit.DENIED, d);
                    }
                    throw e;
                }
                svc.changePin(newPin);
            } finally {
                svc.resetSessionQuietly();
            }
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("firstChange", first);
            d.put("self", true);
            try {
                Db.txVoid(c -> {
                    repo.markPinChanged(c, own.card().cardId());
                    Audit.logCritical(c, "CARD_PIN_CHANGED", "CARD", own.card().cardNumber(), Audit.SUCCESS, d);
                });
            } catch (AppException e) {
                throw new AppException(e.code(), "PIN đã được đổi trên thẻ nhưng hệ thống chưa ghi nhận được (" + e.getMessage()
                        + "). Hãy mở lại màn hình để đồng bộ.", e);
            }
        } finally {
            wipe(currentPin);
            wipe(newPin);
        }
    }

    // ---------------------------------------------------------------------------------------- đọc dữ liệu

    /**
     * Đọc dữ liệu cư dân + ảnh đang lưu trên thẻ của chính cư dân: VERIFY_PIN rồi chip giải mã. Cư dân chưa đổi PIN mặc định (DB chưa có
     * pin_changed_at hoặc chip còn PIN_MUST_CHANGE): PIN_CHANGE_REQUIRED, không gửi PIN cho thẻ. Thẻ chưa có thông tin: {@code data} = null;
     * chưa có ảnh/ảnh lỗi: {@code photoJpeg} = null.
     */
    public ResidentCardInfo readCardData(char[] pin) {
        try {
            Session s = Guard.require(Permission.CARD_SELF);
            Own own = loadOwn(residentOf(s));
            CardInfo info = requireOwnChip(own, true);
            if (own.pinChangedAt() == null || info.pinMustChange()) throw new AppException(ErrorCode.PIN_CHANGE_REQUIRED);
            if (pin == null || pin.length == 0) throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng nhập PIN.");
            CardService svc = cards.get();
            CardResidentData data = null;
            byte[] photo = null;
            try {
                try {
                    CardAuthFlow.verifyPinThenCardAuth(svc, pin);
                } catch (AppException e) {
                    if (e.code() == ErrorCode.PIN_INVALID || e.code() == ErrorCode.PIN_BLOCKED) {
                        Map<String, Object> d = new LinkedHashMap<>();
                        d.put("retriesLeft", e.code() == ErrorCode.PIN_BLOCKED ? 0 : e.retriesLeft());
                        Audit.log(e.code() == ErrorCode.PIN_BLOCKED ? "PIN_BLOCKED" : "PIN_INVALID", "CARD", own.card().cardNumber(), Audit.DENIED, d);
                    }
                    throw e;
                }
                try {
                    byte[] blob = svc.readInfo();
                    try {
                        data = CardResidentData.decode(blob);
                    } finally {
                        Arrays.fill(blob, (byte) 0);
                    }
                } catch (AppException e) {
                    if (e.code() != ErrorCode.NOT_FOUND) throw e;   // thẻ chưa có thông tin: data = null
                }
                try {
                    photo = svc.readPhoto();
                } catch (AppException e) {
                    photo = null;   // chưa có ảnh/ảnh đọc lỗi: không chặn việc xem thông tin
                }
            } finally {
                svc.resetSessionQuietly();
            }
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("info", data != null);
            d.put("photo", photo != null);
            Audit.log("CARD_DATA_READ_SELF", "CARD", own.card().cardNumber(), Audit.SUCCESS, d);
            return new ResidentCardInfo(data, photo);
        } finally {
            wipe(pin);
        }
    }

    // ---------------------------------------------------------------------------------------- nội bộ

    private static UUID residentOf(Session s) {
        if (s.residentId() == null) {
            throw new AppException(ErrorCode.INVALID_STATE, "Tài khoản của bạn chưa được liên kết với hồ sơ cư dân. Hãy liên hệ ban quản lý.");
        }
        return s.residentId();
    }

    private Own loadOwn(UUID residentId) {
        Own[] out = new Own[1];
        Db.txVoid(c -> {
            CardRecord rec = repo.cardOfResident(c, residentId);
            if (rec == null) return;
            String[] res = repo.residentInfo(c, residentId);
            out[0] = new Own(rec, repo.currentKey(c, rec.cardId()), repo.pinChangedAt(c, rec.cardId()),
                    res == null ? null : res[0], res == null ? null : res[1]);
        });
        if (out[0] == null) throw new AppException(ErrorCode.NOT_FOUND, "Bạn chưa có thẻ nào. Hãy liên hệ ban quản lý để được cấp thẻ.");
        return out[0];
    }

    /**
     * Thẻ trong đầu đọc phải đúng là thẻ của cư dân; {@code requireActive}: thẻ phải ACTIVE ở cả DB và chip.
     * @return thông tin chip hiện tại
     */
    private CardInfo requireOwnChip(Own own, boolean requireActive) {
        CardService svc = cards.get();
        CardInfo info = svc.getCardInfo();
        if (info.isBlank() || !info.cardId().equals(own.card().cardId())) {
            throw new AppException(ErrorCode.CARD_MISMATCH, "Thẻ trong đầu đọc không phải thẻ của bạn (" + own.card().cardNumber() + ").");
        }
        if (requireActive) {
            switch (own.card().status()) {
                case "ACTIVE" -> { }
                case "BLOCKED" -> throw new AppException(ErrorCode.CARD_BLOCKED);
                case "REVOKED" -> throw new AppException(ErrorCode.CARD_REVOKED);
                default -> throw new AppException(ErrorCode.INVALID_STATE, "Thẻ " + own.card().cardNumber() + " chưa ở trạng thái ACTIVE (" + own.card().status() + ").");
            }
            if (info.state() == Apdu.STATE_BLOCKED) throw new AppException(ErrorCode.CARD_BLOCKED);
            if (info.state() != Apdu.STATE_ACTIVE) {
                throw new AppException(ErrorCode.INVALID_STATE, "Thẻ trên chip chưa ở trạng thái ACTIVE.");
            }
        }
        return info;
    }

    private static void wipe(char[] c) { if (c != null) Arrays.fill(c, '\0'); }
}
