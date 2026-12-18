package com.smartresident.ui.screens;

import com.smartresident.card.Apdu;
import com.smartresident.card.CardInfo;
import com.smartresident.card.CardManager;
import com.smartresident.card.CardService;
import com.smartresident.card.CardState;
import com.smartresident.card.KeyInfo;
import com.smartresident.cardauth.CardAuthFlow;
import com.smartresident.cardauth.CardAuthResult;
import com.smartresident.cards.model.CardDetail;
import com.smartresident.cards.service.CardLifecycleService;
import com.smartresident.cards.service.CardQueryService;
import com.smartresident.crypto.Operation;
import com.smartresident.crypto.PublicKeys;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.ui.components.Banner;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.Dialogs;
import com.smartresident.ui.components.FormField;
import com.smartresident.ui.components.Panels;
import com.smartresident.ui.components.StatusBadge;
import com.smartresident.ui.components.Stepper;
import com.smartresident.ui.components.Toaster;
import com.smartresident.ui.shell.ScreenPanel;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;
import com.smartresident.ui.util.Html;

import javax.swing.*;
import java.awt.*;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Set;

/**
 * UI-06 Xác thực thẻ (FR-09..13): reader + điều khiển thẻ ảo, thông tin thẻ (đọc từ chip, đối chiếu DB nếu có quyền xem thẻ).
 * "Xác thực thẻ (RSA)" -> {@link CardAuthFlow#authenticateCard(char[])}: nhập PIN (che ký tự, xóa ngay sau gửi) để thẻ giải mã khóa riêng
 * RSA đã bọc bằng MK, rồi thẻ ký challenge (RSA-PSS) và server kiểm bằng public key đã đăng ký: chứng minh thẻ thật + người cầm biết PIN.
 * Kết quả hiển thị cả bước PIN lẫn bước RSA. PIN còn là điều kiện ký giao dịch (thanh toán, nạp ví, bàn giao...) ở các màn
 * nghiệp vụ. Kiểm tra hiện diện thẻ
 * ({@link CardAuthFlow#presenceCheck}: KHÔNG xác thực gì), vùng kết quả challenge (VERIFIED/REJECTED + mã lỗi nghiệp vụ
 * + mã tham chiếu), key_id/public key dạng kỹ thuật và đổi PIN (FR-10). Mọi lệnh thẻ/DB chạy trong {@link Async}; mất reader/rút
 * thẻ giữa chừng chỉ hiện lỗi và quay về NO_CARD.
 */
public class CardVerifyScreen extends ScreenPanel {
    private static final Set<CardState> READY = Set.of(CardState.APPLET_SELECTED, CardState.PIN_VERIFIED, CardState.CARD_BLOCKED, CardState.CARD_REVOKED);
    private static final Set<ErrorCode> TRANSPORT = Set.of(ErrorCode.CARD_NOT_PRESENT, ErrorCode.READER_NOT_FOUND, ErrorCode.CARD_ERROR,
            ErrorCode.APPLET_NOT_SUPPORTED);
    private static final String AID_HEX = PublicKeys.format(Apdu.AID);

    /** Ảnh chụp thẻ trong reader (đọc từ chip) + hồ sơ DB nếu tra được. */
    private record Snap(CardInfo info, KeyInfo key, byte[] pub, CardDetail db, String dbNote) {}

    private enum Kind { NONE, BUSY, VERIFIED, PRESENCE, REJECTED, ERROR }

    private final CardManager mgr = CardManager.get();
    private final CardAuthFlow flow = new CardAuthFlow();
    private final CardLifecycleService lifecycle = new CardLifecycleService();
    private final CardQueryService query = new CardQueryService();

    private final ReaderControlPanel reader = new ReaderControlPanel(true);
    private final Stepper stepper = new Stepper(false, "1 Kết nối reader", "2 Nhập PIN", "3 Thẻ ký RSA-PSS", "4 Kết quả");
    private final JPanel infoBox = vbox();
    private final JPanel resultBox = vbox();
    private final JPanel pinMsgHolder = new JPanel(new BorderLayout());
    private final JPasswordField pin = new JPasswordField();
    private final FormField pinField = new FormField("Nhập PIN", pin);
    private final JLabel triesLabel = new JLabel();
    private final JButton btnAuth = Buttons.primary("Xác thực thẻ (RSA)", "signature");
    private final JButton btnClear = Buttons.secondary("Hủy");
    private final JButton btnChangePin = Buttons.secondary("Đổi PIN", "key");
    private final JButton btnPresence = Buttons.secondary("Kiểm tra hiện diện thẻ", "id-card");
    private final JButton btnCardData = Buttons.secondary("Xem thông tin thẻ", "eye");
    private final javax.swing.Timer countdown;
    private final JLabel remaining = new JLabel();

