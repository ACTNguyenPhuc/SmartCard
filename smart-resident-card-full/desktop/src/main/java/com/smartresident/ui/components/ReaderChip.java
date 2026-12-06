package com.smartresident.ui.components;

import com.smartresident.card.CardState;
import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;

/**
 * Chip bo tròn: chấm màu + chữ (Topbar "Reader: ACS ACR122U", "DB: Online").
 * {@link #setCardState} tô màu theo CardState: xanh (APPLET_SELECTED/PIN_VERIFIED), vàng (NO_CARD/CARD_DETECTED),
 * đỏ (NO_READER, CARD_BLOCKED, CARD_REVOKED, ERROR).
 */
public class ReaderChip extends JComponent {
    private String text = "";
    private Theme.Tone tone = Theme.Tone.NEUTRAL;

    public ReaderChip() {
        setFont(Theme.FONT_SMALL.deriveFont(Font.PLAIN, 11f));
        setOpaque(false);
    }

    public ReaderChip(String text, Theme.Tone tone) { this(); setStatus(tone, text); }

    public static Theme.Tone toneOf(CardState s) {
        if (s == null) return Theme.Tone.NEUTRAL;
        switch (s) {
            case APPLET_SELECTED: case PIN_VERIFIED: return Theme.Tone.SUCCESS;
            case NO_CARD: case CARD_DETECTED: return Theme.Tone.WARNING;
            default: return Theme.Tone.DANGER;
        }
    }

    public void setStatus(Theme.Tone tone, String text) {
        this.tone = tone;
        this.text = text == null ? "" : text;
        revalidate();
        repaint();
    }

    /** "Reader: <tên>" (hoặc "Reader: —" nếu chưa chọn) + màu theo state. */
    public void setCardState(CardState state, String readerName) {
        String name = readerName == null || readerName.isBlank() ? "—" : readerName;
        setStatus(toneOf(state), "Reader: " + name);
        setToolTipText(state == null ? null : state.label() + " (" + state.name() + ")");
    }

    /** "DB: Online" / "DB: Offline". */
    public void setOnline(boolean online) {
        setStatus(online ? Theme.Tone.SUCCESS : Theme.Tone.DANGER, online ? "DB: Online" : "DB: Offline");
    }

    public String text() { return text; }
    public Theme.Tone tone() { return tone; }

    @Override public Dimension getPreferredSize() {
        FontMetrics fm = getFontMetrics(getFont());
        return new Dimension(fm.stringWidth(text) + 12 + 8 + 8 + 12, 26);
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
        g2.fillOval(12, (h - 8) / 2, 8, 8);
        g2.setColor(Theme.TEXT);
        g2.setFont(getFont());
        FontMetrics fm = g2.getFontMetrics();
        g2.drawString(text, 12 + 8 + 8, (h - fm.getHeight()) / 2 + fm.getAscent());
        g2.dispose();
    }
}
