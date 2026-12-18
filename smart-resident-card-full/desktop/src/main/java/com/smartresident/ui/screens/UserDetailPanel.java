package com.smartresident.ui.screens;

import com.smartresident.admin.AuditEntry;
import com.smartresident.admin.UserRecord;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.security.Session;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.Panels;
import com.smartresident.ui.components.StatusBadge;
import com.smartresident.ui.theme.Icons;
import com.smartresident.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;
import java.util.List;
import java.util.Map;

/** Panel chi tiết tài khoản bên phải bảng (UI-12): thông tin, nút thao tác theo quyền/trạng thái, lịch sử thay đổi. */
final class UserDetailPanel extends JPanel {

    interface Actions {
        void edit(UserRecord u);
        void changeRole(UserRecord u);
        void toggleStatus(UserRecord u);
        void unlock(UserRecord u);
        void resetPassword(UserRecord u);
    }

    private static final Map<String, String> ACTION_TEXT = Map.ofEntries(
            Map.entry("USER_CREATED", "Tạo tài khoản"),
            Map.entry("USER_UPDATED", "Cập nhật thông tin"),
            Map.entry("USER_ROLE_CHANGED", "Đổi vai trò"),
            Map.entry("USER_STATUS_CHANGED", "Đổi trạng thái"),
            Map.entry("USER_UNLOCKED", "Mở khóa tài khoản"),
            Map.entry("USER_PASSWORD_RESET", "Đặt lại mật khẩu"),
            Map.entry("LOGIN_SUCCESS", "Đăng nhập"),
            Map.entry("LOGIN_FAILED", "Đăng nhập sai"),
            Map.entry("LOGOUT", "Đăng xuất"));

    private final Actions actions;
    private final CardLayout cards = new CardLayout();
    private final JPanel root = Panels.card(cards, Theme.SP_L);
    private final JPanel body = new JPanel();
    private final JPanel history = new JPanel();
    private UserRecord current;

    UserDetailPanel(Actions actions) {
        super(new BorderLayout());
        this.actions = actions;
        setOpaque(false);
        setPreferredSize(new Dimension(340, 10));

        JPanel empty = new JPanel(new GridBagLayout());
        empty.setOpaque(false);
        JPanel col = new JPanel();
        col.setOpaque(false);
        col.setLayout(new BoxLayout(col, BoxLayout.Y_AXIS));
        JLabel ic = new JLabel(Icons.get("user-gear", 32, Theme.TEXT_DISABLED));
        ic.setAlignmentX(Component.CENTER_ALIGNMENT);
        JLabel t = Theme.label("Chọn một tài khoản để xem chi tiết", Theme.FONT_LABEL, Theme.TEXT_SECONDARY);
        t.setAlignmentX(Component.CENTER_ALIGNMENT);
        col.add(ic);
        col.add(Box.createVerticalStrut(12));
        col.add(t);
        empty.add(col);
        empty.setPreferredSize(new Dimension(10, 220));

        body.setOpaque(false);
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
        history.setOpaque(false);
        history.setLayout(new BoxLayout(history, BoxLayout.Y_AXIS));

        root.add(empty, "empty");
        root.add(body, "detail");
        cards.show(root, "empty");
        add(root, BorderLayout.NORTH);
    }

    UserRecord current() { return current; }

    void clear() {
        current = null;
        cards.show(root, "empty");
        root.revalidate();
        root.repaint();
    }

    /** Hiển thị tài khoản; lịch sử hiện "Đang tải…" cho tới khi gọi {@link #setHistory}. */
    void show(UserRecord u) {
        current = u;
        body.removeAll();
        body.add(left(Theme.label("Chi tiết " + u.username(), Theme.FONT_SECTION, Theme.TEXT)));
        body.add(Box.createVerticalStrut(12));

        JPanel grid = new JPanel(new GridBagLayout());
        grid.setOpaque(false);
        grid.setAlignmentX(Component.LEFT_ALIGNMENT);
        GridBagConstraints gc = new GridBagConstraints();
        gc.fill = GridBagConstraints.HORIZONTAL;
        gc.anchor = GridBagConstraints.NORTHWEST;
        gc.weightx = 1;
        gc.insets = new Insets(0, 0, 8, 8);
        row(grid, gc, 0, kv("Họ tên", value(u.fullName())), null);
        row(grid, gc, 1, kv("Vai trò", value(UserFormDialog.roleLabel(u.roleCode()))), kv("Trạng thái", StatusBadge.of(u.status())));
        row(grid, gc, 2, kv("Email", value(u.email())), null);
        row(grid, gc, 3, kv("Điện thoại", value(u.phone())), kv("Đăng nhập cuối", value(AuditFormat.shortTime(u.lastLoginAt()))));
        String failed = u.failedLoginCount() + (u.lockedAt() != null ? " • khóa " + AuditFormat.shortTime(u.lockedAt()) : "");
        row(grid, gc, 4, kv("Đăng nhập sai", value(failed)), kv("Tạo lúc", value(AuditFormat.shortTime(u.createdAt()))));
        body.add(grid);
        body.add(Box.createVerticalStrut(4));
        body.add(buttons(u));
        body.add(Box.createVerticalStrut(16));
        body.add(left(Theme.label("Lịch sử thay đổi", Theme.FONT_LABEL_BOLD, Theme.TEXT)));
        body.add(Box.createVerticalStrut(8));
        history.removeAll();
        history.add(note("Đang tải…", Theme.TEXT_SECONDARY));
        history.setAlignmentX(Component.LEFT_ALIGNMENT);
        body.add(history);
        cards.show(root, "detail");
        root.revalidate();
        root.repaint();
    }