    private Snap snap;
    private String cardError;
    private Kind kind = Kind.NONE;
    private CardAuthResult lastOk;
    private AppException lastErr;
    private Instant lastAt;
    private String busyText = "";
    private boolean busy;
    private int retriesHint = -1;
    private AppException pinFailure;
    private String lastOp = Operation.CARD_AUTH.name();
    private long snapSeq;
    private CardState lastState;

    public CardVerifyScreen() {
        setLayout(new BorderLayout(0, 16));

        // --- stepper
        JPanel stepCard = Panels.card(new BorderLayout(), 12);
        stepCard.add(stepper, BorderLayout.CENTER);
        add(stepCard, BorderLayout.NORTH);

        // --- 3 cột
        JPanel cols = new JPanel(new GridLayout(1, 3, 16, 0));
        cols.setOpaque(false);
        cols.add(buildLeft());
        cols.add(buildMiddle());
        cols.add(buildRight());
        add(cols, BorderLayout.CENTER);

        countdown = new javax.swing.Timer(1000, e -> tick());
        reader.addStateObserver(this::onState);
        btnAuth.addActionListener(e -> doAuth());
        pin.addActionListener(e -> doAuth());
        btnClear.addActionListener(e -> doCancel());
        btnChangePin.addActionListener(e -> doChangePin());
        btnPresence.addActionListener(e -> doPresence());
        btnCardData.addActionListener(e -> { if (!busy && btnCardData.isEnabled()) CardDataDialog.open(this); });
        render();
    }

    /** Biến thể chụp ảnh: {@code card-data} = hộp thoại "Thông tin lưu trên thẻ" với dữ liệu mẫu (không đụng thẻ). */
    public Object shotVariant(String v) {
        if ("card-data".equals(v)) return CardDataDialog.build(this, CardDataDialog.sample()).prepare();
        return null;
    }

    @Override public String title() { return "Xác thực thẻ"; }

    @Override public void onShow() {
        reader.attach();
        lastState = null;
        onState(mgr.state());
        if (kind == Kind.VERIFIED) countdown.start();
    }

    // ------------------------------------------------------------------ dựng giao diện
    private static JPanel vbox() { return CardUi.column(); }

    private JComponent buildLeft() {
        JPanel card = Panels.card(new BorderLayout(), 16);
        JPanel box = vbox();
        box.add(left(Panels.section("Thẻ & đầu đọc")));
        box.add(Box.createVerticalStrut(12));
        reader.setAlignmentX(Component.LEFT_ALIGNMENT);
        box.add(reader);
        JComponent sim = reader.simulatorRow();
        box.add(sim);
        box.add(Box.createVerticalStrut(4));
        infoBox.setAlignmentX(Component.LEFT_ALIGNMENT);
        box.add(infoBox);
        box.add(Box.createVerticalStrut(14));
        JPanel dataRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        dataRow.setOpaque(false);
        dataRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        dataRow.add(btnCardData);
        box.add(dataRow);
        box.add(note("Hiển thị dữ liệu đang lưu trên chip; PIN/PUK/khóa riêng không đọc được, các mã định danh được che.", 6));
        card.add(wrapScroll(box), BorderLayout.CENTER);
        return card;
    }

