package com.smartresident.recovery;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;

import java.security.PublicKey;
import java.util.Arrays;
import java.util.UUID;

/**
 * Giữ Master Key (MK) trong RAM trong lúc Recovery Service thực hiện khôi phục. MK KHÔNG có accessor công khai:
 * chỉ có thể dùng để tạo {@code mkT = OAEP-SHA256(khóa vận chuyển của thẻ mới, MK)} qua {@link #encryptFor}.
 * Dùng với try-with-resources; {@link #close()} xóa MK (Arrays.fill). Sau khi đóng mọi thao tác ném INVALID_STATE.
 * {@code wDek} là bản mã GCM (60 B) nên không bí mật và vẫn đọc được sau khi đóng.
 */
public final class MasterKeyHandle implements AutoCloseable {

    private final UUID requestId;
    private final UUID cardId;
    private final UUID escrowId;
    private final byte[] wDek;
    private byte[] mk;

    MasterKeyHandle(UUID requestId, UUID cardId, UUID escrowId, byte[] mk, byte[] wDek) {
        this.requestId = requestId;
        this.cardId = cardId;
        this.escrowId = escrowId;
        this.mk = mk;
        this.wDek = wDek.clone();
    }

    public UUID requestId() { return requestId; }
    /** Thẻ cũ (đã mất) mà MK thuộc về. */
    public UUID cardId() { return cardId; }
    public UUID escrowId() { return escrowId; }
    /** {@code W_DEK} (iv12 ‖ ct32 ‖ tag16 = 60 B) của thẻ cũ: ghi nguyên văn vào thẻ mới cùng {@code mkT}. */
    public byte[] wDek() { return wDek.clone(); }
    public synchronized boolean isClosed() { return mk == null; }

    /** {@code mkT = OAEP-SHA256/MGF1-SHA256(transportKey, MK)} (256 B) cho {@code PERSONALIZE_RESTORE}. */
    public synchronized byte[] encryptFor(PublicKey transportKey) {
        if (mk == null) throw new AppException(ErrorCode.INVALID_STATE, "Master Key đã bị xóa khỏi bộ nhớ.");
        return RecoveryCrypto.encryptMk(transportKey, mk);
    }

    /** Như trên, khóa vận chuyển ở dạng thô 259 B ({@code modulus[256] ‖ exponent[3]}) do {@code GET_TRANSPORT_KEY} trả về. */
    public byte[] encryptFor(byte[] transportKeyRaw259) {
        return encryptFor(RecoveryCrypto.fromRaw(transportKeyRaw259));
    }

    @Override
    public synchronized void close() {
        if (mk != null) {
            Arrays.fill(mk, (byte) 0);
            mk = null;
        }
    }

    /** Chỉ để test: tham chiếu mảng MK thật (để kiểm tra đã bị xóa sau close). */
    synchronized byte[] mkRefForTest() { return mk; }

    @Override public String toString() { return "MasterKeyHandle[request=" + requestId + ", closed=" + isClosed() + "]"; }
}
