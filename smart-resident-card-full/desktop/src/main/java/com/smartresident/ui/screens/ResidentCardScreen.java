package com.smartresident.ui.screens;

import com.smartresident.card.CardInfo;
import com.smartresident.card.CardManager;
import com.smartresident.cardauth.CardAuthResult;
import com.smartresident.cards.service.ResidentCardService;
import com.smartresident.cards.service.ResidentCardView;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.ui.components.Banner;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.Dialogs;
import com.smartresident.ui.components.Panels;
import com.smartresident.ui.components.StatusBadge;
import com.smartresident.ui.components.Toaster;
import com.smartresident.ui.shell.ScreenPanel;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;
import com.smartresident.ui.util.Html;

import javax.swing.*;
import java.awt.*;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Arrays;

/**
 * "Thẻ của tôi" (CARD_SELF, tài khoản RESIDENT): cư dân tự xem thẻ của mình, xác thực thẻ bằng RSA và đổi PIN.
 *
 * <ul>
 *   <li>Tab <b>Xác thực thẻ</b>: reader + thẻ ảo; nút "Xác thực thẻ (RSA)" hỏi PIN (mở khóa riêng RSA trên thẻ) rồi thẻ ký challenge
 *       RSA-PSS để chứng minh thẻ thật; và mục Đổi PIN.</li>
 *   <li>Tab <b>Thông tin thẻ</b>: số thẻ, trạng thái, ngày cấp, khóa RSA (thuật toán + vân tay), số lần thử PIN/PUK, số vòng KDF,
 *       đã đổi PIN chưa, thẻ trong đầu đọc có khớp hồ sơ không; nút "Xem dữ liệu trên thẻ" (hỏi PIN).</li>
 *   <li><b>Lần đăng nhập đầu</b> (PIN mặc định chưa đổi): banner chặn + tự mở hộp thoại Đổi PIN; tab Thông tin thẻ và nút xem dữ liệu
 *       bị khóa cho tới khi đổi PIN (applet cũng chặn đọc dữ liệu / ký giao dịch ở mức thẻ).</li>
 * </ul>
 * Mọi lệnh thẻ/DB chạy trong {@link Async}; quyền thật nằm ở service ({@link Guard}).
 */
public class ResidentCardScreen extends ScreenPanel {
    private final ResidentCardService service = new ResidentCardService();

    private final ReaderControlPanel reader = new ReaderControlPanel(true);
    private final JTabbedPane tabs = new JTabbedPane();
    private final JPanel bannerHolder = new JPanel(new BorderLayout());
    private final JPanel resultBox = CardUi.column();
    private final JPanel infoBox = CardUi.column();
    private final JButton btnAuth = Buttons.primary("Xác thực thẻ (RSA)", "signature");
    private final JButton btnChangePin = Buttons.secondary("Đổi PIN", "key");
    private final JButton btnData = Buttons.secondary("Xem dữ liệu trên thẻ", "eye");
    private final JLabel pinHint = new JLabel();
    private final javax.swing.Timer countdown;
    private final JLabel remaining = new JLabel();

    private ResidentCardView view;
    private AppException viewError;
    private boolean loading, busy, autoPrompted, dialogOpen;
    private long seq;
    private CardAuthResult lastAuth;
    private AppException lastAuthError;
    private Instant lastAt;

    public ResidentCardScreen() {
        setLayout(new BorderLayout(0, 12));
        bannerHolder.setOpaque(false);
        add(bannerHolder, BorderLayout.NORTH);
        CardUi.styleTabs(tabs);
        tabs.addTab("Xác thực thẻ", pad(buildAuthTab()));
        tabs.addTab("Thông tin thẻ", pad(buildInfoTab()));
        add(tabs, BorderLayout.CENTER);

        countdown = new javax.swing.Timer(1000, e -> tick());
        reader.addStateObserver(s -> { if (isShowing()) reload(false); });
        btnAuth.addActionListener(e -> doAuth());
        btnChangePin.addActionListener(e -> openChangePin());
        btnData.addActionListener(e -> doReadData());
        render();
    }

    @Override public String title() { return "Thẻ của tôi"; }

