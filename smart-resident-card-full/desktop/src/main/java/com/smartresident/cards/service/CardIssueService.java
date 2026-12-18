package com.smartresident.cards.service;

import com.smartresident.card.CardManager;
import com.smartresident.carddata.CardResidentDataService;
import com.smartresident.photo.CardPhotoService;
import com.smartresident.recovery.EscrowService;
import com.smartresident.recovery.RecoveryKeyService;
import com.smartresident.resident.service.ResidentAccountService;
import com.smartresident.card.CardService;
import com.smartresident.cards.model.BlockReason;
import com.smartresident.cards.model.CardRecord;
import com.smartresident.cards.model.ChipOptions;
import com.smartresident.cards.model.LifecycleResult;
import com.smartresident.cards.repo.CardRepository;
import com.smartresident.db.Db;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;

import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Cấp phát và cấp lại thẻ (FR-06, FR-08, đặc tả 5.1; thiết kế khóa v2: docs/KEY_MANAGEMENT.md). Service chỉ là "nhà máy" phiên: {@link #begin(UUID)} kiểm tra cư dân
 * (bước 1) và trả {@link IssueSession} — đối tượng có trạng thái, UI gọi lần lượt từng bước (mỗi lệnh chạy trong
 * {@code Async}, không trên EDT). Xem javadoc của {@link IssueSession} về luồng, xử lý lỗi và bất biến an toàn.
 *
 * <p>Quyền: CARD_ISSUE (cấp lại cần thêm CARD_REVOKE).
 */
public class CardIssueService {

    final CardRepository repo = new CardRepository();
    final Supplier<CardService> cards;
    final Consumer<CardManager.ServerSideState> serverState;
    private final CardLifecycleService lifecycle;
    final RecoveryKeyService recovery = new RecoveryKeyService();
    final EscrowService escrow = new EscrowService();
    final ResidentAccountService accounts = new ResidentAccountService();
    final CardResidentDataService data;
    final CardPhotoService photos;

    /** Dùng CardManager.get() (reader đang chọn). */
    public CardIssueService() {
        this(() -> CardManager.get().service(), s -> CardManager.get().setServerSideState(s));
    }

    /** Cho test: cấp CardService cố định và bộ nhận trạng thái server-side. */
    public CardIssueService(Supplier<CardService> cards, Consumer<CardManager.ServerSideState> serverState) {
        this.cards = cards;
        this.serverState = serverState;
        this.lifecycle = new CardLifecycleService(cards, serverState);
        this.data = new CardResidentDataService(cards);
        this.photos = new CardPhotoService(cards);
    }

    /**
     * Bước 1 — chọn cư dân: cư dân phải tồn tại, ACTIVE và chưa có thẻ sống (PREPARING/PENDING/ACTIVE/BLOCKED).
     * Chưa ghi gì vào DB; hồ sơ thẻ chỉ được tạo ở bước 4.
     */
    public IssueSession begin(UUID residentId) {
        Guard.require(Permission.CARD_ISSUE);
        requireRecoveryKey();
        String[] res = Db.tx(c -> checkEligible(c, residentId, null));
        return new IssueSession(this, residentId, res[0], res[1]);
    }

    /**
     * Cấp lại thẻ (FR-08): thu hồi thẻ cũ (REVOKED + mọi khóa REVOKED, kèm lý do/ghi chú, tùy chọn khóa chip bằng PUK) rồi mở
     * phiên cấp phát MỚI với card_id/key_id mới (không tái sử dụng khóa cũ). Thẻ cũ đã REVOKED/PERSONALIZATION_FAILED thì bỏ qua
     * bước thu hồi. Cư dân phải ACTIVE (kiểm tra TRƯỚC khi thu hồi để không thu hồi rồi mới phát hiện không cấp lại được).
     */
    public IssueSession reissue(UUID oldCardId, BlockReason reason, String note, ChipOptions chip) {
        Guard.require(Permission.CARD_ISSUE);
        Guard.require(Permission.CARD_REVOKE);
        requireRecoveryKey();   // kiểm TRƯỚC khi thu hồi thẻ cũ: không thu hồi rồi mới biết không cấp lại được
        CardRecord[] old = new CardRecord[1];
        Db.txVoid(c -> {
            old[0] = repo.find(c, oldCardId, false);
            if (old[0] == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy thẻ cần cấp lại.");
            checkEligible(c, old[0].residentId(), oldCardId);
        });
        LifecycleResult rev = null;
        if (old[0].live()) rev = lifecycle.revoke(oldCardId, reason, note, chip);
        IssueSession s = begin(old[0].residentId());
        s.previousRevocation(rev);
        return s;
    }

    /**
     * Thẻ mới cần khóa Recovery ACTIVE để nạp vào chip (tạo W_recovery). Thiếu: INVALID_STATE kèm hướng dẫn cho Quản trị viên
     * (RecoveryKeyService.activeKey()). Gọi sớm để không tạo hồ sơ thẻ dở dang.
     */
    void requireRecoveryKey() {
        recovery.activeKey();
    }

    /** Kiểm tra cư dân đủ điều kiện (trả {mã, họ tên}); {@code exceptCardId}: thẻ được bỏ qua khi đếm thẻ sống. */
    String[] checkEligible(java.sql.Connection c, UUID residentId, UUID exceptCardId) throws java.sql.SQLException {
        String[] res = residentId == null ? null : repo.residentInfo(c, residentId);
        if (res == null) throw new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy cư dân.");
        if (!"ACTIVE".equals(res[3])) {
            throw new AppException(ErrorCode.INVALID_STATE, "Cư dân " + res[0] + " đang ở trạng thái " + res[3] + ", chỉ cấp thẻ cho cư dân ACTIVE.");
        }
        CardRecord live = repo.liveCardOf(c, residentId);
        if (live != null && !live.cardId().equals(exceptCardId)) {
            throw new AppException(ErrorCode.CONFLICT, "Cư dân " + res[0] + " đã có thẻ " + live.cardNumber() + " (" + live.status()
                    + "). Hãy thu hồi thẻ cũ hoặc dùng chức năng Cấp lại.");
        }
        return new String[] {res[0], res[1]};
    }
}
