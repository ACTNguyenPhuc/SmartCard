package com.smartresident.card;

public class SmartCardException extends Exception {
    private final int sw;

    public SmartCardException(String message) {
        this(message, -1);
    }

    public SmartCardException(String message, int sw) {
        super(message);
        this.sw = sw;
    }

    public SmartCardException(String message, Throwable cause) {
        super(message, cause);
        this.sw = -1;
    }

    /** Status word (SW1SW2) trả về từ thẻ, hoặc -1 nếu không có. */
    public int getSw() {
        return sw;
    }
}
