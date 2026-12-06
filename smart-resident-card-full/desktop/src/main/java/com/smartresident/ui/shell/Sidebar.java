package com.smartresident.ui.shell;

import com.smartresident.security.Role;
import com.smartresident.security.Session;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.theme.Icons;
import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;
import java.awt.geom.Ellipse2D;
import java.awt.geom.RoundRectangle2D;
import java.util.EnumMap;
import java.util.Map;
import java.util.function.Consumer;

/** Sidebar 220px: logo, mục menu theo quyền, khối user + nút Đăng xuất ở đáy. */
public class Sidebar extends JPanel {
    private final Map<NavItem, JButton> buttons = new EnumMap<>(NavItem.class);
    private final JPanel list = new JPanel();
    private final Consumer<NavItem> onSelect;
    private final Runnable onLogout;
    private NavItem selected;

    public Sidebar(Consumer<NavItem> onSelect, Runnable onLogout) {
        super(new BorderLayout());
        this.onSelect = onSelect;
        this.onLogout = onLogout;
        setBackground(Theme.SURFACE);
        setPreferredSize(new Dimension(Theme.SIDEBAR_WIDTH, 100));
        setBorder(BorderFactory.createMatteBorder(0, 0, 1, 1, Theme.BORDER));
        add(logo(), BorderLayout.NORTH);

        list.setOpaque(false);
        list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
        list.setBorder(BorderFactory.createEmptyBorder(2, 8, 8, 8));
        JScrollPane sp = new JScrollPane(list, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        sp.setBorder(BorderFactory.createEmptyBorder());
        sp.setOpaque(false);
        sp.getViewport().setOpaque(false);
        add(sp, BorderLayout.CENTER);
        add(userBlock(), BorderLayout.SOUTH);
        rebuild();
    }

    /** Dựng lại danh sách mục theo quyền của Session hiện tại. */
    public void rebuild() {
        list.removeAll();
        buttons.clear();
        Session s = Session.current();
        for (NavItem it : NavItem.values()) {
            if (!it.visibleFor(s)) continue;
            JButton b = new JButton(it.label());
            b.setHorizontalAlignment(SwingConstants.LEFT);
            b.setFocusable(true);
            b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            b.setAlignmentX(Component.LEFT_ALIGNMENT);
            b.setMaximumSize(new Dimension(Integer.MAX_VALUE, 38));
            b.setPreferredSize(new Dimension(100, 38));
            b.addActionListener(e -> { select(it); onSelect.accept(it); });
            buttons.put(it, b);
            list.add(b);
            list.add(Box.createVerticalStrut(3));
        }
        style();
        list.revalidate();
        list.repaint();
    }

    public NavItem selected() { return selected; }

    public boolean has(NavItem it) { return buttons.containsKey(it); }

    public void select(NavItem it) {
        this.selected = it;
        style();
    }

    private void style() {
        for (Map.Entry<NavItem, JButton> e : buttons.entrySet()) {
            boolean sel = e.getKey() == selected;
            JButton b = e.getValue();
            Color fg = sel ? Theme.PRIMARY : Theme.TEXT;
            b.setIcon(Icons.get(e.getKey().icon(), 16, sel ? Theme.PRIMARY : Theme.TEXT_SECONDARY));
            b.putClientProperty("FlatLaf.style",
                    "background:" + Theme.hex(sel ? Theme.SIDEBAR_ACTIVE_BG : Theme.SURFACE)
                            + ";foreground:" + Theme.hex(fg)
                            + ";hoverBackground:" + Theme.hex(sel ? Theme.SIDEBAR_ACTIVE_BG : Theme.HOVER_BG)
                            + ";pressedBackground:" + Theme.hex(sel ? Theme.SIDEBAR_ACTIVE_BG : Theme.BORDER)
                            + ";borderColor:" + Theme.hex(sel ? Theme.SIDEBAR_ACTIVE_BG : Theme.SURFACE)
                            + ";hoverBorderColor:" + Theme.hex(sel ? Theme.SIDEBAR_ACTIVE_BG : Theme.HOVER_BG)
                            + ";pressedBorderColor:" + Theme.hex(sel ? Theme.SIDEBAR_ACTIVE_BG : Theme.BORDER)
                            + ";focusWidth:0;arc:8;margin:0,12,0,4;iconTextGap:10");
            b.setFont(Theme.FONT_LABEL.deriveFont(Font.PLAIN, 13f));
            b.setToolTipText(null);
        }
    }

    private JComponent logo() {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        p.setOpaque(false);
        p.setBorder(BorderFactory.createEmptyBorder(14, 16, 10, 16));
        JComponent sq = new JComponent() {
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(Theme.PRIMARY);
                g2.fill(new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), 8, 8));
                Icons.get("id-card", 16, Color.WHITE).paintIcon(this, g2, (getWidth() - 16) / 2, (getHeight() - 16) / 2);
                g2.dispose();
            }
        };
        sq.setPreferredSize(new Dimension(28, 28));
        p.add(sq);
        p.add(Box.createHorizontalStrut(10));
        JLabel t = Theme.label("Smart Resident", Theme.font(16, Font.BOLD), Theme.TEXT);
        t.setBorder(BorderFactory.createEmptyBorder(3, 0, 0, 0));
        p.add(t);
        return p;
    }

    private JComponent userBlock() {
        JPanel p = new JPanel(new BorderLayout(10, 0));
        p.setOpaque(false);
        p.setBorder(BorderFactory.createEmptyBorder(8, 16, 12, 8));
        Session s = Session.current();
        String name = s == null ? "—" : s.fullName();
        Role role = s == null ? null : s.role();
        JComponent avatar = new JComponent() {
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g2.setColor(Theme.TEXT_SECONDARY);
                g2.fill(new Ellipse2D.Float(0, 0, getWidth(), getHeight()));
                String ini = initials(name);
                g2.setColor(Color.WHITE);
                g2.setFont(Theme.font(11, Font.BOLD));
                FontMetrics fm = g2.getFontMetrics();
                g2.drawString(ini, (getWidth() - fm.stringWidth(ini)) / 2, (getHeight() - fm.getHeight()) / 2 + fm.getAscent());
                g2.dispose();
            }
        };
        avatar.setPreferredSize(new Dimension(28, 28));
        JPanel av = new JPanel(new GridBagLayout());
        av.setOpaque(false);
        av.add(avatar);
        p.add(av, BorderLayout.WEST);
        JPanel txt = new JPanel();
        txt.setOpaque(false);
        txt.setLayout(new BoxLayout(txt, BoxLayout.Y_AXIS));
        txt.add(Theme.label(name, Theme.font(12, Font.BOLD), Theme.TEXT));
        txt.add(Theme.label(role == null ? "" : displayRole(role), Theme.FONT_SMALL, Theme.TEXT_SECONDARY));
        p.add(txt, BorderLayout.CENTER);
        JButton out = Buttons.icon("arrow-right-from-bracket", "Đăng xuất");
        out.addActionListener(e -> onLogout.run());
        p.add(out, BorderLayout.EAST);
        return p;
    }

    static String initials(String name) {
        if (name == null || name.isBlank() || name.equals("—")) return "?";
        String[] parts = name.trim().split("\\s+");
        String a = parts[parts.length - 1].substring(0, 1);
        String b = parts.length > 1 ? parts[0].substring(0, 1) : "";
        return (b + a).toUpperCase();
    }

    /** "ADMIN" -> "Admin". */
    public static String displayRole(Role r) {
        String n = r.name();
        return n.charAt(0) + n.substring(1).toLowerCase();
    }
}
