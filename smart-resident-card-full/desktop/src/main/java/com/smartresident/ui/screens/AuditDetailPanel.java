package com.smartresident.ui.screens;

import com.smartresident.admin.AuditEntry;
import com.smartresident.ui.components.Panels;
import com.smartresident.ui.components.StatusBadge;
import com.smartresident.ui.theme.Icons;
import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;
import java.util.Arrays;
import java.util.HashSet;

/** Panel "Chi tiết bản ghi" (UI-14): trường chính + JSON details định dạng đẹp, monospace, chỉ đọc. */
final class AuditDetailPanel extends JPanel {
    private final CardLayout cards = new CardLayout();
    private final JPanel root = Panels.card(cards, Theme.SP_L);
    private final JPanel body = new JPanel();
    private final JTextArea json = new JTextArea();
    private AuditEntry current;

    AuditDetailPanel() {
        super(new BorderLayout());
        setOpaque(false);
        setPreferredSize(new Dimension(340, 10));

        JPanel empty = new JPanel(new GridBagLayout());
        empty.setOpaque(false);
        JPanel col = new JPanel();
        col.setOpaque(false);
        col.setLayout(new BoxLayout(col, BoxLayout.Y_AXIS));
        JLabel ic = new JLabel(Icons.get("scroll", 32, Theme.TEXT_DISABLED));
        ic.setAlignmentX(Component.CENTER_ALIGNMENT);
        JLabel t = Theme.label("Chọn một bản ghi để xem chi tiết", Theme.FONT_LABEL, Theme.TEXT_SECONDARY);
        t.setAlignmentX(Component.CENTER_ALIGNMENT);
        col.add(ic);
        col.add(Box.createVerticalStrut(12));
        col.add(t);
        empty.add(col);
        empty.setPreferredSize(new Dimension(10, 220));

        body.setOpaque(false);
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
        json.setEditable(false);
        json.setFont(mono());
        json.setForeground(Theme.TEXT);
        json.setBackground(Theme.BG);
        json.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));
        json.setLineWrap(false);

        root.add(empty, "empty");
        root.add(body, "detail");
        cards.show(root, "empty");
        add(root, BorderLayout.NORTH);
    }

    AuditEntry current() { return current; }

    void clear() {
        current = null;
        cards.show(root, "empty");
        root.revalidate();
        root.repaint();
    }

    void show(AuditEntry e) {
        current = e;
        body.removeAll();
        body.add(left(Theme.label("Chi tiết bản ghi", Theme.FONT_SECTION, Theme.TEXT)));
        body.add(Box.createVerticalStrut(12));
        JPanel grid = new JPanel(new GridBagLayout());
        grid.setOpaque(false);
        grid.setAlignmentX(Component.LEFT_ALIGNMENT);
        GridBagConstraints gc = new GridBagConstraints();
        gc.fill = GridBagConstraints.HORIZONTAL;
        gc.anchor = GridBagConstraints.NORTHWEST;
        gc.weightx = 1;
        gc.insets = new Insets(0, 0, 8, 8);
        row(grid, gc, 0, kv("Action", bold(e.action())), kv("Kết quả", e.outcome() == null ? value(null) : StatusBadge.of(e.outcome())));
        row(grid, gc, 1, kv("Actor", value(e.actorUsername())), kv("Thời gian", value(AuditFormat.time(e.eventTime()))));
        String ent = (e.entityType() == null ? "—" : e.entityType()) + (e.entityId() == null ? "" : " • " + e.entityId());
        row(grid, gc, 2, kv("Entity", value(ent)), null);
        row(grid, gc, 3, kv("correlation_id", monoLabel(e.correlationId())), kv("Máy trạm", value(e.workstation())));
        body.add(grid);
        body.add(Box.createVerticalStrut(4));
        body.add(left(Theme.label("Chi tiết (JSON)", Theme.FONT_SMALL, Theme.TEXT_SECONDARY)));
        body.add(Box.createVerticalStrut(4));
        json.setText(AuditFormat.pretty(e.detailsJson()));
        json.setCaretPosition(0);
        JScrollPane sp = new JScrollPane(json);
        sp.setBorder(BorderFactory.createLineBorder(Theme.BORDER));
        sp.setAlignmentX(Component.LEFT_ALIGNMENT);
        int lines = Math.max(4, Math.min(12, json.getText().split("\n", -1).length));
        sp.setPreferredSize(new Dimension(100, lines * json.getFontMetrics(json.getFont()).getHeight() + 22));
        sp.setMaximumSize(new Dimension(Integer.MAX_VALUE, sp.getPreferredSize().height));
        body.add(sp);
        body.add(Box.createVerticalStrut(12));
        JLabel note = Theme.label("Không ghi PIN, private key, mật khẩu hoặc challenge secret.", Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
        body.add(left(note));
        cards.show(root, "detail");
        root.revalidate();
        root.repaint();
    }

    // ------------------------------------------------------------------------------------------ nội bộ

    static Font mono() {
        for (String f : new String[]{"Cascadia Mono", "Consolas"}) {
            if (new HashSet<>(Arrays.asList(GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames())).contains(f)) {
                return new Font(f, Font.PLAIN, 12);
            }
        }
        return new Font(Font.MONOSPACED, Font.PLAIN, 12);
    }

    private static JComponent monoLabel(String t) {
        JLabel l = new JLabel(t == null || t.isBlank() ? "—" : t);
        l.setFont(mono().deriveFont(12f));
        l.setForeground(Theme.TEXT);
        return l;
    }

    private static JComponent bold(String t) {
        return Theme.label(t == null || t.isBlank() ? "—" : t, Theme.FONT_LABEL_BOLD, Theme.TEXT);
    }

    private static JComponent kv(String label, JComponent value) {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        JLabel l = Theme.label(label, Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        l.setBorder(BorderFactory.createEmptyBorder(0, 0, 2, 0));
        value.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(l);
        p.add(value);
        return p;
    }

    private static JComponent value(String text) {
        return Theme.label(text == null || text.isBlank() ? "—" : text, Theme.FONT_LABEL, Theme.TEXT);
    }

    private static void row(JPanel grid, GridBagConstraints gc, int y, JComponent a, JComponent b) {
        gc.gridy = y;
        gc.gridx = 0;
        gc.gridwidth = b == null ? 2 : 1;
        grid.add(a, gc);
        if (b != null) {
            gc.gridx = 1;
            gc.gridwidth = 1;
            grid.add(b, gc);
        }
    }

    private static JComponent left(JComponent c) {
        c.setAlignmentX(Component.LEFT_ALIGNMENT);
        return c;
    }
}
