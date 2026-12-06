package com.smartresident.servicereq.model;

import java.util.Map;

/** Gợi ý loại yêu cầu (cột category là text tự do, mã IN HOA). */
public final class RequestCategory {
    private RequestCategory() {}

    public static final String REPAIR = "REPAIR";
    public static final String CLEANING = "CLEANING";
    public static final String SUPPORT = "SUPPORT";
    public static final String SECURITY = "SECURITY";
    public static final String OTHER = "OTHER";

    private static final Map<String, String> LABELS = Map.of(
            REPAIR, "Sửa chữa", CLEANING, "Vệ sinh", SUPPORT, "Hỗ trợ", SECURITY, "An ninh", OTHER, "Khác");

    /** Nhãn tiếng Việt; mã lạ trả nguyên mã. */
    public static String label(String code) { return code == null ? "" : LABELS.getOrDefault(code, code); }

    public static java.util.List<String> suggestions() { return java.util.List.of(REPAIR, CLEANING, SUPPORT, SECURITY, OTHER); }
}
