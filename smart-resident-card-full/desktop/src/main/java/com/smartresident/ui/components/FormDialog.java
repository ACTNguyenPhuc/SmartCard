package com.smartresident.ui.components;

import com.smartresident.error.AppException;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;

import javax.swing.*;
import java.awt.*;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

/**
 * Dialog nền tảng theo Figma: header (tiêu đề 16 đậm + phụ đề 11 xám + nút đóng), thân, footer (Hủy / OK).
 * Cách dùng: tạo lớp con override {@link #createBody()} (gọi LƯỜI khi showDialog, nên field của lớp con đã khởi tạo),
 * {@link #validateForm()} (trả thông báo lỗi hoặc null) và {@link #onOk()} (true = đóng, false = giữ mở).
 * Việc chậm: {@link #runAsync(Callable, Consumer)} (khóa nút, lỗi hiện banner trong dialog, thành công thì đóng).
 */
public class FormDialog extends JDialog {
    private final String title, subtitle;
    private JComponent body;
    private JButton okBtn, cancelBtn;
    private final JPanel extraButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
    private final JPanel messageHolder = new JPanel(new BorderLayout());
    private String okText = "Lưu", cancelText = "Hủy";
    private boolean okDanger, built, confirmed, showCancel = true;
    private int bodyWidth = 480;
    private Banner messageBanner;

    public FormDialog(Component parent, String title, String subtitle) {
        super(ownerOf(parent), title, ModalityType.APPLICATION_MODAL);
        this.title = title;
        this.subtitle = subtitle;
        setUndecorated(true);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
    }

    private static Window ownerOf(Component c) {
        if (c == null) return null;
        return c instanceof Window ? (Window) c : SwingUtilities.getWindowAncestor(c);
    }

    // ---- cấu hình ----
    public FormDialog setOkText(String t) { this.okText = t; if (okBtn != null) okBtn.setText(t); return this; }
    public FormDialog setCancelText(String t) { this.cancelText = t; if (cancelBtn != null) cancelBtn.setText(t); return this; }
    public FormDialog setOkDanger(boolean danger) { this.okDanger = danger; return this; }
    public FormDialog setBodyWidth(int w) { this.bodyWidth = w; return this; }
    /** Ẩn nút Hủy (dialog thông báo). */
    public FormDialog setShowCancel(boolean b) { this.showCancel = b; return this; }
    /** Nội dung thân nếu không override createBody(). */
    public FormDialog setBody(JComponent c) { this.body = c; return this; }
    public void addFooterButton(JButton b) { extraButtons.add(b); }

    // ---- hook ----
    protected JComponent createBody() { return body != null ? body : new JPanel(); }
    /** @return thông báo lỗi (hiện trong dialog, dialog không đóng) hoặc null nếu hợp lệ. */
    protected String validateForm() { return null; }
    /** Gọi sau khi validate đạt. @return true để đóng dialog với kết quả "OK". */
    protected boolean onOk() { return true; }
    protected void onCancel() {}
    /** Gọi khi dialog đóng (OK hoặc Hủy) — chỗ xóa dữ liệu nhạy cảm (PIN). */
    protected void onClosed() {}

    public boolean isConfirmed() { return confirmed; }

    public void showMessage(Theme.Tone tone, String text) {
        messageHolder.removeAll();
        messageBanner = new Banner(tone, text, bodyWidth - 40);
        messageHolder.add(messageBanner, BorderLayout.CENTER);
        messageHolder.setVisible(true);
        revalidate();
        pack();
    }
    public void showError(String text) { showMessage(Theme.Tone.DANGER, text); }
    public void clearMessage() {
        messageHolder.removeAll();
        messageHolder.setVisible(false);
        if (built) { revalidate(); pack(); }
    }

    public void setOkEnabled(boolean b) { if (okBtn != null) okBtn.setEnabled(b); }

    /** Khóa nút, chạy ngoài EDT; thành công -> onDone rồi đóng (OK); lỗi -> banner lỗi trong dialog. */
    public <T> void runAsync(Callable<T> work, Consumer<T> onDone) {
        clearMessage();
        okBtn.setEnabled(false);
        cancelBtn.setEnabled(false);
        Async.run(work, r -> {
            if (onDone != null) onDone.accept(r);
            confirmed = true;
            closeDialog();
        }, (AppException e) -> {
            okBtn.setEnabled(true);
            cancelBtn.setEnabled(true);
            showError(e.userMessage());
            afterAsyncError(e);
        });
    }

    protected void afterAsyncError(AppException e) {}

    // ---- dựng & hiển thị ----
    /** Dựng nội dung (không hiển thị) — dùng cho snapshot/test. */
    public JDialog prepare() {
        build();
        pack();
        return this;
    }

