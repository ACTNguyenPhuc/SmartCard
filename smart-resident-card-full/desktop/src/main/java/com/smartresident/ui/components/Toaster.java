package com.smartresident.ui.components;

import com.smartresident.ui.theme.Icons;
import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;

/**
 * Toast tự tắt ở góc dưới-phải cửa sổ (gắn vào JLayeredPane nên đi theo cửa sổ, không cướp focus).
 * <pre>Toaster.success(this, "Đã lưu cư dân");  Toaster.error(this, "..."); Toaster.info(...); Toaster.warn(...);</pre>
 * {@code owner} là component bất kỳ trong cửa sổ (null = cửa sổ đang active).
 */
public final class Toaster {
    private Toaster() {}

    public static final int DURATION_MS = 3500;
    private static final WeakHashMap<JRootPane, List<Toast>> ACTIVE = new WeakHashMap<>();

    public static void success(Component owner, String msg) { show(owner, Theme.Tone.SUCCESS, msg); }
    public static void error(Component owner, String msg) { show(owner, Theme.Tone.DANGER, msg); }
    public static void warn(Component owner, String msg) { show(owner, Theme.Tone.WARNING, msg); }
    public static void info(Component owner, String msg) { show(owner, Theme.Tone.INFO, msg); }

    public static void show(Component owner, Theme.Tone tone, String msg) {
        if (!SwingUtilities.isEventDispatchThread()) { SwingUtilities.invokeLater(() -> show(owner, tone, msg)); return; }
        JRootPane root = findRoot(owner);
        if (root == null) { System.err.println("[Toast] " + tone + ": " + msg); return; }
        Toast t = new Toast(tone, msg);
        JLayeredPane lp = root.getLayeredPane();
        lp.add(t, JLayeredPane.POPUP_LAYER);
        List<Toast> list = ACTIVE.computeIfAbsent(root, k -> new ArrayList<>());
        list.add(t);
        layout(root);
        if (Boolean.TRUE != root.getClientProperty("src.toast.listener")) {
            root.putClientProperty("src.toast.listener", Boolean.TRUE);
            lp.addComponentListener(new ComponentAdapter() {
                @Override public void componentResized(ComponentEvent e) { layout(root); }
            });
        }
        javax.swing.Timer timer = new javax.swing.Timer(DURATION_MS, e -> dismiss(root, t));
        timer.setRepeats(false);
        timer.start();
        t.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent e) { timer.stop(); dismiss(root, t); }
        });
    }

    private static JRootPane findRoot(Component owner) {
        Component c = owner;
        if (c == null) {
            for (Window w : Window.getWindows()) if (w.isActive() && w instanceof RootPaneContainer) c = w;
            if (c == null) for (Window w : Window.getWindows()) if (w.isShowing() && w instanceof RootPaneContainer) c = w;
        }
        if (c == null) return null;
        JRootPane r = SwingUtilities.getRootPane(c);
        if (r == null && c instanceof RootPaneContainer) r = ((RootPaneContainer) c).getRootPane();
        return r;
    }

    /** Đặt lại vị trí toast của cửa sổ chứa {@code anyInWindow} (dùng khi cửa sổ chưa hiển thị, vd snapshot). */
    public static void reposition(Component anyInWindow) {
        JRootPane r = SwingUtilities.getRootPane(anyInWindow);
        if (r != null) layout(r);
    }

    private static void dismiss(JRootPane root, Toast t) {
        List<Toast> list = ACTIVE.get(root);
        if (list != null) list.remove(t);
        Container p = t.getParent();
        if (p != null) { p.remove(t); { Rectangle r = t.getBounds(); p.repaint(r.x, r.y, r.width, r.height); } }
        layout(root);
    }

    private static void layout(JRootPane root) {
        List<Toast> list = ACTIVE.get(root);
        if (list == null) return;
        JLayeredPane lp = root.getLayeredPane();
        int y = lp.getHeight() - 24;
        for (int i = list.size() - 1; i >= 0; i--) {
            Toast t = list.get(i);
            Dimension d = t.getPreferredSize();
            y -= d.height;
            t.setBounds(lp.getWidth() - d.width - 24, y, d.width, d.height);
            // JLayeredPane không có layout manager nên không tự validate toast mới: nếu thiếu, icon/chữ ở trạng thái
            // chưa layout (khung trống) cho tới khi có lần validate khác.
            t.validate();
            y -= 8;
        }
        lp.repaint();
    }

    /** Nhóm test/snapshot: danh sách toast đang hiển thị. */
    static final class Toast extends JPanel {
        private final Theme.Tone tone;

        Toast(Theme.Tone tone, String msg) {
            super(new BorderLayout(10, 0));
            this.tone = tone;
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder(12, 14, 12, 16));
            String icon = tone == Theme.Tone.SUCCESS ? "circle-check" : tone == Theme.Tone.DANGER ? "circle-xmark"
                    : tone == Theme.Tone.WARNING ? "triangle-exclamation" : "circle-info";
            add(new JLabel(Icons.get(icon, 18, tone.fg())), BorderLayout.WEST);
            JLabel l = new JLabel("<html><body style='width:280px'>" + com.smartresident.ui.util.Html.esc(msg) + "</body></html>");
            l.setFont(Theme.FONT_LABEL);
            l.setForeground(Theme.TEXT);
            add(l, BorderLayout.CENTER);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            // bóng nhẹ
            for (int i = 3; i >= 1; i--) {
                g2.setColor(new Color(15, 23, 42, 10 * (4 - i)));
                g2.fillRoundRect(i - 1, i + 1, getWidth() - 2 * (i - 1) - 1, getHeight() - 2 * i, 10, 10);
            }
            g2.setColor(Theme.SURFACE);
            g2.fillRoundRect(2, 1, getWidth() - 4, getHeight() - 4, 8, 8);
            g2.setColor(tone.fg());
            g2.fillRoundRect(2, 1, 4, getHeight() - 4, 4, 4);
            g2.setColor(Theme.BORDER);
            g2.drawRoundRect(2, 1, getWidth() - 5, getHeight() - 5, 8, 8);
            g2.dispose();
        }
    }
}
