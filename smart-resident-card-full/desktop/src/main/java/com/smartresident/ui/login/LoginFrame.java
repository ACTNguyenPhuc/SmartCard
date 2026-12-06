package com.smartresident.ui.login;

import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Session;
import com.smartresident.ui.components.Banner;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.ReaderChip;
import com.smartresident.ui.theme.Icons;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;
import com.smartresident.ui.util.Backend;

import javax.swing.*;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.RoundRectangle2D;
import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** UI-01 Đăng nhập: thẻ trắng giữa màn nền #F8FAFC. */
public class LoginFrame extends JFrame {
    private final LoginHandler handler;
    private final Consumer<Session> onSuccess;
    private final JTextField username = new JTextField();
    private final JPasswordField password = new JPasswordField();
    private final JButton loginBtn = Buttons.primary("Đăng nhập");
    private final ReaderChip dbChip = new ReaderChip();
    private final Banner error = new Banner(Theme.Tone.DANGER, " ", 320);
    private ScheduledExecutorService poller;

    public LoginFrame(LoginHandler handler, Consumer<Session> onSuccess) {
        super("Smart Resident Card - Đăng nhập");
        this.handler = handler;
        this.onSuccess = onSuccess;
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        getContentPane().setBackground(Theme.BG);
        setLayout(new GridBagLayout());
        add(buildCard());
        setMinimumSize(new Dimension(520, 640));
        Rectangle usable = GraphicsEnvironment.isHeadless() ? new Rectangle(0, 0, 1366, 768)
                : GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        setSize(Math.min(1366, usable.width), Math.min(768, usable.height));
        setLocationRelativeTo(null);
        getRootPane().setDefaultButton(loginBtn);
        dbChip.setStatus(Theme.Tone.NEUTRAL, "DB: …");
        addWindowListener(new WindowAdapter() {
            @Override public void windowOpened(WindowEvent e) { username.requestFocusInWindow(); startPolling(); }
            @Override public void windowClosed(WindowEvent e) { stopPolling(); }
        });
    }

    /** Gọi khi hiển thị lần đầu / sau đăng xuất. */
    public void startPolling() {
        if (poller != null) return;
        poller = Executors.newSingleThreadScheduledExecutor(r -> { Thread t = new Thread(r, "ui-login-db-poll"); t.setDaemon(true); return t; });
        poller.scheduleWithFixedDelay(() -> {
            boolean ok = Backend.isDbOnline();
            SwingUtilities.invokeLater(() -> dbChip.setOnline(ok));
        }, 0, 5, TimeUnit.SECONDS);
    }

    private void stopPolling() { if (poller != null) { poller.shutdownNow(); poller = null; } }

    public ReaderChip dbChip() { return dbChip; }

