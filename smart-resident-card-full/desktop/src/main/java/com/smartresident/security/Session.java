package com.smartresident.security;

import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

/**
 * Phiên làm việc trong bộ nhớ (FR-01/02). Một phiên tại một thời điểm.
 * AuthService.login() gọi {@link #start}; logout() gọi {@link #end}.
 */
public final class Session {
    private static volatile Session current;

    private final UUID userId;
    private final String username;
    private final String fullName;
    private final Role role;
    private final Set<Permission> permissions;
    private final LocalDateTime loginAt = LocalDateTime.now();
    private final String workstation;
    private volatile UUID sessionRecordId;   // user_session.session_id nếu có ghi vào DB

    private Session(UUID userId, String username, String fullName, Role role, String workstation) {
        this.userId = userId;
        this.username = username;
        this.fullName = fullName;
        this.role = role;
        this.workstation = workstation;
        Set<Permission> p = EnumSet.noneOf(Permission.class);
        for (Permission x : Permission.values()) if (x.grantedTo(role)) p.add(x);
        this.permissions = p;
    }

    public static Session start(UUID userId, String username, String fullName, Role role, String workstation) {
        Session s = new Session(userId, username, fullName, role, workstation);
        current = s;
        return s;
    }

    /** Hủy phiên: sau đó current() == null và mọi Guard.require đều từ chối. */
    public static void end() { current = null; }

    public static Session current() { return current; }
    public static boolean isActive() { return current != null; }

    public UUID userId() { return userId; }
    public String username() { return username; }
    public String fullName() { return fullName; }
    public Role role() { return role; }
    public LocalDateTime loginAt() { return loginAt; }
    public String workstation() { return workstation; }
    public UUID sessionRecordId() { return sessionRecordId; }
    public void sessionRecordId(UUID id) { this.sessionRecordId = id; }
    public boolean has(Permission p) { return permissions.contains(p); }
    public Set<Permission> permissions() { return EnumSet.copyOf(permissions); }
}
