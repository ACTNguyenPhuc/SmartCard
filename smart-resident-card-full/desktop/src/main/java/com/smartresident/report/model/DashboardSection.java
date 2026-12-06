package com.smartresident.report.model;

import com.smartresident.security.Permission;

/** Các khối dashboard và quyền cần có để xem (ngoài DASHBOARD_VIEW). Khối không đủ quyền: giá trị trả về là null. */
public enum DashboardSection {
    RESIDENTS(Permission.RESIDENT_LOOKUP),
    CARDS(Permission.CARD_VIEW),
    BOOKINGS(Permission.FACILITY_VIEW),
    TRANSACTIONS(Permission.WALLET_VIEW),
    PARCELS(Permission.PARCEL_VIEW),
    UPCOMING_BOOKINGS(Permission.FACILITY_VIEW),
    RECENT_TRANSACTIONS(Permission.WALLET_VIEW);

    private final Permission required;
    DashboardSection(Permission required) { this.required = required; }
    public Permission required() { return required; }
}