    private JComponent buildMiddle() {
        JPanel card = Panels.card(new BorderLayout(), 16);
        JPanel box = vbox();
        // --- xác thực THẺ: PIN (mở khóa riêng RSA trên thẻ) rồi RSA-PSS
        box.add(left(Panels.section("Xác thực thẻ (PIN → RSA)")));
        box.add(Box.createVerticalStrut(12));
        pin.putClientProperty("JPasswordField.showRevealButton", false);
        pin.putClientProperty("JTextField.placeholderText", "6–8 chữ số");
        pin.setPreferredSize(new Dimension(260, Theme.CONTROL_HEIGHT));
        pinField.setAlignmentX(Component.LEFT_ALIGNMENT);
        pinField.setMaximumSize(new Dimension(340, 90));
        box.add(pinField);
        triesLabel.setFont(Theme.FONT_SMALL);
        triesLabel.setForeground(Theme.TEXT_SECONDARY);
        triesLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        triesLabel.setBorder(BorderFactory.createEmptyBorder(8, 0, 12, 0));
        box.add(triesLabel);
        pinMsgHolder.setOpaque(false);
        pinMsgHolder.setAlignmentX(Component.LEFT_ALIGNMENT);
        box.add(pinMsgHolder);
        JPanel r1 = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        r1.setOpaque(false);
        r1.setAlignmentX(Component.LEFT_ALIGNMENT);
        r1.add(btnAuth);
        r1.add(btnClear);
        box.add(r1);
        box.add(note("Nhập PIN mở khóa riêng RSA trên thẻ, rồi thẻ ký challenge (RSA-PSS) để chứng minh thẻ thật. Hệ thống phát challenge một lần "
                + "(nonce + TTL) và server kiểm chữ ký bằng public key đã đăng ký. PIN được kiểm tra trên chip, không lưu và không ghi log; "
                + "PIN sai thì thẻ không ký và không có challenge nào được phát.", 8));
        JPanel r1b = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        r1b.setOpaque(false);
        r1b.setAlignmentX(Component.LEFT_ALIGNMENT);
        r1b.setBorder(BorderFactory.createEmptyBorder(10, 0, 0, 0));
        r1b.add(btnPresence);
        box.add(r1b);
        box.add(note("Chỉ kiểm tra thẻ có mặt và còn hiệu lực (CARD_PRESENCE_CHECK). Không PIN, không chữ ký số.", 6));

        JSeparator sep = new JSeparator();
        sep.setAlignmentX(Component.LEFT_ALIGNMENT);
        sep.setMaximumSize(new Dimension(Integer.MAX_VALUE, 1));
        box.add(Box.createVerticalStrut(16));
        box.add(sep);
        box.add(Box.createVerticalStrut(16));

        // --- đổi PIN
        box.add(left(Panels.section("Mã PIN")));
        box.add(Box.createVerticalStrut(12));
        JPanel r3 = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        r3.setOpaque(false);
        r3.setAlignmentX(Component.LEFT_ALIGNMENT);
        r3.add(btnChangePin);
        box.add(r3);
        box.add(note("PIN cũng là điều kiện để thẻ ký giao dịch (thanh toán, nạp ví, bàn giao, check-in) ở các màn nghiệp vụ. Thẻ còn PIN mặc định "
                + "chưa được dùng cho các thao tác đó nhưng vẫn xác thực thẻ được; cư dân cần đổi PIN ở lần đăng nhập đầu.", 10));
        card.add(wrapScroll(box), BorderLayout.CENTER);
        return card;
    }

    private JComponent buildRight() {
        JPanel card = Panels.card(new BorderLayout(), 16);
        JPanel box = vbox();
        box.add(left(Panels.section("Kết quả challenge–response")));
        box.add(Box.createVerticalStrut(12));
        resultBox.setAlignmentX(Component.LEFT_ALIGNMENT);
        box.add(resultBox);
        card.add(wrapScroll(box), BorderLayout.CENTER);
        return card;
    }

