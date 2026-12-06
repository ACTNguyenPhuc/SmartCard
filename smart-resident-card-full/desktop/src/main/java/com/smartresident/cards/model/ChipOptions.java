package com.smartresident.cards.model;

/**
 * Tùy chọn thao tác trên chip kèm khóa/thu hồi/mở khóa thẻ.
 * {@code puk} (8 chữ số ASCII, nullable): nếu có và thẻ đúng card_id đang nằm trong reader thì gửi SET_CARD_STATE.
 * Mảng puk bị XÓA (Arrays.fill) sau khi service dùng xong.
 * {@code requireChipMatch}: true => nếu đối chiếu chip–DB ra MISMATCH thì ném INVALID_STATE (NOT_READ vẫn cho qua vì thẻ mất là bình thường).
 */
public record ChipOptions(byte[] puk, boolean requireChipMatch) {
    public static final ChipOptions NONE = new ChipOptions(null, false);

    public static ChipOptions withPuk(byte[] puk) { return new ChipOptions(puk, false); }

    public static ChipOptions strict(byte[] puk) { return new ChipOptions(puk, true); }
}
