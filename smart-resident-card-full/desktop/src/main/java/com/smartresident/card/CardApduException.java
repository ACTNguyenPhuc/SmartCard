package com.smartresident.card;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;

/** AppException do thẻ trả SW lỗi; giữ SW1SW2 (không nhạy cảm) để lớp trên phân biệt khi cần. */
public class CardApduException extends AppException {
    private static final long serialVersionUID = 1L;
    private final int sw;

    public CardApduException(int sw, ErrorCode code, String message, int retriesLeft) {
        super(code, message, null, retriesLeft);
        this.sw = sw;
    }

    /** SW1SW2 thẻ trả về (vd 0x6982). */
    public int sw() { return sw; }
}