    @Override public void onShow() {
        reader.attach();
        autoPrompted = false;
        reload(true);
    }

    // ------------------------------------------------------------------ dựng giao diện
    private static JComponent pad(JComponent c) {
        JPanel p = new JPanel(new BorderLayout());
        p.setOpaque(false);
        p.setBorder(BorderFactory.createEmptyBorder(16, 0, 0, 0));
        p.add(c, BorderLayout.CENTER);
        return p;
    }

    private JComponent buildAuthTab() {
        JPanel cols = new JPanel(new GridLayout(1, 2, 16, 0));
        cols.setOpaque(false);

        JPanel left = Panels.card(new BorderLayout(), 16);
        JPanel lbox = CardUi.column();
        lbox.add(left(Panels.section("Thẻ & đầu đọc")));
        lbox.add(Box.createVerticalStrut(12));
        reader.setAlignmentX(Component.LEFT_ALIGNMENT);
        lbox.add(reader);
        lbox.add(reader.simulatorRow());
        lbox.add(note("Đặt thẻ cư dân của bạn vào đầu đọc. Hệ thống đối chiếu chip với hồ sơ thẻ của chính tài khoản này.", 12));
        left.add(scroll(lbox), BorderLayout.CENTER);
        cols.add(left);

        JPanel right = Panels.card(new BorderLayout(), 16);
        JPanel rbox = CardUi.column();
        rbox.add(left(Panels.section("1. Xác thực thẻ (PIN rồi RSA)")));
        rbox.add(Box.createVerticalStrut(8));
        rbox.add(note("Nhập PIN mở khóa riêng RSA trên thẻ, rồi thẻ ký challenge (RSA-PSS) để chứng minh thẻ thật đã đăng ký cho bạn: hệ thống gửi "
                + "một challenge dùng một lần, chip ký bằng khóa riêng nằm trong thẻ rồi hệ thống kiểm bằng public key. "
                + "Khóa riêng chỉ dùng được sau khi nhập đúng PIN; PIN sai thì thẻ không ký.", 0));
        rbox.add(Box.createVerticalStrut(10));
        rbox.add(row(btnAuth));
        rbox.add(Box.createVerticalStrut(8));
        resultBox.setAlignmentX(Component.LEFT_ALIGNMENT);
        rbox.add(resultBox);
        JSeparator sep = new JSeparator();
        sep.setAlignmentX(Component.LEFT_ALIGNMENT);
        sep.setMaximumSize(new Dimension(Integer.MAX_VALUE, 1));
        rbox.add(Box.createVerticalStrut(16));
        rbox.add(sep);
        rbox.add(Box.createVerticalStrut(16));
        rbox.add(left(Panels.section("2. Mã PIN")));
        rbox.add(Box.createVerticalStrut(8));
        pinHint.setAlignmentX(Component.LEFT_ALIGNMENT);
        pinHint.setFont(Theme.FONT_SMALL);
        pinHint.setForeground(Theme.TEXT_SECONDARY);
        rbox.add(pinHint);
        rbox.add(Box.createVerticalStrut(10));
        rbox.add(row(btnChangePin));
        right.add(scroll(rbox), BorderLayout.CENTER);
        cols.add(right);
        return cols;
    }

    private JComponent buildInfoTab() {
        JPanel card = Panels.card(new BorderLayout(), 16);
        JPanel box = CardUi.column();
        box.add(left(Panels.section("Thông tin thẻ của tôi")));
        box.add(Box.createVerticalStrut(4));
        infoBox.setAlignmentX(Component.LEFT_ALIGNMENT);
        box.add(infoBox);
        box.add(Box.createVerticalStrut(16));
        box.add(row(btnData));
        box.add(note("Dữ liệu cư dân và ảnh trên thẻ được mã hóa AES-256-GCM; thẻ chỉ giải mã sau khi bạn nhập đúng PIN. "
                + "PIN/PUK và khóa riêng không bao giờ được đọc ra khỏi thẻ.", 8));
        card.add(scroll(box), BorderLayout.CENTER);
        return card;
    }

