package com.smartresident.cards.service;

import com.smartresident.cardauth.CardAuthFlow;
import com.smartresident.audit.Audit;
import com.smartresident.card.Apdu;
import com.smartresident.card.CardInfo;
import com.smartresident.card.CardManager;
import com.smartresident.card.CardService;
import com.smartresident.cards.model.BlockReason;
import com.smartresident.cards.model.CardRecord;
import com.smartresident.cards.model.ChipMatch;
import com.smartresident.cards.model.ChipOptions;
import com.smartresident.cards.model.KeyRecord;
import com.smartresident.cards.model.LifecycleResult;
import com.smartresident.cards.model.PinVerifyResult;
import com.smartresident.cards.repo.CardRepository;
import com.smartresident.db.Db;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.resident.repo.SqlUtil;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.security.Session;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Vòng đời thẻ sau khi phát hành: khóa / thu hồi / mở khóa thẻ (FR-08), mở khóa PIN (FR-11), đổi PIN (FR-10) và
 * xác thực PIN (FR-09).
 *
 * <h3>Nguyên tắc khóa thẻ (đặc tả 5.4)</h3>
 * Khóa/thu hồi thực hiện ở DATABASE TRƯỚC, trong MỘT transaction ({@code Db.tx}): cập nhật trạng thái + blocked_at/revoked_at,
 * thu hồi khóa (chỉ khi thu hồi thẻ), ghi card_status_history và audit (fail-closed). Sau khi commit, mọi xác thực online
 * (CardAuthService) bị từ chối ngay vì thẻ không còn ACTIVE. Việc khóa chip là TÙY CHỌN (cần PUK, thẻ đúng card_id đang trong
 * reader); lỗi chip chỉ sinh cảnh báo trong {@link LifecycleResult#warnings()} và KHÔNG làm hỏng việc khóa DB.
 * Nếu thẻ trong reader khớp card_id, trạng thái server-side được báo cho {@link CardManager#setServerSideState}.
 *
 * <p>PIN/PUK chỉ đi vào {@link CardService}; mảng char[]/byte[] bí mật do người gọi truyền vào bị xóa (Arrays.fill) khi
 * hàm trả về (kể cả khi lỗi). Audit chỉ ghi số lượt còn lại, không bao giờ ghi PIN/PUK.
 */
public class CardLifecycleService {

    private final CardRepository repo = new CardRepository();
    private final Supplier<CardService> cards;
    private final Consumer<CardManager.ServerSideState> serverState;

    /** Dùng CardManager.get(). */
    public CardLifecycleService() {
        this(() -> CardManager.get().service(), s -> CardManager.get().setServerSideState(s));
    }

    /** Cho test: cấp CardService cố định và bộ nhận trạng thái server-side. */
    public CardLifecycleService(Supplier<CardService> cards, Consumer<CardManager.ServerSideState> serverState) {
        this.cards = cards;
        this.serverState = serverState;
    }

    // ============================================================ FR-08: khóa / thu hồi / mở khóa thẻ

    public LifecycleResult block(UUID cardId, BlockReason reason, String note) {
        return block(cardId, reason, note, ChipOptions.NONE);
    }

    /** Khóa thẻ (ACTIVE hoặc PENDING -> BLOCKED). Quyền CARD_BLOCK. Khóa công khai vẫn ACTIVE (mở khóa lại được). */
    public LifecycleResult block(UUID cardId, BlockReason reason, String note, ChipOptions chip) {
        ChipOptions opt = chip == null ? ChipOptions.NONE : chip;
        try {
            Guard.require(Permission.CARD_BLOCK);
            return changeState(cardId, reason, note, opt, false);
        } finally {
            wipe(opt.puk());
        }
    }

    public LifecycleResult revoke(UUID cardId, BlockReason reason, String note) {
        return revoke(cardId, reason, note, ChipOptions.NONE);
    }

    /**
     * Thu hồi thẻ (PREPARING/PENDING/ACTIVE/BLOCKED -> REVOKED) và thu hồi toàn bộ khóa (REVOKED). Không hoàn tác.
     * Quyền CARD_REVOKE.
     */
    public LifecycleResult revoke(UUID cardId, BlockReason reason, String note, ChipOptions chip) {
        ChipOptions opt = chip == null ? ChipOptions.NONE : chip;
        try {
            Guard.require(Permission.CARD_REVOKE);
            return changeState(cardId, reason, note, opt, true);
        } finally {
            wipe(opt.puk());
        }
    }

    private LifecycleResult changeState(UUID cardId, BlockReason reason, String note, ChipOptions opt, boolean revoke) {
        if (reason == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng chọn lý do.");
        String n = SqlUtil.trimToNull(note);
        if (n != null && n.length() > 500) throw new AppException(ErrorCode.VALIDATION_ERROR, "Ghi chú tối đa 500 ký tự.");
        if (opt.requireChipMatch()) requireChipNotMismatch(cardId);

        String target = revoke ? "REVOKED" : "BLOCKED";
        String[] number = new String[1];
        Db.txVoid(c -> number[0] = changeStateInTx(c, cardId, reason, n, revoke));
        // DB đã commit: từ đây xác thực online bị từ chối. Phần chip chỉ là bổ sung.
        return chipFollowUp(cardId, number[0], target, opt, Apdu.STATE_BLOCKED,
                revoke ? CardManager.ServerSideState.REVOKED : CardManager.ServerSideState.BLOCKED);
    }

    /**
     * Phần DB của khóa/thu hồi, chạy trong transaction của người gọi (khóa dòng thẻ, kiểm tra chuyển trạng thái, đổi trạng thái,
     * thu hồi khóa nếu thu hồi, ghi card_status_history và audit fail-closed). Trả số thẻ. KHÔNG kiểm quyền: người gọi đã Guard.
     * Ký quỹ khóa (card_key_escrow) và bản sao lưu bản mã KHÔNG bị xóa khi thu hồi - cần cho khôi phục khi mất thẻ.
     */
    String changeStateInTx(java.sql.Connection c, UUID cardId, BlockReason reason, String note, boolean revoke) throws java.sql.SQLException {
        String target = revoke ? "REVOKED" : "BLOCKED";
        CardRecord k = repo.find(c, cardId, true);
        if (k == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy thẻ.");
        checkTransition(k, revoke);
        Session s = Session.current();
        UUID actor = s == null ? null : s.userId();
        int revokedKeys = 0;
        if (revoke) {
            repo.markRevoked(c, cardId, reason.name(), note);
            revokedKeys = repo.revokeKeys(c, cardId);
        } else {
            repo.markBlocked(c, cardId, reason.name(), note);
        }
        repo.addHistory(c, cardId, k.status(), target, reason.name() + (note == null ? "" : ": " + note), actor);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("from", k.status());
        d.put("reason", reason.name());
        if (note != null) d.put("note", note);
        if (revoke) d.put("revokedKeys", revokedKeys);
        Audit.logCritical(c, revoke ? "CARD_REVOKED" : "CARD_BLOCKED", "CARD", k.cardNumber(), Audit.SUCCESS, d);
        return k.cardNumber();
    }

    private static void checkTransition(CardRecord k, boolean revoke) {
        String st = k.status();
        if (st.equals("REVOKED")) throw new AppException(ErrorCode.CARD_REVOKED, "Thẻ " + k.cardNumber() + " đã bị thu hồi trước đó.");
        if (st.equals("PERSONALIZATION_FAILED")) {
            throw new AppException(ErrorCode.INVALID_STATE, "Thẻ " + k.cardNumber() + " cá thể hóa lỗi, không thể khóa/thu hồi.");
        }
        if (!revoke) {
            if (st.equals("BLOCKED")) throw new AppException(ErrorCode.CARD_BLOCKED, "Thẻ " + k.cardNumber() + " đã bị khóa trước đó.");
            if (!st.equals("ACTIVE") && !st.equals("PENDING")) {
                throw new AppException(ErrorCode.INVALID_STATE, "Chỉ khóa được thẻ ACTIVE hoặc PENDING (hiện là " + st + ").");
            }
        }
    }

    /** Mở khóa thẻ BLOCKED -> ACTIVE (quyền CARD_BLOCK, bắt buộc có lý do, khóa phải còn ACTIVE). Thẻ REVOKED không mở lại được. */
    public LifecycleResult unblockCard(UUID cardId, String reason, ChipOptions chip) {
        ChipOptions opt = chip == null ? ChipOptions.NONE : chip;
        try {
            Guard.require(Permission.CARD_BLOCK);
            String rs = SqlUtil.trimToNull(reason);
            if (rs == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng nhập lý do mở khóa thẻ.");
            if (rs.length() > 250) throw new AppException(ErrorCode.VALIDATION_ERROR, "Lý do tối đa 250 ký tự.");
            if (opt.requireChipMatch()) requireChipNotMismatch(cardId);
            String[] number = new String[1];
            Db.txVoid(c -> {
                CardRecord k = repo.find(c, cardId, true);
                if (k == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy thẻ.");
                number[0] = k.cardNumber();
                if (k.status().equals("REVOKED")) throw new AppException(ErrorCode.CARD_REVOKED, "Thẻ đã bị thu hồi, không thể mở khóa. Hãy cấp lại thẻ.");
                if (!k.status().equals("BLOCKED")) throw new AppException(ErrorCode.INVALID_STATE, "Thẻ không ở trạng thái BLOCKED (hiện là " + k.status() + ").");
                KeyRecord key = repo.currentKey(c, cardId);
                if (key == null || !key.status().equals("ACTIVE")) {
                    throw new AppException(ErrorCode.INVALID_STATE, "Khóa số của thẻ không còn ACTIVE; không thể mở khóa thẻ.");
                }
                Session s = Session.current();
                repo.markUnblocked(c, cardId);
                repo.addHistory(c, cardId, "BLOCKED", "ACTIVE", "Mở khóa thẻ: " + rs, s == null ? null : s.userId());
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("reason", rs);
                Audit.logCritical(c, "CARD_UNBLOCKED", "CARD", k.cardNumber(), Audit.SUCCESS, d);
            });
            return chipFollowUp(cardId, number[0], "ACTIVE", opt, Apdu.STATE_ACTIVE, CardManager.ServerSideState.NONE);
        } finally {
            wipe(opt.puk());
        }
    }

    // ---- phần chip sau khi DB đã commit (không ném lỗi)

    private LifecycleResult chipFollowUp(UUID cardId, String number, String newStatus, ChipOptions opt, int chipTarget,
                                         CardManager.ServerSideState ss) {
        List<String> warnings = new ArrayList<>();
        boolean inReader = false, synced = false;
        try {
            CardService svc = cards.get();
            CardInfo info = svc.getCardInfo();
            if (cardId.equals(info.cardId())) {
                inReader = true;
                serverState.accept(ss);
                if (info.state() == chipTarget) {
                    synced = true;
                } else if (opt.puk() != null) {
                    try {
                        svc.setCardState(chipTarget, opt.puk());
                        synced = true;
                    } catch (AppException e) {
                        warnings.add("Đã cập nhật hệ thống nhưng không đổi được trạng thái chip: " + e.getMessage());
                    }
                } else {
                    warnings.add(chipTarget == Apdu.STATE_BLOCKED
                            ? "Thẻ đang nằm trong đầu đọc nhưng chip chưa bị khóa (không nhập PUK). Hệ thống đã từ chối thẻ này ở mọi nghiệp vụ online."
                            : "Thẻ đang nằm trong đầu đọc nhưng chip vẫn BLOCKED (không nhập PUK); cần PUK để kích hoạt lại chip.");
                }
            }
        } catch (AppException ignored) {
            // không có reader/thẻ, hoặc thẻ khác trong reader: bình thường (thẻ có thể đã mất)
        } catch (RuntimeException e) {
            warnings.add("Không đọc được chip sau khi cập nhật hệ thống.");
        }
        return new LifecycleResult(cardId, number, newStatus, inReader, synced, warnings);
    }

    private void requireChipNotMismatch(UUID cardId) {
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
            return;   // không đọc được chip: không chặn
        }
        ChipMatch m = ChipComparator.compare(rec[0], key[0], svc);
        if (m.status() == ChipMatch.Status.MISMATCH) {
            throw new AppException(ErrorCode.INVALID_STATE, m.message() + " " + String.join(" ", m.details()));
        }
    }

    // ============================================================ FR-11: mở khóa PIN

    /**
     * Mở khóa PIN bằng PUK (quyền CARD_UNBLOCK, thẻ phải đúng card_id đang nằm trong reader và ACTIVE trong DB).
     * {@code identityVerified} do UI xác nhận (nhân viên đã đối chiếu giấy tờ); false => từ chối. Lý do bắt buộc và được audit
     * kèm người thực hiện. Không có thao tác "xóa retry counter" trong DB: bộ đếm nằm trên chip.
     * puk (8 chữ số ASCII) và newPin bị xóa sau khi gọi.
     */
    public void unblockPin(UUID cardId, byte[] puk, char[] newPin, String reason, boolean identityVerified) {
        try {
            Guard.require(Permission.CARD_UNBLOCK);
            if (!identityVerified) {
                throw new AppException(ErrorCode.VALIDATION_ERROR, "Cần xác minh danh tính cư dân ngoài hệ thống trước khi mở khóa PIN.");
            }
            String rs = SqlUtil.trimToNull(reason);
            if (rs == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng nhập lý do mở khóa PIN.");
            if (rs.length() > 200) throw new AppException(ErrorCode.VALIDATION_ERROR, "Lý do tối đa 200 ký tự.");
            if (puk == null || !Apdu.isPukFormat(puk, 0, puk.length)) {
                throw new AppException(ErrorCode.VALIDATION_ERROR, "Mã PUK gồm " + Apdu.PUK_MIN_LEN + "–" + Apdu.PUK_MAX_LEN + " chữ số.");
            }
            PinPolicy.validateNewPin(newPin);   // PIN mới theo chính sách và KHÔNG được là PIN mặc định
            CardRecord rec = loadCard(cardId);
            requireUsableForPin(rec);
            CardService svc = cards.get();
            CardInfo info = svc.getCardInfo();
            if (!cardId.equals(info.cardId())) {
                throw new AppException(ErrorCode.CARD_MISMATCH, "Thẻ trong đầu đọc không phải thẻ " + rec.cardNumber() + ".");
            }
            boolean wasBlocked = info.pinTriesLeft() == 0;
            try {
                svc.unblockPin(puk, newPin);
            } catch (AppException e) {
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("errorCode", e.code().name());
                d.put("retriesLeft", e.retriesLeft());
                d.put("reason", rs);
                Audit.log("CARD_PIN_UNBLOCK_FAILED", "CARD", rec.cardNumber(), Audit.DENIED, d);
                throw e;
            }
            Session s = Session.current();
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("reason", rs);
            d.put("pinWasBlocked", wasBlocked);
            d.put("identityVerified", true);
            Db.txVoid(c -> {
                repo.addHistory(c, cardId, rec.status(), rec.status(), "Mở khóa PIN: " + rs, s == null ? null : s.userId());
                repo.markPinChanged(c, cardId);   // chip đã xóa PIN_MUST_CHANGE khi đặt PIN mới: DB phải khớp
                Audit.logCritical(c, "CARD_PIN_UNBLOCKED", "CARD", rec.cardNumber(), Audit.SUCCESS, d);
            });
        } finally {
            wipe(puk);
            wipe(newPin);
        }
    }

    // ============================================================ FR-10: đổi PIN

    /**
     * Đổi PIN (quyền CARD_VERIFY): xác minh PIN cũ trên chip rồi CHANGE_PIN. Thẻ trong reader phải ACTIVE (DB + chip).
     * PIN mới theo {@link PinPolicy} và phải khác PIN cũ. Mảng PIN bị xóa sau khi gọi.
     */
    public void changePin(char[] oldPin, char[] newPin) {
        try {
            Guard.require(Permission.CARD_VERIFY);
            PinPolicy.validateNewPin(newPin);   // 6–8 số, không dễ đoán, không phải PIN mặc định
            if (Arrays.equals(oldPin, newPin)) throw new AppException(ErrorCode.VALIDATION_ERROR, "PIN mới phải khác PIN hiện tại.");
            CardService svc = cards.get();
            CardInfo info = svc.getCardInfo();
            CardRecord rec = cardOfChip(info);
            requireUsableForPin(rec);
            if (info.state() != Apdu.STATE_ACTIVE) {
                throw new AppException(ErrorCode.INVALID_STATE, "Thẻ trên chip chưa ở trạng thái ACTIVE.");
            }
            final boolean first = info.pinMustChange();   // cờ PIN_MUST_CHANGE trước khi đổi: đây là lần đổi PIN mặc định đầu tiên
            try {
                verifyOnChip(svc, rec, oldPin);
                svc.changePin(newPin);
            } finally {
                svc.resetSessionQuietly();
            }
            // chip đã đổi PIN (và xóa cờ). Ghi DB là bổ sung: không làm mất kết quả đã thành công trên chip nếu DB lỗi.
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("firstChange", first);
            try {
                Db.txVoid(c -> {
                    repo.markPinChanged(c, rec.cardId());
                    Audit.logCritical(c, "CARD_PIN_CHANGED", "CARD", rec.cardNumber(), Audit.SUCCESS, d);
                });
            } catch (AppException e) {
                if (first) {
                    throw new AppException(e.code(), "PIN đã được đổi trên thẻ nhưng hệ thống chưa ghi nhận được (" + e.getMessage()
                            + "). Hãy mở lại màn hình để đồng bộ.", e);
                }
                Audit.log("CARD_PIN_CHANGED", "CARD", rec.cardNumber(), Audit.SUCCESS, d);
            }
        } finally {
            wipe(oldPin);
            wipe(newPin);
        }
    }

    // ============================================================ FR-09: xác thực PIN (không ký)

    /**
     * Xác thực PIN trên chip (quyền CARD_VERIFY) và cập nhật CardManager (qua observer của CardService). Chỉ audit nhẹ:
     * PIN_VERIFY_OK / PIN_INVALID (kèm retriesLeft) / PIN_BLOCKED — KHÔNG ghi PIN. Thẻ BLOCKED/REVOKED bị từ chối.
     * @return số lượt còn lại sau khi verify đúng. PIN bị xóa sau khi gọi.
     */
    public PinVerifyResult verifyPinOnly(char[] pin) {
        try {
            Guard.require(Permission.CARD_VERIFY);
            CardService svc = cards.get();
            CardInfo info = svc.getCardInfo();
            CardRecord rec = cardOfChip(info);
            try {
                requireUsableForPin(rec);
            } catch (AppException e) {
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("errorCode", e.code().name());
                Audit.log("PIN_VERIFY_DENIED", "CARD", rec.cardNumber(), Audit.DENIED, d);
                throw e;
            }
            if (info.state() == Apdu.STATE_BLOCKED) throw new AppException(ErrorCode.CARD_BLOCKED, "Thẻ trên chip đang bị khóa.");
            verifyOnChip(svc, rec, pin);
            int left = info.pinTriesLeft();
            try {
                left = svc.getCardInfo().pinTriesLeft();
            } catch (AppException ignored) {
                // giữ giá trị trước đó
            }
            boolean mustChange = info.pinMustChange();
            try {
                mustChange = svc.getCardInfo().pinMustChange();
            } catch (AppException ignored) {
                // giữ giá trị trước đó
            }
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("retriesLeft", left);
            if (mustChange) d.put("pinChangeRequired", true);
            Audit.log("PIN_VERIFY_OK", "CARD", rec.cardNumber(), Audit.SUCCESS, d);
            return new PinVerifyResult(rec.cardId(), rec.cardNumber(), left, mustChange);
        } finally {
            wipe(pin);
        }
    }

    // ---- nội bộ PIN

    private void verifyOnChip(CardService svc, CardRecord rec, char[] pin) {
        try {
            CardAuthFlow.verifyPinThenCardAuth(svc, pin);
        } catch (AppException e) {
            if (e.code() == ErrorCode.PIN_INVALID || e.code() == ErrorCode.PIN_BLOCKED) {
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("retriesLeft", e.code() == ErrorCode.PIN_BLOCKED ? 0 : e.retriesLeft());
                Audit.log(e.code() == ErrorCode.PIN_BLOCKED ? "PIN_BLOCKED" : "PIN_INVALID", "CARD", rec.cardNumber(), Audit.DENIED, d);
            }
            throw e;
        }
    }

    private CardRecord cardOfChip(CardInfo info) {
        if (info.isBlank()) throw new AppException(ErrorCode.CARD_ERROR, "Thẻ chưa được cá thể hóa.");
        CardRecord[] rec = new CardRecord[1];
        Db.txVoid(c -> rec[0] = repo.find(c, info.cardId(), false));
        if (rec[0] == null) throw new AppException(ErrorCode.CARD_MISMATCH, "Thẻ trong đầu đọc không có trong hệ thống.");
        return rec[0];
    }

    private CardRecord loadCard(UUID cardId) {
        CardRecord[] rec = new CardRecord[1];
        Db.txVoid(c -> rec[0] = repo.find(c, cardId, false));
        if (rec[0] == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy thẻ.");
        return rec[0];
    }

    private static void requireUsableForPin(CardRecord rec) {
        switch (rec.status()) {
            case "ACTIVE" -> { }
            case "BLOCKED" -> throw new AppException(ErrorCode.CARD_BLOCKED);
            case "REVOKED" -> throw new AppException(ErrorCode.CARD_REVOKED);
            default -> throw new AppException(ErrorCode.INVALID_STATE, "Thẻ " + rec.cardNumber() + " chưa ở trạng thái ACTIVE (" + rec.status() + ").");
        }
    }

    private static void wipe(byte[] b) { if (b != null) Arrays.fill(b, (byte) 0); }

    private static void wipe(char[] c) { if (c != null) Arrays.fill(c, '\0'); }
}
