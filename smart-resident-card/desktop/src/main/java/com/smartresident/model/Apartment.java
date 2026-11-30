package com.smartresident.model;

public record Apartment(int id, String building, int floor, String unitNo, Double areaM2) {
    /** Nhãn hiển thị, cũng là nhãn dùng khi ghi lên thẻ, ví dụ "A-0101". */
    public String label() {
        return building + "-" + unitNo;
    }

    @Override
    public String toString() {
        return label();
    }
}