    private static JComponent scroll(JComponent c) {
        JScrollPane sp = new JScrollPane(c, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        sp.setOpaque(false);
        sp.getViewport().setOpaque(false);
        sp.setBorder(BorderFactory.createEmptyBorder());
        sp.getVerticalScrollBar().setUnitIncrement(16);
        return sp;
    }

    private static JComponent left(JComponent c) {
        c.setAlignmentX(Component.LEFT_ALIGNMENT);
        return c;
    }

    private static JPanel row(JComponent... cs) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        p.setOpaque(false);
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        for (JComponent c : cs) p.add(c);
        return p;
    }

    private static JComponent note(String text, int top) {
        JLabel l = new JLabel(Html.wrap(text, 400));
        l.setFont(Theme.FONT_SMALL);
        l.setForeground(Theme.TEXT_SECONDARY);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        l.setBorder(BorderFactory.createEmptyBorder(top, 0, 0, 0));
        return l;
    }

    // ------------------------------------------------------------------ nạp dữ liệu
    private void reload(boolean prompt) {
        if (loading) return;
        loading = true;
        final long my = ++seq;
        Async.run(service::view, v -> {
            loading = false;
            if (my != seq) return;
            view = v;
            viewError = null;
            render();
            if (prompt) maybePromptFirstLogin();
        }, e -> {
            loading = false;
            if (my != seq) return;
            view = null;
            viewError = e;
            render();
        });
    }

    private boolean pinChangeRequired() { return view != null && view.pinChangeRequired(); }

    /** Lần đăng nhập đầu: tự mở hộp thoại đổi PIN (một lần mỗi lần vào màn; còn nút Đổi PIN nếu cư dân đóng lại). */
    private void maybePromptFirstLogin() {
        if (autoPrompted || !pinChangeRequired() || dialogOpen) return;
        autoPrompted = true;
        SwingUtilities.invokeLater(() -> openChangePin());
    }

    // ------------------------------------------------------------------ thao tác
    private void doAuth() {
        if (busy) return;
        char[] pin = Dialogs.pin(this, "Xác thực thẻ", "Nhập PIN của bạn để mở khóa riêng RSA trên thẻ; sau đó thẻ ký challenge để chứng minh thẻ thật. PIN chỉ được kiểm tra trên chip.", -1);
        if (pin == null) return;
        busy = true;
        lastAuth = null;
        lastAuthError = null;
        countdown.stop();
        render();
        final char[] p = pin;
        Async.run(() -> {
            try {
                return service.authenticateCard(p);
            } finally {
                Arrays.fill(p, '\0');
            }
        }, ok -> {
            busy = false;
            lastAuth = ok;
            lastAt = Instant.now();
            render();
            countdown.start();
            Toaster.success(this, "Xác thực thẻ thành công: thẻ " + ok.cardNumber() + " là thẻ thật.");
            reload(false);
        }, e -> {
            busy = false;
            lastAuthError = e;
            lastAt = Instant.now();
            render();
            reload(false);
        });
    }

    private void openChangePin() {
        if (busy || dialogOpen) return;
        dialogOpen = true;
        boolean first = pinChangeRequired();
        ResidentChangePinDialog d = new ResidentChangePinDialog(this, service, first);
        d.showDialog();
        dialogOpen = false;
        if (d.isChanged()) {
            Toaster.success(this, "Đã đổi PIN thành công.");
            reload(false);
        } else {
            render();
        }
    }

    private void doReadData() {
        if (busy || pinChangeRequired()) return;
        char[] pin = Dialogs.pin(this, "Xem dữ liệu trên thẻ", "Nhập PIN của bạn để thẻ giải mã dữ liệu cư dân. PIN chỉ được kiểm tra trên chip.", -1);
        if (pin == null) return;
        busy = true;
        render();
        final char[] p = pin;
        Async.run(() -> {
            try {
                return service.readCardData(p);
            } finally {
                Arrays.fill(p, '\0');
            }
        }, data -> {
            busy = false;
            render();
            ResidentCardDataView.show(this, data);
            reload(false);
        }, e -> {
            busy = false;
            render();
            if (e.code() == ErrorCode.PIN_INVALID || e.code() == ErrorCode.PIN_BLOCKED || e.code() == ErrorCode.PIN_CHANGE_REQUIRED) {
                Dialogs.error(this, "Không đọc được dữ liệu", CardUi.friendly(e));
            } else {
                Dialogs.error(this, e);
            }
            reload(false);
        });
    }