    private JComponent buildCard() {
        JPanel card = new JPanel() {
            @Override public Dimension getPreferredSize() { return new Dimension(400, Math.max(428, super.getPreferredSize().height)); }
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
                g2.setColor(Theme.SURFACE);
                g2.fill(new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), 14, 14));
                g2.setColor(Theme.BORDER);
                g2.draw(new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1, getHeight() - 1, 14, 14));
                g2.dispose();
            }
        };
        card.setOpaque(false);
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.setBorder(BorderFactory.createEmptyBorder(32, 32, 32, 32));

        JComponent logo = new JComponent() {
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(Theme.PRIMARY);
                g2.fill(new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), 10, 10));
                Icons.get("id-card", 20, Color.WHITE).paintIcon(this, g2, (getWidth() - 20) / 2, (getHeight() - 20) / 2);
                g2.dispose();
            }
        };
        logo.setPreferredSize(new Dimension(40, 40));
        logo.setMaximumSize(new Dimension(40, 40));
        logo.setMinimumSize(new Dimension(40, 40));
        logo.setAlignmentX(Component.LEFT_ALIGNMENT);
        card.add(logo);
        card.add(Box.createVerticalStrut(20));
        card.add(left(Theme.label("Smart Resident Card", Theme.FONT_TITLE, Theme.TEXT)));
        card.add(Box.createVerticalStrut(14));
        card.add(left(Theme.label("Đăng nhập để tiếp tục", Theme.FONT_BODY, Theme.TEXT_SECONDARY)));
        card.add(Box.createVerticalStrut(20));

        username.putClientProperty("JTextField.placeholderText", "admin");
        password.putClientProperty("JPasswordField.showRevealButton", true);
        password.putClientProperty("JTextField.placeholderText", "Mật khẩu");
        card.add(field("Tên đăng nhập", username));
        card.add(Box.createVerticalStrut(16));
        card.add(field("Mật khẩu", password));
        card.add(Box.createVerticalStrut(12));
        error.setAlignmentX(Component.LEFT_ALIGNMENT);
        error.setVisible(false);
        error.setMaximumSize(new Dimension(Integer.MAX_VALUE, 80));
        card.add(error);
        card.add(Box.createVerticalStrut(16));
        loginBtn.setAlignmentX(Component.LEFT_ALIGNMENT);
        loginBtn.setMaximumSize(new Dimension(Integer.MAX_VALUE, Theme.CONTROL_HEIGHT));
        loginBtn.addActionListener(e -> doLogin());
        card.add(loginBtn);
        card.add(Box.createVerticalStrut(16));

        JPanel bottom = new JPanel(new BorderLayout());
        bottom.setOpaque(false);
        bottom.setAlignmentX(Component.LEFT_ALIGNMENT);
        JButton cfg = Buttons.text("Cấu hình kết nối (Admin)");
        cfg.setFont(Theme.FONT_LABEL.deriveFont(Font.PLAIN, 13f));
        cfg.putClientProperty("FlatLaf.style", "margin:2,0,2,8;minimumHeight:24;hoverBackground:#00000000;pressedBackground:#00000000;borderColor:#00000000;hoverBorderColor:#00000000;pressedBorderColor:#00000000;focusWidth:0;foreground:" + Theme.hex(Theme.PRIMARY));
        cfg.addActionListener(e -> new DbConfigDialog(this).showDialog());
        bottom.add(cfg, BorderLayout.WEST);
        JPanel chipWrap = new JPanel(new GridBagLayout());
        chipWrap.setOpaque(false);
        chipWrap.add(dbChip);
        bottom.add(chipWrap, BorderLayout.EAST);
        bottom.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
        card.add(bottom);
        return card;
    }

    private static JComponent left(JComponent c) { c.setAlignmentX(Component.LEFT_ALIGNMENT); return c; }

    private JComponent field(String label, JComponent f) {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel l = Theme.label(label, Theme.FONT_LABEL, Theme.TEXT);
        l.setBorder(BorderFactory.createEmptyBorder(0, 0, 6, 0));
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        f.setAlignmentX(Component.LEFT_ALIGNMENT);
        f.setPreferredSize(new Dimension(100, Theme.CONTROL_HEIGHT));
        f.setMaximumSize(new Dimension(Integer.MAX_VALUE, Theme.CONTROL_HEIGHT));
        p.add(l);
        p.add(f);
        p.setMaximumSize(new Dimension(Integer.MAX_VALUE, 80));
        return p;
    }

    private void showError(String msg) {
        error.setText(msg);
        error.setVisible(true);
        error.revalidate();
        getContentPane().revalidate();
    }

    private void doLogin() {
        String user = username.getText().trim();
        char[] pw = password.getPassword();
        password.setText("");   // xóa ô mật khẩu ngay sau submit
        if (user.isEmpty() || pw.length == 0) {
            Arrays.fill(pw, '\0');
            showError("Vui lòng nhập tên đăng nhập và mật khẩu.");
            return;
        }
        error.setVisible(false);
        Buttons.busy(loginBtn, true, "Đang đăng nhập…");
        username.setEnabled(false);
        password.setEnabled(false);
        Async.run(() -> {
            try { return handler.login(user, pw); } finally { Arrays.fill(pw, '\0'); }
        }, session -> {
            stopPolling();
            dispose();
            onSuccess.accept(session);
        }, (AppException e) -> {
            Buttons.busy(loginBtn, false, null);
            username.setEnabled(true);
            password.setEnabled(true);
            ErrorCode c = e.code();
            boolean safe = c == ErrorCode.AUTH_FAILED || c == ErrorCode.ACCOUNT_LOCKED || c == ErrorCode.ACCOUNT_DISABLED
                    || c == ErrorCode.DB_CONNECTION_ERROR;
            showError(safe ? e.getMessage() : e.userMessage());
            password.requestFocusInWindow();
        });
    }
}
