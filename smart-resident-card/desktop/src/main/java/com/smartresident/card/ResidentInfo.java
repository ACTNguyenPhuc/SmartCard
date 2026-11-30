package com.smartresident.card;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

/**
 * Thông tin cư dân lưu trên thẻ. Định dạng văn bản UTF-8, các trường ngăn bởi '|':
 * v1|họ tên|ngày sinh(yyyy-MM-dd)|giới tính|CCCD|căn hộ|điện thoại
 */
public record ResidentInfo(String fullName, LocalDate dob, String gender, String idNumber,
                           String apartment, String phone) {

    private static final String VERSION = "v1";

    public String encode() {
        return String.join("|", VERSION, clean(fullName), dob == null ? "" : dob.toString(),
                clean(gender), clean(idNumber), clean(apartment), clean(phone));
    }

    public static ResidentInfo decode(String text) throws SmartCardException {
        String[] p = text.split("\\|", -1);
        if (p.length != 7 || !VERSION.equals(p[0])) {
            throw new SmartCardException("Dữ liệu trên thẻ không đúng định dạng.");
        }
        LocalDate dob = null;
        if (!p[2].isEmpty()) {
            try {
                dob = LocalDate.parse(p[2], DateTimeFormatter.ISO_LOCAL_DATE);
            } catch (Exception e) {
                throw new SmartCardException("Ngày sinh trên thẻ không hợp lệ: " + p[2]);
            }
        }
        return new ResidentInfo(p[1], dob, p[3], p[4], p[5], p[6]);
    }

    private static String clean(String s) {
        return s == null ? "" : s.replace('|', ' ').trim();
    }
}
