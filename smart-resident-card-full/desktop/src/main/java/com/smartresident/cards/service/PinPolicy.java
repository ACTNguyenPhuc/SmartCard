package com.smartresident.cards.service;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;

/** Chính sách PIN (đặc tả 6.5): 6–8 chữ số, không phải dãy lặp (111111) hoặc dãy liên tiếp tăng/giảm (123456, 654321). */
public final class PinPolicy {
    private PinPolicy() {}

    public static final int MIN = 6;
    public static final int MAX = 8;

    /** @throws AppException VALIDATION_ERROR nếu vi phạm (message không chứa PIN) */
    public static void validate(char[] pin) {
        if (pin == null || pin.length < MIN || pin.length > MAX) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "PIN phải gồm 6–8 chữ số.");
        }
        for (char ch : pin) {
            if (ch < '0' || ch > '9') throw new AppException(ErrorCode.VALIDATION_ERROR, "PIN chỉ được gồm chữ số.");
        }
        boolean same = true, asc = true, desc = true;
        for (int i = 1; i < pin.length; i++) {
            if (pin[i] != pin[0]) same = false;
            if (pin[i] != pin[i - 1] + 1) asc = false;
            if (pin[i] != pin[i - 1] - 1) desc = false;
        }
        if (same || asc || desc) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "PIN quá dễ đoán: không dùng dãy số lặp hoặc liên tiếp.");
        }
    }

    /** PUK: đúng 8 chữ số, không phải dãy lặp hoặc liên tiếp (cùng quy tắc "dễ đoán" như PIN). */
    public static void validatePuk(char[] puk) {
        if (puk == null || puk.length != 8) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "PUK phải gồm đúng 8 chữ số.");
        }
        for (char ch : puk) {
            if (ch < '0' || ch > '9') throw new AppException(ErrorCode.VALIDATION_ERROR, "PUK chỉ được gồm chữ số.");
        }
        boolean same = true, asc = true, desc = true;
        for (int i = 1; i < puk.length; i++) {
            if (puk[i] != puk[0]) same = false;
            if (puk[i] != puk[i - 1] + 1) asc = false;
            if (puk[i] != puk[i - 1] - 1) desc = false;
        }
        if (same || asc || desc) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "PUK quá dễ đoán: không dùng dãy số lặp hoặc liên tiếp.");
        }
    }
}