    private static JComponent wrapScroll(JComponent c) {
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

    private static JComponent note(String text, int top) {
        JLabel l = new JLabel(Html.wrap(text, 240));
        l.setFont(Theme.FONT_SMALL);
        l.setForeground(Theme.TEXT_SECONDARY);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        l.setBorder(BorderFactory.createEmptyBorder(top, 0, 0, 0));
        return l;
    }

    // ------------------------------------------------------------------ đồng bộ trạng thái thẻ
    private void onState(CardState s) {
        boolean changed = s != lastState;
        lastState = s;
        if (!READY.contains(s)) {
            snap = null;
            cardError = null;
            pinFailure = null;
            snapSeq++;
        }
        render();
        if (changed && READY.contains(s) && !busy) refreshSnap();
    }

    /** Đọc thông tin thẻ trong reader (nền) rồi dựng lại cột trái. */
    private void refreshSnap() {
        final long seq = ++snapSeq;
        Async.run(this::readSnap, sn -> {
            if (seq != snapSeq) return;
            snap = sn;
            cardError = null;
            render();
        }, e -> {
            if (seq != snapSeq) return;
            snap = null;
            cardError = TRANSPORT.contains(e.code()) && e.code() == ErrorCode.CARD_NOT_PRESENT ? null : e.userMessage();
            render();
        });
    }

    private Snap readSnap() {
        CardService svc = mgr.service();
        CardInfo info = svc.getCardInfo();
        KeyInfo key = null;
        byte[] pub = null;
        if (!info.isBlank()) {
            try {
                key = svc.getKeyInfo();
                pub = svc.getPublicKey();
            } catch (AppException ignored) {
                // thẻ chưa có khóa: để trống
            }
        }
        CardDetail db = null;
        String note = null;
        if (!info.isBlank()) {
            if (Guard.can(Permission.CARD_VIEW)) {
                try {
                    db = query.detail(info.cardId());
                } catch (AppException e) {
                    note = e.code() == ErrorCode.NOT_FOUND ? "Thẻ chưa có trong hệ thống" : e.getMessage();
                }
            } else {
                note = "Không đủ quyền tra cứu hồ sơ thẻ (CARD_VIEW)";
            }
        }
        return new Snap(info, key, pub, db, note);
    }

    // ------------------------------------------------------------------ thao tác
    /** PIN (che ký tự, xóa ngay sau gửi) -> thẻ giải mã khóa riêng RSA -> challenge RSA-PSS -> server verify. */
    private void doAuth() {
        if (busy || !btnAuth.isEnabled()) return;
        char[] p = pin.getPassword();
        pin.setText("");
        if (!CardUi.allDigits(p, 6, 8)) {
            Arrays.fill(p, '\0');
            pinField.setError("PIN gồm 6–8 chữ số");
            return;
        }
        pinField.clearError();
        lastOp = Operation.CARD_AUTH.name();
        startBusy("Đang kiểm tra PIN trên thẻ, rồi để thẻ ký challenge bằng khóa riêng RSA…");
        Async.run(() -> flow.authenticateCard(p), ok -> {
            busy = false;
            lastOk = ok;
            lastAt = Instant.now();
            kind = Kind.VERIFIED;
            retriesHint = -1;
            pinFailure = null;
            render();
            countdown.start();
            refreshSnap();
            Toaster.success(this, "Xác thực thẻ thành công: " + ok.cardNumber() + " (PIN đúng, chữ ký RSA hợp lệ).");
        }, e -> {
            Arrays.fill(p, '\0');
            onFailure(e);
        });
    }

    private void doPresence() {
        if (busy || !btnPresence.isEnabled()) return;
        startBusy("Đang kiểm tra hiện diện thẻ…");
        Async.run(flow::presenceCheck, ok -> {
            busy = false;
            lastOk = ok;
            lastAt = Instant.now();
            kind = Kind.PRESENCE;
            pinFailure = null;
            render();
            countdown.start();
            refreshSnap();
        }, this::onFailure);
    }

    private void onFailure(AppException e) {
        busy = false;
        lastErr = e;
        lastAt = Instant.now();
        lastOk = null;
        boolean transport = TRANSPORT.contains(e.code());
        kind = transport ? Kind.ERROR : Kind.REJECTED;
        retriesHint = e.code() == ErrorCode.PIN_INVALID ? e.retriesLeft() : -1;
        pinFailure = (e.code() == ErrorCode.PIN_INVALID || e.code() == ErrorCode.PIN_BLOCKED || e.code() == ErrorCode.CARD_BLOCKED
                || e.code() == ErrorCode.CARD_REVOKED) ? e : null;
        render();
        if (transport) {
            // mất reader/rút thẻ giữa chừng: dò lại để CardManager về NO_CARD/NO_READER, không crash
            Async.runVoid(mgr::refresh, this::render, err -> render());
        }
        refreshSnap();
    }

    private void doCancel() {
        pin.setText("");
        pinField.clearError();
        pinFailure = null;
        if (!busy) { kind = Kind.NONE; lastOk = null; lastErr = null; countdown.stop(); retriesHint = -1; }
        render();
    }

    private void doChangePin() {
        if (busy) return;
        char[][] pins = Dialogs.changePin(this);
        if (pins == null) return;
        busy = true;
        render();
        Async.runVoid(() -> lifecycle.changePin(pins[0], pins[1]), () -> {
            busy = false;
            render();
            Toaster.success(this, "Đã đổi PIN thành công.");
            refreshSnap();
        }, e -> {
            busy = false;
            render();
            Dialogs.error(this, e);
            refreshSnap();
        });
    }

    private void startBusy(String text) {
        busy = true;
        busyText = text;
        kind = Kind.BUSY;
        countdown.stop();
        render();
    }

    // ------------------------------------------------------------------ hiển thị
    private boolean cardReady() { return READY.contains(mgr.state()); }

    private void render() {
        renderStepper();
        renderControls();
        renderInfo();
        renderResult();
        revalidate();
        repaint();
    }

    private void renderStepper() {
        int s;
        if (!cardReady()) s = 0;
        else if (busy) s = 2;
        else if (kind == Kind.VERIFIED || kind == Kind.PRESENCE) s = 4;
        else s = 1;
        stepper.setCurrent(s);
    }

    private void renderControls() {
        CardState st = mgr.state();
        boolean ready = cardReady();
        boolean active = snap != null && snap.info().state() == Apdu.STATE_ACTIVE;
        int tries = snap == null ? -1 : snap.info().pinTriesLeft();
        boolean pinLocked = snap != null && !snap.info().isBlank() && tries == 0;
        boolean canPin = ready && !busy && (snap == null || (active && !pinLocked));
        pin.setEnabled(canPin);
        btnAuth.setEnabled(canPin && snap != null && !snap.info().isBlank());
        btnPresence.setEnabled(ready && !busy && snap != null && !snap.info().isBlank());
        btnCardData.setEnabled(ready && !busy && snap != null);
        btnChangePin.setEnabled(ready && !busy && active && !pinLocked);
        btnClear.setEnabled(!busy);
        int shown = retriesHint >= 0 ? retriesHint : tries;
        if (!ready) triesLabel.setText(Html.wrap("Chưa có thẻ trong đầu đọc (" + st.name() + ").", 240));
        else if (snap == null) triesLabel.setText(Html.wrap("Đang đọc thẻ…", 240));
        else if (snap.info().isBlank()) triesLabel.setText(Html.wrap("Thẻ trống, chưa được cá thể hóa — cần cấp phát ở màn Thẻ thông minh.", 240));
        else if (pinLocked) triesLabel.setText(Html.wrap("PIN đã bị khóa (0 lần thử).", 240));
        else triesLabel.setText(Html.wrap("Còn " + shown + " lần thử. PIN được kiểm tra trên chip, không lưu và không ghi log.", 240));
        triesLabel.setForeground(shown >= 0 && shown <= 1 && ready && snap != null ? Theme.DANGER : Theme.TEXT_SECONDARY);
        pinMsgHolder.removeAll();
        pinMsgHolder.setBorder(null);
        if (pinFailure != null) pinMessage(pinFailure);
        else if (pinLocked) pinMessageText(Theme.Tone.DANGER, "PIN đã bị khóa. Nhờ quản trị viên mở khóa PIN bằng PUK (màn Thẻ thông minh) hoặc thay thẻ.");
        else if (snap != null && !active && !snap.info().isBlank()) {
            pinMessageText(Theme.Tone.WARNING, "Thẻ trên chip ở trạng thái " + snap.info().stateName() + ", chưa thể xác thực thẻ.");
        }
        pinMsgHolder.revalidate();
        pinMsgHolder.repaint();
    }

    private void renderInfo() {
        infoBox.removeAll();
        Snap sn = snap;
        if (cardError != null) {
            Banner b = new Banner(Theme.Tone.DANGER, cardError, 240);
            b.setAlignmentX(Component.LEFT_ALIGNMENT);
            infoBox.add(Box.createVerticalStrut(12));
            infoBox.add(b);
            return;
        }
        if (sn == null) {
            infoBox.add(CardUi.fieldLabel("Số thẻ"));
            infoBox.add(CardUi.fieldValue("—", 0));
            infoBox.add(note(cardReady() ? "Đang đọc thông tin thẻ…" : "Đặt thẻ vào đầu đọc (hoặc dùng thẻ ảo) để xem thông tin thẻ.", 10));
            return;
        }
        CardInfo ci = sn.info();
        CardDetail db = sn.db();
        String number = db != null ? db.cardNumber() : ci.isBlank() ? "Thẻ trống (chưa cá thể hóa)" : "Chưa xác định";
        infoBox.add(CardUi.fieldLabel("Số thẻ"));
        infoBox.add(CardUi.fieldValue(number, 240));
        infoBox.add(CardUi.fieldLabel("Cư dân"));
        infoBox.add(CardUi.fieldValue(db == null ? sn.dbNote() : db.residentName() + (db.residentCode() == null ? "" : " (" + db.residentCode() + ")"), 240));
        infoBox.add(CardUi.fieldLabel("key_id"));
        String key = sn.key() == null ? null : (db != null && db.keyLabel() != null ? db.keyLabel() + "  •  " : "") + CardUi.shortId(sn.key().keyId()) + "…";
        infoBox.add(CardUi.fieldValue(key, 240));
        infoBox.add(CardUi.fieldLabel("AID"));
        infoBox.add(CardUi.mono(AID_HEX, 240));
        infoBox.add(CardUi.fieldLabel("Trạng thái thẻ (DB)"));
        if (db != null) {
            JPanel bp = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            bp.setOpaque(false);
            bp.setAlignmentX(Component.LEFT_ALIGNMENT);
            bp.add(StatusBadge.of(db.status()));
            infoBox.add(bp);
        } else infoBox.add(CardUi.fieldValue(sn.dbNote(), 240));
        infoBox.add(CardUi.fieldLabel("Trạng thái trên chip"));
        infoBox.add(CardUi.fieldValue(ci.stateName() + "  •  applet v" + ci.appletVersion() + "  •  PIN còn " + ci.pinTriesLeft()
                + "  •  PUK còn " + ci.pukTriesLeft(), 240));
        infoBox.add(CardUi.fieldLabel("Public key (đọc từ thẻ)"));
        if (sn.pub() == null) infoBox.add(CardUi.fieldValue("Thẻ chưa có khóa", 0));
        else {
            String full = PublicKeys.format(sn.pub());
            String shortHex = PublicKeys.format(Arrays.copyOf(sn.pub(), 3)) + " …";
            JPanel pk = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            pk.setOpaque(false);
            pk.setAlignmentX(Component.LEFT_ALIGNMENT);
            pk.add(CardUi.mono(shortHex, 0));
            pk.add(Theme.label("  (dạng kỹ thuật)", Theme.font(13, Font.PLAIN), Theme.TEXT));
            infoBox.add(pk);
            JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            row.setOpaque(false);
            row.setAlignmentX(Component.LEFT_ALIGNMENT);
            JButton view = Buttons.text("Xem đầy đủ", "eye");
            view.setMargin(new Insets(4, 0, 4, 10));
            view.setPreferredSize(new Dimension(view.getPreferredSize().width, 28));
            view.addActionListener(e -> CardUi.showKey(this, "Public key trên thẻ", "RSA-2048 • modulus‖exponent • đọc trực tiếp từ chip", full,
                    sn.key() == null ? null : PublicKeys.format(sn.key().fingerprint())));
            row.add(view);
            JLabel cmp;
            if (db == null || db.publicKeyHex() == null) cmp = Theme.label("Chưa đối chiếu được với DB", Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
            else if (db.publicKeyHex().equals(full)) cmp = Theme.label("Khớp với DB", Theme.font(11, Font.BOLD), Theme.SUCCESS);
            else cmp = Theme.label("KHÔNG khớp với DB", Theme.font(11, Font.BOLD), Theme.DANGER);
            row.add(cmp);
            infoBox.add(row);
        }
    }

    private void renderResult() {
        resultBox.removeAll();
        remaining.setText("");
        switch (kind) {
            case NONE -> {
                resultBox.add(note("Chưa có kết quả. Đặt thẻ vào đầu đọc, nhập PIN rồi bấm \"Xác thực thẻ (RSA)\": PIN mở khóa riêng RSA trên thẻ, sau đó thẻ ký challenge (RSA-PSS).", 0));
            }
            case BUSY -> {
                JLabel l = new JLabel(Html.wrap(busyText, 240));
                l.setFont(Theme.FONT_LABEL);
                l.setForeground(Theme.TEXT);
                l.setAlignmentX(Component.LEFT_ALIGNMENT);
                JProgressBar bar = new JProgressBar();
                bar.setIndeterminate(true);
                bar.setAlignmentX(Component.LEFT_ALIGNMENT);
                bar.setMaximumSize(new Dimension(300, 4));
                resultBox.add(l);
                resultBox.add(Box.createVerticalStrut(12));
                resultBox.add(bar);
            }
            case VERIFIED -> renderVerified();
            case PRESENCE -> renderPresence();
            case REJECTED, ERROR -> renderRejected();
        }
        resultBox.revalidate();
        resultBox.repaint();
    }

    private JPanel badges(JComponent... bs) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        p.setOpaque(false);
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.setBorder(BorderFactory.createEmptyBorder(0, 0, 4, 0));
        for (JComponent b : bs) p.add(b);
        return p;
    }

    private void renderVerified() {
        CardAuthResult r = lastOk;
        resultBox.add(badges(StatusBadge.of("VERIFIED"), StatusBadge.of(r.resultName())));
        addKv(resultBox, "Mã phiên xác thực", sessionRef(r), false);
        addKv(resultBox, "Thao tác (operation)", r.operation().name(), false);
        addKv(resultBox, "Thẻ", r.cardNumber() + (snap != null && snap.db() != null && snap.db().residentName() != null ? " • " + snap.db().residentName() : ""), false);
        String key = snap != null && snap.db() != null && snap.db().keyLabel() != null ? snap.db().keyLabel() : CardUi.shortId(r.keyId());
        addKv(resultBox, "Bước 1 — PIN", "Đúng: thẻ đã giải mã khóa riêng RSA (bọc bằng MK)", false);
        addKv(resultBox, "Bước 2 — RSA-PSS", "Chữ ký hợp lệ (key_id " + key + ") — thẻ thật", false);
        addKv(resultBox, "Thời điểm", CardUi.dateTime(r.authenticatedAt()), false);
        resultBox.add(CardUi.fieldLabel("Hiệu lực còn lại"));
        remaining.setFont(Theme.font(13, Font.PLAIN));
        remaining.setAlignmentX(Component.LEFT_ALIGNMENT);
        resultBox.add(remaining);
        resultBox.add(note("Kết quả xác thực THẺ (PIN rồi RSA), có hạn ngắn và gắn với thao tác " + r.operation().name() + ". Giao dịch tài chính/bàn giao vẫn cần PIN và chữ ký giao dịch riêng.", 8));
        JButton again = Buttons.secondary("Làm mới challenge", "rotate");
        again.addActionListener(e -> { doCancel(); doAuth(); });
        JPanel bp = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        bp.setOpaque(false);
        bp.setAlignmentX(Component.LEFT_ALIGNMENT);
        bp.setBorder(BorderFactory.createEmptyBorder(14, 0, 0, 0));
        bp.add(again);
        resultBox.add(bp);
        tick();
    }

    private void renderPresence() {
        CardAuthResult r = lastOk;
        resultBox.add(badges(new StatusBadge(r.resultName(), Theme.Tone.INFO)));
        Banner b = new Banner(Theme.Tone.WARNING, "Chỉ xác nhận thẻ có mặt và còn hiệu lực trong hệ thống. KHÔNG nhập PIN, KHÔNG xác thực thẻ/chủ thẻ — "
                + "không dùng cho thanh toán, bàn giao hay check-in.", 240);
        b.setAlignmentX(Component.LEFT_ALIGNMENT);
        resultBox.add(Box.createVerticalStrut(8));
        resultBox.add(b);
        addKv(resultBox, "Thao tác (operation)", r.operation().name(), false);
        addKv(resultBox, "Thẻ", r.cardNumber(), false);
        addKv(resultBox, "key_id", (snap != null && snap.db() != null && snap.db().keyLabel() != null ? snap.db().keyLabel() + " • " : "")
                + CardUi.shortId(r.keyId()) + "…", false);
        addKv(resultBox, "Thời điểm", CardUi.dateTime(r.authenticatedAt()), false);
        resultBox.add(CardUi.fieldLabel("Hiệu lực còn lại"));
        remaining.setFont(Theme.font(13, Font.PLAIN));
        remaining.setAlignmentX(Component.LEFT_ALIGNMENT);
        resultBox.add(remaining);
        tick();
    }

    private void renderRejected() {
        AppException e = lastErr;
        boolean transport = kind == Kind.ERROR;
        resultBox.add(badges(StatusBadge.of(transport ? "ERROR" : "REJECTED"), new StatusBadge(e.code().name(), Theme.Tone.DANGER)));
        JLabel msg = new JLabel(Html.wrap(e.code() == ErrorCode.PIN_CHANGE_REQUIRED ? CardUi.friendly(e) : e.getMessage(), 240));
        msg.setFont(Theme.FONT_LABEL);
        msg.setForeground(Theme.TEXT);
        msg.setAlignmentX(Component.LEFT_ALIGNMENT);
        msg.setBorder(BorderFactory.createEmptyBorder(8, 0, 4, 0));
        resultBox.add(msg);
        addKv(resultBox, "Mã lỗi nghiệp vụ", e.code().name(), false);
        addKv(resultBox, "Mã tham chiếu", e.correlationId(), true);
        addKv(resultBox, "Thao tác (operation)", lastOp, false);
        addKv(resultBox, "Thời điểm", CardUi.dateTime(lastAt), false);
        String hint = hintFor(e);
        if (hint != null) resultBox.add(note(hint, 10));
    }

    private static String hintFor(AppException e) {
        return switch (e.code()) {
            case PIN_INVALID -> "PIN sai" + (e.retriesLeft() >= 0 ? ": còn " + e.retriesLeft() + " lần thử trước khi PIN bị khóa." : ".");
            case PIN_BLOCKED -> "PIN đã bị khóa. Nhờ quản trị viên mở khóa PIN bằng PUK (màn Thẻ thông minh → Mở khóa PIN) hoặc thay thẻ.";
            case CARD_BLOCKED -> "Thẻ đang bị khóa. Liên hệ Ban quản lý; thẻ phải được mở khóa hoặc cấp lại.";
            case CARD_REVOKED -> "Thẻ đã bị thu hồi vĩnh viễn. Cần cấp thẻ mới cho cư dân.";
            case CHALLENGE_EXPIRED, REPLAY_DETECTED, SIGNATURE_INVALID -> "Hãy bấm \"Xác thực thẻ (RSA)\" lại để phát challenge mới.";
            case CARD_NOT_PRESENT, READER_NOT_FOUND -> "Mất kết nối thẻ/đầu đọc giữa chừng. Đặt lại thẻ rồi thử lại; không có thao tác nào được ghi nhận.";
            default -> null;
        };
    }

    private void addKv(JPanel box, String label, String value, boolean mono) {
        box.add(CardUi.fieldLabel(label));
        box.add(mono ? CardUi.mono(value, 240) : CardUi.fieldValue(value, 240));
    }

    /** Mã rút gọn hiển thị cho phiên xác thực (CardAuthResult không mang challengeId): "CH-" + 6 hex của SHA-256(card|key|time). */
    private static String sessionRef(CardAuthResult r) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update((r.cardId() + "|" + r.keyId() + "|" + r.authenticatedAt().toEpochMilli()).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return "CH-" + HexFormat.of().withUpperCase().formatHex(md.digest(), 0, 3);
        } catch (java.security.NoSuchAlgorithmException e) {
            return "—";
        }
    }

