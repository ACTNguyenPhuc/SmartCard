package com.smartresident.ui.shell;

import com.smartresident.ui.components.Panels;
import com.smartresident.ui.theme.Icons;
import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;

/** Màn hình tạm khi lớp màn hình chưa tồn tại (hoặc lỗi khi khởi tạo). */
public class PlaceholderScreen extends ScreenPanel {
    private final String title;

    public PlaceholderScreen(String title, String note) {
        this.title = title;
        setLayout(new GridBagLayout());
        JPanel card = Panels.card(new GridBagLayout(), 32);
        JPanel col = new JPanel();
        col.setOpaque(false);
        col.setLayout(new BoxLayout(col, BoxLayout.Y_AXIS));
        JLabel icon = new JLabel(Icons.get("screwdriver-wrench", 40, Theme.TEXT_DISABLED));
        icon.setAlignmentX(Component.CENTER_ALIGNMENT);
        JLabel t = Theme.label("Màn hình đang được xây dựng", Theme.FONT_SECTION, Theme.TEXT);
        t.setAlignmentX(Component.CENTER_ALIGNMENT);
        JLabel n = Theme.label(note == null ? title : note, Theme.FONT_BODY, Theme.TEXT_SECONDARY);
        n.setAlignmentX(Component.CENTER_ALIGNMENT);
        col.add(icon);
        col.add(Box.createVerticalStrut(16));
        col.add(t);
        col.add(Box.createVerticalStrut(6));
        col.add(n);
        card.add(col);
        add(card);
    }

    @Override public String title() { return title; }
}
