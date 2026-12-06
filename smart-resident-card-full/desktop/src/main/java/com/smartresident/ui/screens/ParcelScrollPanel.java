package com.smartresident.ui.screens;

import javax.swing.*;
import java.awt.*;

/** Panel đặt trong JScrollPane: bám chiều rộng khung nhìn (không cuộn ngang), chỉ cuộn dọc. Dùng chung cho Bưu phẩm / Yêu cầu dịch vụ. */
final class ParcelScrollPanel extends JPanel implements Scrollable {
    ParcelScrollPanel() {
        setOpaque(false);
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
    }

    /** Bọc panel vào JScrollPane không viền, trong suốt. */
    JScrollPane wrap() {
        JScrollPane sp = new JScrollPane(this);
        sp.setBorder(BorderFactory.createEmptyBorder());
        sp.setOpaque(false);
        sp.getViewport().setOpaque(false);
        sp.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        sp.getVerticalScrollBar().setUnitIncrement(16);
        return sp;
    }

    @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
    @Override public int getScrollableUnitIncrement(Rectangle r, int o, int d) { return 16; }
    @Override public int getScrollableBlockIncrement(Rectangle r, int o, int d) { return o == SwingConstants.VERTICAL ? Math.max(32, r.height - 32) : r.width; }
    @Override public boolean getScrollableTracksViewportWidth() { return true; }
    @Override public boolean getScrollableTracksViewportHeight() { return false; }
}
