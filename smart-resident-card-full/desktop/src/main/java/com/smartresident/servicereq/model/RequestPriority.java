package com.smartresident.servicereq.model;

/** Mức ưu tiên (service_request.priority). */
public enum RequestPriority {
    LOW("Thấp"), NORMAL("Trung bình"), HIGH("Cao"), URGENT("Khẩn cấp");

    private final String label;
    RequestPriority(String label) { this.label = label; }
    public String label() { return label; }

    public static RequestPriority parse(String s) {
        if (s == null) throw new IllegalArgumentException("priority null");
        return valueOf(s.trim().toUpperCase());
    }
}
