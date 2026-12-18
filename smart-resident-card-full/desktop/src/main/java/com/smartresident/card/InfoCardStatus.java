package com.smartresident.card;

/** Kết quả INFO_STATUS: thẻ có thông tin cư dân (đã mã hóa) chưa, độ dài gốc (byte) và dung lượng tối đa. */
public record InfoCardStatus(boolean present, int length, int capacity) { }