    // ------------------------------------------------------------------ hiển thị
    private void render() {
        renderBanner();
        renderControls();
        renderResult();
        renderInfo();
        revalidate();
        repaint();
    }

    private void renderBanner() {
        bannerHolder.removeAll();
        if (pinChangeRequired()) {
            Banner b = new Banner(Theme.Tone.WARNING, "Bạn chưa đổi PIN mặc định. Thẻ đang dùng PIN công khai do ban quản lý cấp nên chưa được dùng "
                    + "cho giao dịch và chưa xem được dữ liệu trên thẻ. Hãy bấm \"Đổi PIN\" để đặt PIN riêng.", 900);
            bannerHolder.add(b, BorderLayout.CENTER);
        } else if (viewError != null) {
            bannerHolder.add(new Banner(Theme.Tone.DANGER, viewError.userMessage(), 900), BorderLayout.CENTER);
        }
        bannerHolder.revalidate();
        bannerHolder.repaint();
    }

    private void renderControls() {
        boolean chip = view != null && view.chip() != null;
        boolean matches = view != null && view.chipMatches();
        boolean must = pinChangeRequired();
        btnAuth.setEnabled(!busy && chip && matches);
        btnChangePin.setEnabled(!busy && chip && matches);
        btnData.setEnabled(!busy && chip && matches && !must);
        btnData.setToolTipText(must ? "Cần đổi PIN mặc định trước" : null);
        tabs.setEnabledAt(1, !must);
        if (must && tabs.getSelectedIndex() == 1) tabs.setSelectedIndex(0);
        String h;
        if (view == null) h = "Chưa tải được thông tin thẻ.";
        else if (!chip) h = "Chưa có thẻ trong đầu đọc.";
        else if (!matches) h = "Thẻ trong đầu đọc không phải thẻ của tài khoản này.";
        else if (must) h = "PIN hiện tại là PIN mặc định do ban quản lý cấp. Hãy đổi PIN để bắt đầu sử dụng thẻ.";
        else h = "PIN mở khóa riêng RSA và dữ liệu trên thẻ. Còn " + view.chip().pinTriesLeft() + " lần nhập sai trước khi PIN bị khóa; khi bị khóa, ban quản lý mở khóa bằng PUK.";
        pinHint.setText(Html.wrap(h, 400));
        pinHint.setForeground(must ? Theme.hex("#92400E") : Theme.TEXT_SECONDARY);
    }

    private void renderResult() {
        resultBox.removeAll();
        if (busy && lastAuth == null) {
            JLabel l = Theme.label("Đang kiểm tra PIN trên thẻ, rồi chờ thẻ ký challenge…", Theme.FONT_LABEL, Theme.TEXT);
            l.setAlignmentX(Component.LEFT_ALIGNMENT);
            JProgressBar bar = new JProgressBar();
            bar.setIndeterminate(true);
            bar.setAlignmentX(Component.LEFT_ALIGNMENT);
            bar.setMaximumSize(new Dimension(300, 4));
            resultBox.add(l);
            resultBox.add(Box.createVerticalStrut(8));
            resultBox.add(bar);
        } else if (lastAuth != null) {
            Banner b = new Banner(Theme.Tone.SUCCESS, "Xác thực thẻ thành công: PIN đúng và chữ ký RSA-PSS hợp lệ, thẻ " + lastAuth.cardNumber() + " là thẻ thật.", 400);
            b.setAlignmentX(Component.LEFT_ALIGNMENT);
            resultBox.add(b);
            resultBox.add(CardUi.fieldLabel("Thời điểm"));
            resultBox.add(CardUi.fieldValue(CardUi.dateTime(lastAuth.authenticatedAt()), 0));
            resultBox.add(CardUi.fieldLabel("Hiệu lực còn lại"));
            remaining.setFont(Theme.font(13, Font.PLAIN));
            remaining.setAlignmentX(Component.LEFT_ALIGNMENT);
            resultBox.add(remaining);
            tick();
        } else if (lastAuthError != null) {
            Banner b = new Banner(Theme.Tone.DANGER, "Xác thực thẻ thất bại: " + lastAuthError.getMessage()
                    + " (mã " + lastAuthError.code().name() + ", tham chiếu " + lastAuthError.correlationId() + ")", 400);
            b.setAlignmentX(Component.LEFT_ALIGNMENT);
            resultBox.add(b);
        }
        resultBox.revalidate();
        resultBox.repaint();
    }

