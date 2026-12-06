package com.smartresident.report.model;

import com.smartresident.security.Permission;

import java.util.List;

/**
 * Danh mục báo cáo (FR-25). {@code domainPermission}: quyền nghiệp vụ cần có (ngoài REPORT_VIEW) để xem báo cáo này;
 * người có REPORT_ALL (Admin, Manager) xem tất cả. Theo ma trận quyền: Reception = bưu phẩm + yêu cầu dịch vụ;
 * Security = thẻ + tiện ích; Finance = ví/giao dịch/đối soát (FINANCE_REPORT); Facility = tiện ích + yêu cầu dịch vụ.
 * {@code rangeBased}: báo cáo theo khoảng ngày (from/to); false = ảnh chụp trạng thái hiện tại.
 * {@code groupByOptions}: giá trị {@link ReportFilter#groupBy()} được hỗ trợ (phần tử đầu là mặc định).
 */
public enum ReportType {
    RESIDENTS_CARDS("Cư dân và thẻ theo trạng thái", "Số thẻ theo trạng thái vòng đời và số cư dân theo trạng thái (ảnh chụp hiện tại).",
            Permission.CARD_VIEW, false, List.of("STATUS")),
    FACILITY_BOOKINGS("Booking tiện ích", "Số booking theo tiện ích hoặc theo ngày, kèm trạng thái và số người.",
            Permission.FACILITY_VIEW, true, List.of("FACILITY", "DAY")),
    FACILITY_USAGE("Sử dụng tiện ích", "Lượt check-in theo tiện ích hoặc theo ngày, walk-in, override và thời lượng trung bình.",
            Permission.FACILITY_VIEW, true, List.of("FACILITY", "DAY")),
    WALLET_TRANSACTIONS("Giao dịch ví", "Giao dịch ví theo loại/ngày/trạng thái, đối chiếu sổ cái bất biến và đối soát số dư.",
            Permission.FINANCE_REPORT, true, List.of("TYPE", "DAY", "STATUS")),
    WALLET_RECONCILIATION("Đối soát số dư ví", "Số dư từng ví so với tổng sổ cái (v_wallet_reconciliation); chênh lệch phải bằng 0.",
            Permission.FINANCE_REPORT, false, List.of("WALLET")),
    PARCELS("Bưu phẩm", "Bưu phẩm theo trạng thái/ngày/đơn vị giao và thời gian giữ.",
            Permission.PARCEL_VIEW, true, List.of("STATUS", "DAY", "COURIER")),
    SERVICE_REQUESTS("Yêu cầu dịch vụ", "Yêu cầu dịch vụ theo trạng thái/loại/ưu tiên/ngày và thời gian xử lý.",
            Permission.SERVICE_REQUEST_VIEW, true, List.of("STATUS", "CATEGORY", "PRIORITY", "DAY"));

    private final String title;
    private final String description;
    private final Permission domainPermission;
    private final boolean rangeBased;
    private final List<String> groupByOptions;

    ReportType(String title, String description, Permission domainPermission, boolean rangeBased, List<String> groupByOptions) {
        this.title = title;
        this.description = description;
        this.domainPermission = domainPermission;
        this.rangeBased = rangeBased;
        this.groupByOptions = groupByOptions;
    }

    public String title() { return title; }
    public String description() { return description; }
    public Permission domainPermission() { return domainPermission; }
    public boolean rangeBased() { return rangeBased; }
    public List<String> groupByOptions() { return groupByOptions; }
    public String defaultGroupBy() { return groupByOptions.get(0); }
}
