package com.smartresident.cards.model;

import java.util.Arrays;

/**
 * PIN ban đầu (6 chữ số) và PUK (8 chữ số) sinh ngẫu nhiên ở bước 5, để UI hiển thị MỘT LẦN cho nhân viên/cư dân.
 * Không bao giờ được lưu DB/log. UI phải gọi {@link #wipe()} ngay sau khi hiển thị. toString không lộ giá trị.
 */
public final class InitialSecrets {
    private final char[] pin;
    private final char[] puk;

    public InitialSecrets(char[] pin, char[] puk) {
        this.pin = pin;
        this.puk = puk;
    }

    /** Tham chiếu mảng nội bộ (không sao chép) để UI vẽ rồi {@link #wipe()}. */
    public char[] pin() { return pin; }

    public char[] puk() { return puk; }

    public void wipe() {
        Arrays.fill(pin, '\0');
        Arrays.fill(puk, '\0');
    }

    @Override
    public String toString() { return "InitialSecrets[***]"; }
}
