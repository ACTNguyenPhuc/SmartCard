package com.smartresident.ui.components;

import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Chip trạng thái bo tròn, chữ in hoa cỡ 11. {@link #of(String)} tự map mã trạng thái -> màu:
 * xanh (ACTIVE, CONFIRMED, APPROVED, DELIVERED, VERIFIED, RESOLVED, CLOSED, COMPLETED, SUCCESS...),
 * vàng (PENDING, NEW, PREPARING, RECEIVED, IN_PROGRESS, ASSIGNED, NEEDS_REVIEW...),
 * đỏ (BLOCKED, REVOKED, LOCKED, DECLINED, REJECTED, CANCELLED, FAILURE, DENIED, ERROR...), còn lại xám.
 */
public class StatusBadge extends JComponent {
    private static final Set<String> GREEN = Set.of("ACTIVE", "CONFIRMED", "APPROVED", "DELIVERED", "VERIFIED", "RESOLVED", "CLOSED",
            "COMPLETED", "SUCCESS", "APPLET_SELECTED", "PIN_VERIFIED", "CARD_AUTHENTICATED", "CHECKED_IN", "HANDED_OVER", "PAID",
            "ONLINE", "OK", "AVAILABLE", "MATCH");
    private static final Set<String> YELLOW = Set.of("PENDING", "NEW", "PREPARING", "RECEIVED", "IN_PROGRESS", "ASSIGNED",
            "NEEDS_REVIEW", "CARD_DETECTED", "NO_CARD", "WAITING", "UNVERIFIED");
    private static final Set<String> RED = Set.of("BLOCKED", "REVOKED", "LOCKED", "DECLINED", "REJECTED", "CANCELLED", "CANCELED",
            "FAILURE", "DENIED", "ERROR", "FAILED", "CARD_BLOCKED", "CARD_REVOKED", "NO_READER", "EXPIRED", "OFFLINE",
            "REPLAY_DETECTED", "PERSONALIZATION_FAILED", "MISMATCH");

    private final String text;
    private final Theme.Tone tone;

    public StatusBadge(String text, Theme.Tone tone) {
        this.text = text == null ? "" : text.toUpperCase(Locale.ROOT);
        this.tone = tone;
        setFont(Theme.font(11, Font.PLAIN));
        setOpaque(false);
    }

    /** Badge tự chọn màu theo mã trạng thái. */
    public static StatusBadge of(String status) { return new StatusBadge(status, toneOf(status)); }

    public static Theme.Tone toneOf(String status) {
        if (status == null) return Theme.Tone.NEUTRAL;
        String s = status.trim().toUpperCase(Locale.ROOT).replace(' ', '_');
        if (GREEN.contains(s)) return Theme.Tone.SUCCESS;
        if (YELLOW.contains(s)) return Theme.Tone.WARNING;
        if (RED.contains(s)) return Theme.Tone.DANGER;
        return Theme.Tone.NEUTRAL;
    }

    public String text() { return text; }

    @Override public Dimension getPreferredSize() {
        FontMetrics fm = getFontMetrics(getFont());
        return new Dimension(fm.stringWidth(text) + 20, 22);
    }

    @Override public Dimension getMinimumSize() { return getPreferredSize(); }
    @Override public Dimension getMaximumSize() { return getPreferredSize(); }

    @Override protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        int w = getWidth(), h = getHeight();
        g2.setColor(tone.bg());
        g2.fillRoundRect(0, 0, w, h, h, h);
        g2.setColor(tone.fg());
        g2.setFont(getFont());
        FontMetrics fm = g2.getFontMetrics();
        g2.drawString(text, (w - fm.stringWidth(text)) / 2, (h - fm.getHeight()) / 2 + fm.getAscent());
        g2.dispose();
    }
}