    private void tick() {
        if (lastOk == null || (kind != Kind.VERIFIED && kind != Kind.PRESENCE)) { countdown.stop(); return; }
        long secs = Duration.between(Instant.now(), lastOk.validUntil()).getSeconds();
        if (secs <= 0) {
            remaining.setText("Đã hết hạn — cần xác thực lại");
            remaining.setForeground(Theme.DANGER);
            countdown.stop();
        } else {
            remaining.setText(secs + " giây • dùng cho một thao tác " + lastOk.operation().name());
            remaining.setForeground(Theme.TEXT);
        }
    }

    // ---- thông báo dưới ô PIN
    private void pinMessage(AppException e) {
        switch (e.code()) {
            case PIN_INVALID -> pinMessageText(Theme.Tone.WARNING, "PIN sai. Còn " + e.retriesLeft() + " lần thử trước khi bị khóa PIN.");
            case PIN_BLOCKED -> pinMessageText(Theme.Tone.DANGER, "PIN đã bị khóa. Cần quy trình mở khóa có thẩm quyền (PUK) hoặc thay thẻ.");
            case CARD_BLOCKED, CARD_REVOKED -> pinMessageText(Theme.Tone.DANGER, e.getMessage());
            default -> { }
        }
    }

    private void pinMessageText(Theme.Tone tone, String text) {
        Banner b = new Banner(tone, text, 232);
        pinMsgHolder.add(b, BorderLayout.CENTER);
        pinMsgHolder.setBorder(BorderFactory.createEmptyBorder(0, 0, 12, 0));
        pinMsgHolder.revalidate();
        pinMsgHolder.repaint();
    }
}
