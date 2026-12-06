package com.smartresident.card;

/** Lắng nghe thay đổi trạng thái thẻ/reader. Có thể được gọi từ thread nền: UI phải SwingUtilities.invokeLater. */
@FunctionalInterface
public interface CardStateListener {
    void onCardStateChanged(CardState newState, String readerName);
}
