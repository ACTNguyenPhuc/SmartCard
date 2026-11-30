package com.smartresident.model;

import java.time.LocalDate;

public record Resident(int id, String residentCode, String fullName, LocalDate dob, String gender,
                       String idNumber, String phone, String email, Integer apartmentId,
                       String apartmentLabel, String relation, String status, String cardStatus) {

    public static final String[] GENDERS = {"Nam", "Nữ", "Khác"};
    public static final String[] RELATIONS = {"Chủ hộ", "Thành viên", "Người thuê"};
    public static final String ACTIVE = "ACTIVE";
    public static final String MOVED_OUT = "MOVED_OUT";

    @Override
    public String toString() {
        return residentCode + " - " + fullName;
    }
}
