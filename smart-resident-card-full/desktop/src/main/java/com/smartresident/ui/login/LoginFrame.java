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

/** UI-01 Đăng nhập: bố cục chia đôi — panel thương hiệu gradient bên trái, form bên phải. */
public class LoginFrame extends JFrame {
    private final LoginHandler handler;
    private final Consumer<Session> onSuccess;
    private final JTextField username = new JTextField();
    private final JPasswordField password = new JPasswordField();
    private final JButton loginBtn = Buttons.primary("Đăng nhập", "right-to-bracket");
    private final ReaderChip dbChip = new ReaderChip();
    private final Banner error = new Banner(Theme.Tone.DANGER, " ", 340);
    private ScheduledExecutorService poller;

    public LoginFrame(LoginHandler handler, Consumer<Session> onSuccess) {
        super("Smart Resident Card - Đăng nhập");
        this.handler = handler;
        this.onSuccess = onSuccess;
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        getContentPane().setBackground(Theme.BG);
        setLayout(new GridBagLayout());
        GridBagConstraints gc = new GridBagConstraints();
        gc.fill = GridBagConstraints.BOTH; gc.weighty = 1; gc.gridy = 0;
        gc.gridx = 0; gc.weightx = 0.46;
        add(buildBrandPanel(), gc);
        gc.gridx = 1; gc.weightx = 0.54;
        add(buildFormPanel(), gc);
        setMinimumSize(new Dimension(900, 640));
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

    // ------------------------------------------------------------------ panel thương hiệu (trái)

    private JComponent buildBrandPanel() {
        JPanel p = new JPanel() {
            @Override public Dimension getPreferredSize() { return new Dimension(560, 600); }
            @Override public Dimension getMinimumSize() { return new Dimension(380, 600); }
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
                int w = getWidth(), h = getHeight();
                g2.setPaint(new LinearGradientPaint(0, 0, w, h, new float[]{0f, 0.55f, 1f},
                        new Color[]{Theme.hex("#1E3A8A"), Theme.hex("#2563EB"), Theme.hex("#4F46E5")}));
                g2.fillRect(0, 0, w, h);
                // vòng tròn trang trí
                g2.setColor(new Color(255, 255, 255, 18));
                g2.fill(new java.awt.geom.Ellipse2D.Float(w * 0.55f, -h * 0.18f, w * 0.75f, w * 0.75f));
                g2.setColor(new Color(255, 255, 255, 14));
                g2.fill(new java.awt.geom.Ellipse2D.Float(-w * 0.30f, h * 0.62f, w * 0.70f, w * 0.70f));
                g2.setColor(new Color(255, 255, 255, 30));
                g2.setStroke(new BasicStroke(1.5f));
                g2.draw(new java.awt.geom.Ellipse2D.Float(w * 0.62f, h * 0.10f, w * 0.55f, w * 0.55f));
                paintCard(g2, w, h);
                g2.dispose();
            }
        };
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setBorder(BorderFactory.createEmptyBorder(40, 56, 32, 48));

        // logo + tên
        JPanel brand = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        brand.setOpaque(false);
        brand.setAlignmentX(Component.LEFT_ALIGNMENT);
        JComponent logo = new JComponent() {
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(new Color(255, 255, 255, 40));
                g2.fill(new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), 12, 12));
                g2.setColor(new Color(255, 255, 255, 90));
                g2.draw(new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1, getHeight() - 1, 12, 12));
                Icons.get("id-card", 20, Color.WHITE).paintIcon(this, g2, (getWidth() - 20) / 2, (getHeight() - 20) / 2);
                g2.dispose();
            }
        };
        logo.setPreferredSize(new Dimension(44, 44));
        brand.add(logo);
        JLabel bn = Theme.label("Smart Resident Card", Theme.font(16, Font.BOLD), Color.WHITE);
        bn.setBorder(BorderFactory.createEmptyBorder(0, 12, 0, 0));
        brand.add(bn);
        brand.setMaximumSize(new Dimension(Integer.MAX_VALUE, 44));
        p.add(brand);

        p.add(Box.createVerticalStrut(64));
        JLabel kicker = Theme.label("HỆ THỐNG QUẢN LÝ CƯ DÂN", Theme.font(12, Font.BOLD), new Color(255, 255, 255, 170));
        p.add(left(kicker));
        p.add(Box.createVerticalStrut(10));
        p.add(left(Theme.label("<html>Một tấm thẻ,<br>mọi tiện ích chung cư</html>", Theme.font(32, Font.BOLD), Color.WHITE)));
        p.add(Box.createVerticalStrut(14));
        p.add(left(Theme.label("<html>Ra vào, thanh toán, đặt tiện ích và nhận bưu phẩm<br>— xác thực bằng thẻ thông minh.</html>",
                Theme.font(14, Font.PLAIN), new Color(255, 255, 255, 205))));
        p.add(Box.createVerticalStrut(32));
        p.add(feature("shield-halved", "Xác thực thẻ an toàn", "Chữ ký RSA-2048, dữ liệu mã hóa AES, PIN/PUK lưu trong thẻ"));
        p.add(Box.createVerticalStrut(16));
        p.add(feature("wallet", "Ví cư dân", "Nạp tiền, thanh toán phí, sổ cái bất biến"));
        p.add(Box.createVerticalStrut(16));
        p.add(feature("building", "Căn hộ & tiện ích", "Cư dân, đặt chỗ, bưu phẩm, yêu cầu dịch vụ"));
        p.add(Box.createVerticalGlue());
        p.add(left(Theme.label("© 2026 Smart Resident Card · SRC-SRS-001", Theme.FONT_SMALL, new Color(255, 255, 255, 140))));
        return p;
    }

    private JComponent feature(String icon, String title, String desc) {
        JPanel row = new JPanel(new BorderLayout(14, 0));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        JComponent badge = new JComponent() {
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(new Color(255, 255, 255, 36));
                g2.fill(new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), 10, 10));
                Icons.get(icon, 16, Color.WHITE).paintIcon(this, g2, (getWidth() - 16) / 2, (getHeight() - 16) / 2);
                g2.dispose();
            }
        };
        badge.setPreferredSize(new Dimension(36, 36));
        JPanel wrap = new JPanel(new GridBagLayout());
        wrap.setOpaque(false);
        wrap.add(badge);
        row.add(wrap, BorderLayout.WEST);
        JPanel text = new JPanel();
        text.setOpaque(false);
        text.setLayout(new BoxLayout(text, BoxLayout.Y_AXIS));
        text.add(left(Theme.label(title, Theme.font(14, Font.BOLD), Color.WHITE)));
        text.add(Box.createVerticalStrut(2));
        text.add(left(Theme.label(desc, Theme.FONT_BODY, new Color(255, 255, 255, 190))));
        row.add(text, BorderLayout.CENTER);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40));
        return row;
    }

    /** Hình minh họa chiếc thẻ nghiêng ở góc dưới phải panel (trang trí). */
    private static void paintCard(Graphics2D g0, int w, int h) {
        Graphics2D g = (Graphics2D) g0.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        int cw = 250, ch = 158;
        g.translate(w - cw - 36, h - ch - 70);
        g.rotate(Math.toRadians(-14));
        // bóng
        g.setColor(new Color(0, 0, 0, 38));
        g.fill(new RoundRectangle2D.Float(8, 14, cw, ch, 20, 20));
        // thân thẻ
        g.setPaint(new GradientPaint(0, 0, new Color(255, 255, 255, 235), cw, ch, new Color(219, 234, 254, 225)));
        g.fill(new RoundRectangle2D.Float(0, 0, cw, ch, 20, 20));
        // chip
        g.setPaint(new GradientPaint(0, 0, Theme.hex("#FDE68A"), 0, 30, Theme.hex("#F59E0B")));
        g.fill(new RoundRectangle2D.Float(22, 40, 40, 30, 7, 7));
        g.setColor(new Color(146, 64, 14, 120));
        g.setStroke(new BasicStroke(1f));
        g.drawLine(22, 55, 62, 55); g.drawLine(42, 40, 42, 70);
        // sóng contactless
        g.setColor(Theme.alpha(Theme.PRIMARY, 150));
        g.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        for (int i = 0; i < 3; i++) g.draw(new java.awt.geom.Arc2D.Float(cw - 62 + i * 9, 36 - i * 5 + 10, 22 + i * 10, 22 + i * 10, -50, 100, java.awt.geom.Arc2D.OPEN));
        // dòng chữ giả
        g.setColor(Theme.alpha(Theme.hex("#1E3A8A"), 190));
        g.fill(new RoundRectangle2D.Float(22, 96, 120, 9, 9, 9));
        g.setColor(Theme.alpha(Theme.hex("#1E3A8A"), 90));
        g.fill(new RoundRectangle2D.Float(22, 114, 80, 7, 7, 7));
        g.fill(new RoundRectangle2D.Float(cw - 62, 118, 40, 7, 7, 7));
        g.dispose();
    }

    // ------------------------------------------------------------------ form (phải)

    private JComponent buildFormPanel() {
        JPanel side = new JPanel(new GridBagLayout());
        side.setBackground(Theme.SURFACE);

        JPanel form = new JPanel() {   // rộng cố định 360, cao theo nội dung (banner lỗi hiện ra thì form tự dài thêm)
            @Override public Dimension getPreferredSize() { return new Dimension(360, super.getPreferredSize().height); }
            @Override public Dimension getMaximumSize() { return getPreferredSize(); }
        };
        form.setOpaque(false);
        form.setLayout(new BoxLayout(form, BoxLayout.Y_AXIS));

        form.add(left(Theme.label("Chào mừng trở lại", Theme.font(26, Font.BOLD), Theme.TEXT)));
        form.add(Box.createVerticalStrut(8));
        form.add(left(Theme.label("Đăng nhập tài khoản quản trị để tiếp tục", Theme.FONT_LABEL, Theme.TEXT_SECONDARY)));
        form.add(Box.createVerticalStrut(32));

        username.putClientProperty("JTextField.placeholderText", "Nhập tên đăng nhập");
        username.putClientProperty("JTextField.leadingIcon", Icons.get("user", 14, Theme.TEXT_DISABLED));
        password.putClientProperty("JPasswordField.showRevealButton", true);
        password.putClientProperty("JTextField.placeholderText", "Nhập mật khẩu");
        password.putClientProperty("JTextField.leadingIcon", Icons.get("lock", 14, Theme.TEXT_DISABLED));
        form.add(field("Tên đăng nhập", username));
        form.add(Box.createVerticalStrut(18));
        form.add(field("Mật khẩu", password));
        form.add(Box.createVerticalStrut(14));
        error.setAlignmentX(Component.LEFT_ALIGNMENT);
        error.setVisible(false);
        error.setMaximumSize(new Dimension(Integer.MAX_VALUE, 80));
        form.add(error);
        form.add(Box.createVerticalStrut(18));
        loginBtn.setAlignmentX(Component.LEFT_ALIGNMENT);
        loginBtn.setMaximumSize(new Dimension(Integer.MAX_VALUE, 42));
        loginBtn.setPreferredSize(new Dimension(100, 42));
        loginBtn.setFont(Theme.font(14, Font.BOLD));
        loginBtn.addActionListener(e -> doLogin());
        form.add(loginBtn);
        form.add(Box.createVerticalStrut(28));

        JPanel sep = new JPanel();
        sep.setBackground(Theme.BORDER);
        sep.setPreferredSize(new Dimension(10, 1));
        sep.setMaximumSize(new Dimension(Integer.MAX_VALUE, 1));
        sep.setAlignmentX(Component.LEFT_ALIGNMENT);
        form.add(sep);
        form.add(Box.createVerticalStrut(14));

        JPanel bottom = new JPanel(new BorderLayout());
        bottom.setOpaque(false);
        bottom.setAlignmentX(Component.LEFT_ALIGNMENT);
        JButton cfg = Buttons.text("Cấu hình kết nối (Admin)", "gear");
        cfg.setFont(Theme.FONT_LABEL.deriveFont(Font.PLAIN, 13f));
        cfg.putClientProperty("FlatLaf.style", "margin:2,0,2,8;minimumHeight:24;hoverBackground:#00000000;pressedBackground:#00000000;borderColor:#00000000;hoverBorderColor:#00000000;pressedBorderColor:#00000000;focusWidth:0;foreground:" + Theme.hex(Theme.PRIMARY));
        cfg.addActionListener(e -> new DbConfigDialog(this).showDialog());
        bottom.add(cfg, BorderLayout.WEST);
        JPanel chipWrap = new JPanel(new GridBagLayout());
        chipWrap.setOpaque(false);
        chipWrap.add(dbChip);
        bottom.add(chipWrap, BorderLayout.EAST);
        bottom.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
        form.add(bottom);

        side.add(form);
        return side;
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
        f.setPreferredSize(new Dimension(100, 42));
        f.setMaximumSize(new Dimension(Integer.MAX_VALUE, 42));
        p.add(l);
        p.add(f);
        p.setMaximumSize(new Dimension(Integer.MAX_VALUE, 86));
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
            if (session != null && session.mustChangePassword()) {
                // Mật khẩu tạm (RESIDENT mới cấp / bị đặt lại): bắt buộc đổi trước khi vào ứng dụng, không bỏ qua được.
                ChangePasswordDialog dlg = new ChangePasswordDialog(null, () -> Async.runVoid(Backend::logout, null, e -> { }));
                if (!dlg.showAndWait()) {
                    if (!dlg.isLoggedOut()) Async.runVoid(Backend::logout, null, e -> { });
                    new LoginFrame(handler, onSuccess).setVisible(true);   // quay lại màn đăng nhập
                    return;
                }
            }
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
