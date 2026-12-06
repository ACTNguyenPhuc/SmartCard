package com.smartresident.wallet.model;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;
import java.util.Set;

/** Định dạng và quy đổi tiền tệ. Tiền luôn là BigDecimal; số đơn vị nhỏ nhất (long) chỉ dùng cho payload ký. */
public final class Money {
    private Money() {}

    private static final Set<String> ZERO_DECIMAL = Set.of("VND", "JPY", "KRW");

    /** Số chữ số thập phân của đơn vị nhỏ nhất (VND = 0: 1 đồng). */
    public static int exponent(String currency) {
        return currency != null && ZERO_DECIMAL.contains(currency.toUpperCase(Locale.ROOT)) ? 0 : 2;
    }

    /** "2,350,000 ₫" (VND) hoặc "12.50 USD". */
    public static String format(BigDecimal v, String currency) {
        if (v == null) return "";
        String cur = currency == null ? "VND" : currency;
        DecimalFormat f = new DecimalFormat(exponent(cur) == 0 ? "#,##0" : "#,##0.00", DecimalFormatSymbols.getInstance(Locale.US));
        return f.format(v) + ("VND".equalsIgnoreCase(cur) ? " ₫" : " " + cur);
    }

    public static String format(BigDecimal v) { return format(v, "VND"); }

    /** "+500,000 ₫" cho CREDIT, "-120,000 ₫" cho DEBIT. */
    public static String signed(BigDecimal amount, String direction, String currency) {
        return ("CREDIT".equals(direction) ? "+" : "-") + format(amount, currency);
    }

    /** Số có dấu: CREDIT = +amount, DEBIT = -amount. */
    public static BigDecimal signedValue(BigDecimal amount, String direction) {
        return "CREDIT".equals(direction) ? amount : amount.negate();
    }

    /** Kiểm tra số tiền hợp lệ (&gt; 0, không lẻ quá đơn vị nhỏ nhất) và trả về giá trị đã chuẩn hóa scale. */
    public static BigDecimal normalize(BigDecimal amount, String currency) {
        if (amount == null) throw new AppException(ErrorCode.VALIDATION_ERROR, "Vui lòng nhập số tiền.");
        if (amount.signum() <= 0) throw new AppException(ErrorCode.VALIDATION_ERROR, "Số tiền phải lớn hơn 0.");
        try {
            return amount.setScale(exponent(currency), RoundingMode.UNNECESSARY);
        } catch (ArithmeticException e) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, exponent(currency) == 0
                    ? "Số tiền " + currency + " phải là số nguyên (không có phần lẻ)."
                    : "Số tiền chỉ được có tối đa 2 chữ số thập phân.");
        }
    }

    /** Số tiền theo đơn vị nhỏ nhất (VND = đồng) cho payload ký. */
    public static long toMinor(BigDecimal amount, String currency) {
        try {
            return amount.setScale(exponent(currency), RoundingMode.UNNECESSARY).movePointRight(exponent(currency)).longValueExact();
        } catch (ArithmeticException e) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Số tiền không hợp lệ hoặc quá lớn.");
        }
    }

    public static BigDecimal fromMinor(long minor, String currency) {
        return BigDecimal.valueOf(minor, exponent(currency));
    }
}
