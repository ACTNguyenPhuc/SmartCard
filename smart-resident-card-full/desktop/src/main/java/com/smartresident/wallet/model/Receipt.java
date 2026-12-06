package com.smartresident.wallet.model;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/** Biên nhận giao dịch (in/hiển thị được bằng {@link #toText()}). */
public record Receipt(String txCode, LocalDateTime time, String type, String status, String walletCode,
                      String residentName, BigDecimal amount, String direction, BigDecimal balanceAfter,
                      String currency, String method, String note, String operator) {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss");

    public static String typeLabel(String type) {
        return switch (type == null ? "" : type) {
            case "TOPUP" -> "NẠP TIỀN";
            case "PAYMENT" -> "THANH TOÁN";
            case "REVERSAL" -> "ĐẢO GIAO DỊCH";
            default -> String.valueOf(type);
        };
    }

    public String toText() {
        String line = "-".repeat(40);
        StringBuilder sb = new StringBuilder();
        sb.append("SMART RESIDENT CARD - BIÊN NHẬN").append('\n').append(line).append('\n');
        row(sb, "Mã giao dịch", txCode);
        row(sb, "Thời gian", time == null ? "" : TIME.format(time));
        row(sb, "Loại", typeLabel(type));
        row(sb, "Trạng thái", status);
        row(sb, "Ví", walletCode + (residentName == null ? "" : " (" + residentName + ")"));
        row(sb, "Số tiền", Money.signed(amount, direction, currency));
        row(sb, "Số dư sau", Money.format(balanceAfter, currency));
        if (method != null && !method.isBlank()) row(sb, "Phương thức", method);
        if (note != null && !note.isBlank()) row(sb, "Nội dung", note);
        if (operator != null && !operator.isBlank()) row(sb, "Nhân viên", operator);
        sb.append(line).append('\n').append("Giao dịch mô phỏng nội khu, không phải thanh toán ngân hàng.").append('\n');
        return sb.toString();
    }

    private static void row(StringBuilder sb, String k, String v) {
        sb.append(String.format("%-13s: %s%n", k, v == null ? "" : v));
    }
}