    private void tick() {
        if (lastAuth == null) { countdown.stop(); return; }
        long secs = java.time.Duration.between(Instant.now(), lastAuth.validUntil()).getSeconds();
        if (secs <= 0) {
            remaining.setText("Đã hết hạn — cần xác thực lại");
            remaining.setForeground(Theme.DANGER);
            countdown.stop();
        } else {
            remaining.setText(secs + " giây");
            remaining.setForeground(Theme.TEXT);
        }
    }

    private void renderInfo() {
        infoBox.removeAll();
        ResidentCardView v = view;
        if (v == null) {
            infoBox.add(note(loading ? "Đang tải thông tin thẻ…" : "Chưa có thông tin thẻ.", 8));
            return;
        }
        infoBox.add(CardUi.fieldLabel("Số thẻ"));
        infoBox.add(CardUi.fieldValue(v.cardNumber(), 0));
        infoBox.add(CardUi.fieldLabel("Trạng thái thẻ"));
        JPanel bp = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        bp.setOpaque(false);
        bp.setAlignmentX(Component.LEFT_ALIGNMENT);
        bp.add(StatusBadge.of(v.status()));
        infoBox.add(bp);
        infoBox.add(CardUi.fieldLabel("Ngày cấp"));
        infoBox.add(CardUi.fieldValue(CardUi.date(v.issuedAt()), 0));
        infoBox.add(CardUi.fieldLabel("Khóa xác thực"));
        infoBox.add(CardUi.fieldValue(CardUi.orDash(v.keyAlgorithm()), 0));
        infoBox.add(CardUi.fieldLabel("Vân tay khóa công khai (SHA-256)"));
        infoBox.add(CardUi.mono(shortFp(v.keyFingerprint()), 420));
        infoBox.add(CardUi.fieldLabel("Đổi PIN"));
        LocalDateTime changed = v.pinChangedAt();
        infoBox.add(CardUi.fieldValue(changed == null ? "Chưa đổi PIN mặc định" : "Đã đổi PIN lúc " + CardUi.dateTime(changed), 0));
        CardInfo ci = v.chip();
        infoBox.add(CardUi.fieldLabel("Thẻ trong đầu đọc"));
        if (ci == null) {
            infoBox.add(CardUi.fieldValue("Chưa có thẻ trong đầu đọc", 0));
        } else {
            infoBox.add(CardUi.fieldValue(v.chipMatches() ? "Khớp hồ sơ thẻ của bạn" : "KHÔNG khớp hồ sơ thẻ của bạn", 0));
            infoBox.add(CardUi.fieldLabel("Trạng thái trên chip"));
            infoBox.add(CardUi.fieldValue(ci.stateName() + " • applet v" + ci.appletVersion(), 0));
            infoBox.add(CardUi.fieldLabel("Số lần thử PIN còn lại"));
            infoBox.add(CardUi.fieldValue(String.valueOf(ci.pinTriesLeft()), 0));
            infoBox.add(CardUi.fieldLabel("Số lần thử PUK còn lại"));
            infoBox.add(CardUi.fieldValue(String.valueOf(ci.pukTriesLeft()), 0));
            infoBox.add(CardUi.fieldLabel("Số vòng KDF (PBKDF2-HMAC-SHA256)"));
            infoBox.add(CardUi.fieldValue(ci.kdfIter() > 0 ? String.format("%,d vòng", ci.kdfIter()) : "—", 0));
        }
    }

    private static String shortFp(String fp) {
        return fp == null || fp.isBlank() ? "—" : fp;
    }

    /** Biến thể chụp ảnh: không dùng. */
    public Object shotVariant(String v) { return null; }
}
