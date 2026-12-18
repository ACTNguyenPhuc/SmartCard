package com.smartresident.facility.model;

import com.smartresident.cardauth.CardAuthResult;
import com.smartresident.cardauth.SignedPayment;

import java.time.Instant;

/**
 * Bằng chứng xác thực chủ thẻ cho MỘT check-in, do {@code UsageService.authorizeCheckIn} trả về:
 * miễn phí = {@code auth} (PIN + chữ ký challenge); có phí = {@code signed} (PIN + chữ ký giao dịch có amount_minor/currency/
 * facility, ràng số tiền vào chữ ký). {@code validUntil}: quá hạn phải xác thực lại. Giữ lại để "override" mà không hỏi PIN lần hai.
 */
public record CheckInProof(CardAuthResult auth, SignedPayment signed, FeeQuote quote, Instant validUntil) {

    public boolean isValidNow() { return Instant.now().isBefore(validUntil); }
}
