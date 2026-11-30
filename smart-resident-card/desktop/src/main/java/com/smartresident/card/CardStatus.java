package com.smartresident.card;

public record CardStatus(boolean initialized, boolean pinValidated, int pinTriesLeft, int pukTriesLeft,
                         boolean hasInfo) {
    @Override
    public String toString() {
        if (!initialized) {
            return "Thẻ trống (chưa khởi tạo)";
        }
        return "Đã khởi tạo | PIN: " + (pinValidated ? "đã xác thực" : "chưa xác thực")
                + " | PIN còn " + pinTriesLeft + " lần" + (pinTriesLeft == 0 ? " (BỊ KHÓA)" : "")
                + " | PUK còn " + pukTriesLeft + " lần"
                + " | Dữ liệu cư dân: " + (hasInfo ? "có" : "chưa có");
    }
}