    /** Hiển thị modal. @return true nếu người dùng bấm OK (và onOk() chấp nhận). */
    public boolean showDialog() {
        build();
        pack();
        setLocationRelativeTo(getOwner());
        setVisible(true);   // chặn tới khi đóng
        return confirmed;
    }

    private void build() {
        if (built) return;
        built = true;
        JPanel root = new JPanel(new BorderLayout()) {
            // Chiều rộng tối thiểu = bodyWidth, chiều cao luôn tính lại (banner/lỗi hiện sau không bị cắt).
            @Override public Dimension getPreferredSize() {
                Dimension d = super.getPreferredSize();
                return new Dimension(Math.max(bodyWidth, d.width), d.height);
            }
        };
        root.setBackground(Theme.SURFACE);
        root.setBorder(BorderFactory.createLineBorder(Theme.BORDER));

        // header
        JPanel header = new JPanel(new BorderLayout());
        header.setBackground(Theme.SURFACE);
        header.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.BORDER),
                BorderFactory.createEmptyBorder(16, 20, 12, 12)));
        JPanel titles = new JPanel();
        titles.setOpaque(false);
        titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));
        JLabel t = Theme.label(title, Theme.font(17, Font.BOLD), Theme.TEXT);
        titles.add(t);
        if (subtitle != null && !subtitle.isEmpty()) {
            titles.add(Box.createVerticalStrut(2));
            titles.add(Theme.label(subtitle, Theme.FONT_SMALL, Theme.TEXT_SECONDARY));
        }
        header.add(titles, BorderLayout.CENTER);
        JButton close = Buttons.icon("xmark", "Đóng");
        close.addActionListener(e -> cancel());
        JPanel closeWrap = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        closeWrap.setOpaque(false);
        closeWrap.add(close);
        header.add(closeWrap, BorderLayout.EAST);
        MouseAdapter drag = new MouseAdapter() {
            Point start;
            @Override public void mousePressed(MouseEvent e) { start = e.getPoint(); }
            @Override public void mouseDragged(MouseEvent e) {
                Point p = getLocation();
                setLocation(p.x + e.getX() - start.x, p.y + e.getY() - start.y);
            }
        };
        header.addMouseListener(drag);
        header.addMouseMotionListener(drag);
        root.add(header, BorderLayout.NORTH);

        // body
        JComponent b = createBody();
        JPanel center = new JPanel(new BorderLayout(0, 12));
        center.setBackground(Theme.SURFACE);
        center.setBorder(BorderFactory.createEmptyBorder(16, 20, 16, 20));
        center.add(b, BorderLayout.CENTER);
        messageHolder.setOpaque(false);
        messageHolder.setVisible(false);
        center.add(messageHolder, BorderLayout.SOUTH);
        root.add(center, BorderLayout.CENTER);

        // footer
        okBtn = okDanger ? Buttons.danger(okText) : Buttons.primary(okText);
        cancelBtn = Buttons.secondary(cancelText);
        okBtn.addActionListener(e -> submit());
        cancelBtn.addActionListener(e -> cancel());
        JPanel footer = new JPanel(new BorderLayout());
        footer.setBackground(Theme.BG);
        footer.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.BORDER),
                BorderFactory.createEmptyBorder(12, 20, 12, 20)));
        extraButtons.setOpaque(false);
        footer.add(extraButtons, BorderLayout.WEST);
        JPanel btns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        btns.setOpaque(false);
        if (showCancel) btns.add(cancelBtn);
        btns.add(okBtn);
        footer.add(btns, BorderLayout.EAST);
        root.add(footer, BorderLayout.SOUTH);

        setContentPane(root);
        getRootPane().setDefaultButton(okBtn);
        getRootPane().registerKeyboardAction(e -> cancel(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW);
    }

    private void submit() {
        clearMessage();
        String err = validateForm();
        if (err != null) { showError(err); return; }
        if (onOk()) { confirmed = true; closeDialog(); }
    }

    private void cancel() {
        confirmed = false;
        onCancel();
        closeDialog();
    }

    private void closeDialog() {
        try { onClosed(); } finally { dispose(); }
    }

    /** Hàng "nhãn: giá trị" tiện dụng cho thân dialog. */
    public static JComponent infoRow(String label, String value) {
        JPanel p = new JPanel(new BorderLayout(12, 0));
        p.setOpaque(false);
        JLabel l = Theme.label(label, Theme.FONT_BODY, Theme.TEXT_SECONDARY);
        JLabel v = Theme.label(value, Theme.FONT_LABEL, Theme.TEXT);
        p.add(l, BorderLayout.WEST);
        p.add(v, BorderLayout.EAST);
        return p;
    }
}