    void setHistory(UserRecord forUser, List<AuditEntry> entries) {
        if (current == null || !current.userId().equals(forUser.userId())) return;   // đã chọn người khác
        history.removeAll();
        if (entries.isEmpty()) history.add(note("Chưa có thay đổi nào được ghi lại.", Theme.TEXT_SECONDARY));
        for (AuditEntry e : entries) history.add(historyItem(e));
        history.revalidate();
        history.repaint();
        root.revalidate();
    }

    void setHistoryError(UserRecord forUser, String message) {
        if (current == null || !current.userId().equals(forUser.userId())) return;
        history.removeAll();
        history.add(note(message, Theme.DANGER));
        history.revalidate();
        history.repaint();
    }

    // ------------------------------------------------------------------------------------------ nội bộ

    private JComponent buttons(UserRecord u) {
        boolean manage = Guard.can(Permission.USER_MANAGE);
        JPanel p = new JPanel(new GridLayout(0, 2, 8, 8));
        p.setOpaque(false);
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        if (!manage) {
            p.setLayout(new BorderLayout());
            p.add(Theme.label("Bạn chỉ có quyền xem.", Theme.FONT_BODY, Theme.TEXT_SECONDARY));
            return p;
        }
        Session s = Session.current();
        boolean self = s != null && s.userId().equals(u.userId());
        if ("LOCKED".equals(u.status())) p.add(btn(Buttons.primary("Mở khóa", "lock-open"), () -> actions.unlock(u)));
        p.add(btn(Buttons.secondary("Sửa", "pen"), () -> actions.edit(u)));
        boolean residentAccount = "RESIDENT".equals(u.roleCode());   // tài khoản cư dân: vai trò chỉ đọc, do hệ thống cấp cùng thẻ
        if (!residentAccount) p.add(btn(Buttons.secondary("Đổi vai trò", "user-shield"), () -> actions.changeRole(u)));
        if ("DISABLED".equals(u.status())) p.add(btn(Buttons.secondary("Kích hoạt", "user-check"), () -> actions.toggleStatus(u)));
        else if (!self) p.add(btn(Buttons.secondary("Vô hiệu hóa", "ban"), () -> actions.toggleStatus(u)));
        p.add(btn(Buttons.secondary("Đặt lại mật khẩu", "key"), () -> actions.resetPassword(u)));
        return p;
    }

    private static JButton btn(JButton b, Runnable r) {
        Object st = b.getClientProperty("FlatLaf.style");
        b.putClientProperty("FlatLaf.style", st + ";margin:6,8,6,8");   // gọn để vừa nửa chiều rộng panel
        b.addActionListener(e -> r.run());
        return b;
    }

    private JComponent historyItem(AuditEntry e) {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.setBorder(BorderFactory.createEmptyBorder(0, 0, 8, 0));
        String text = ACTION_TEXT.getOrDefault(e.action(), e.action());
        String head = AuditFormat.shortTime(e.eventTime()) + "  " + text;
        if (e.outcome() != null && !"SUCCESS".equals(e.outcome())) head += " (" + e.outcome() + ")";
        p.add(left(Theme.label(head, Theme.FONT_BODY, Theme.TEXT)));
        Map<String, String> f = AuditFormat.fields(e.detailsJson());
        String detail = f.containsKey("from") && f.containsKey("to") ? f.get("from") + " → " + f.get("to")
                : f.containsKey("role") ? "vai trò: " + f.get("role") : AuditFormat.summary(e.detailsJson(), 44);
        String by = e.actorUsername() == null ? "" : "bởi " + e.actorUsername();
        String sub = detail.isEmpty() ? by : by.isEmpty() ? detail : detail + " • " + by;
        if (!sub.isEmpty()) p.add(left(Theme.label(sub, Theme.FONT_SMALL, Theme.TEXT_SECONDARY)));
        return p;
    }

    private static JComponent note(String text, Color c) {
        return left(Theme.label(text, Theme.FONT_BODY, c));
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
