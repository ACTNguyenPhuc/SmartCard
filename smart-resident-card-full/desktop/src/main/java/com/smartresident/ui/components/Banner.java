package com.smartresident.ui.components;

import com.smartresident.ui.theme.Icons;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Html;

import javax.swing.*;
import java.awt.*;
import java.awt.geom.RoundRectangle2D;

/** Hộp thông báo nội tuyến (info / cảnh báo / lỗi) như trong dialog Figma. */
public class Banner extends JPanel {
    private Theme.Tone tone;
    private final JLabel label = new JLabel();
    private int textWidth;

    public Banner(Theme.Tone tone, String text) { this(tone, text, 0); }

    /** @param textWidth chiều rộng văn bản để xuống dòng (px); 0 = một dòng/không wrap. */
    public Banner(Theme.Tone tone, String text, int textWidth) {
        super(new BorderLayout(8, 0));
        this.tone = tone;
        this.textWidth = textWidth;
        setOpaque(false);
        setBorder(BorderFactory.createEmptyBorder(8, 12, 8, 12));
        label.setFont(Theme.FONT_BODY);
        add(label, BorderLayout.CENTER);
        setText(text);
    }

    public void setText(String text) {
        label.setText(textWidth > 0 ? Html.wrap(text, textWidth) : text);
        label.setForeground(foreground());
    }

    public void setTone(Theme.Tone tone) { this.tone = tone; label.setForeground(foreground()); repaint(); }

    private Color foreground() {
        return tone == Theme.Tone.DANGER ? Theme.hex("#7F1D1D") : tone == Theme.Tone.WARNING ? Theme.hex("#78350F")
                : Theme.TEXT;
    }

    @Override protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        Color bg = tone == Theme.Tone.WARNING ? Theme.hex("#FEF3E6") : tone.bg();
        if (Theme.isDark()) bg = tone.bg();
        g2.setColor(bg);
        g2.fill(new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), Theme.ARC, Theme.ARC));
        g2.dispose();
        label.setForeground(Theme.isDark() ? Theme.TEXT : foreground());
    }
}
