package com.smartresident.ui.screens;

import com.smartresident.card.Apdu;
import com.smartresident.card.CardInfo;
import com.smartresident.card.CardManager;
import com.smartresident.card.CardState;
import com.smartresident.card.CardStateListener;
import com.smartresident.cards.model.DataWriteResult;
import com.smartresident.cards.model.InitialSecrets;
import com.smartresident.cards.model.IssueResult;
import com.smartresident.cards.model.IssueStep;
import com.smartresident.cards.model.PublicKeyInfo;
import com.smartresident.cards.service.CardIssueService;
import com.smartresident.cards.service.IssueSession;
import com.smartresident.cards.service.PinPolicy;
import com.smartresident.crypto.PublicKeys;
import com.smartresident.error.AppException;
import com.smartresident.error.ErrorCode;
import com.smartresident.resident.service.ResidentAccountService;
import com.smartresident.security.Guard;
import com.smartresident.security.Permission;
import com.smartresident.resident.model.ResidentLookup;
import com.smartresident.resident.service.ResidentService;
import com.smartresident.ui.components.Banner;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.Dialogs;
import com.smartresident.ui.components.FormField;
import com.smartresident.ui.components.ReaderChip;
import com.smartresident.ui.components.Toaster;
import com.smartresident.ui.theme.Icons;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;
import com.smartresident.ui.util.Html;

import javax.swing.*;
import java.awt.*;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

/**
 * Wizard "Cấp phát &amp; cá thể hóa thẻ" (FR-06, 10 bước v2, Figma): Stepper dọc bên trái, nội dung bước bên phải, chân trang
 * [Hủy quy trình] [Quay lại] [Tiếp tục]. Điều phối {@link IssueSession}: mọi lệnh thẻ/DB chạy trong {@link Async}. Danh sách bước lấy từ
 * {@link IssueStep} (nguồn sự thật ở service).
 *
 * <p>Thẻ luôn được cấp với PIN MẶC ĐỊNH (hằng số công khai {@code card.default_pin}): nhân viên KHÔNG chọn/không biết PIN riêng của cư dân,
 * không có bước "đổi PIN lúc cấp"; cư dân đăng nhập tài khoản RESIDENT và đổi PIN ở lần đầu (màn "Thẻ của tôi"). PUK: hệ thống sinh 12 chữ số
 * ngẫu nhiên hoặc nhân viên nhập 8–16 chữ số ({@link PinPolicy#validatePuk}).
 *
 * <p>Điểm dừng chờ người dùng: bước 1 (chọn cư dân), bước 2 (đặt thẻ trống), bước 5 (chọn cách đặt PUK). Các bước còn lại chạy nối tiếp
 * tự động, mỗi bước hiện tiến trình trên Stepper. Cuối cùng khung "bí mật hiển thị MỘT lần" cho PUK và tài khoản RESIDENT (tên đăng nhập
 * + mật khẩu tạm) rồi xóa khỏi bộ nhớ khi đóng. Lỗi tạm thời (không có thẻ/reader, thiếu khóa Recovery...) giữ nguyên bước và đổi nút thành
 * "Thử lại"; lỗi chết (phiên FAILED) khóa wizard, chỉ còn "Đóng". Không đóng được giữa chừng nếu chưa xác nhận hủy (nút X/Esc cũng hỏi).
 */
public class CardIssueWizardDialog extends JDialog {
    private static final String[] LABELS = labels(true);
    private static final String[] TITLES = labels(false);

    private static String[] labels(boolean numbered) {
        IssueStep[] all = IssueStep.values();
        String[] out = new String[all.length - 1];   // bỏ DONE
        for (int i = 0; i < out.length; i++) out[i] = numbered ? all[i].number() + ". " + all[i].label() : all[i].label();
        return out;
    }

    private static final int RESULT = 10;

    private final CardIssueService service;
    private final ResidentService residents = new ResidentService();
    private final boolean fromReissue;
    private IssueSession session;
    private String residentLabel;
    private int cur;
    private int failedAt = -1;
    private boolean busy, fatal, done, previewMode;
    private IssueResult result;
    private Consumer<IssueResult> onSuccess = r -> {};
    private final List<String> log = new ArrayList<>();
    private String previewCard, previewKey;

    // giao diện
    private final IssueStepper stepper = new IssueStepper(LABELS);
    private final JLabel subtitle = Theme.label("", Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
    private final JLabel stepTitle = Theme.label("", Theme.font(14, Font.BOLD), Theme.TEXT);
    private final JPanel bodyHolder = new JPanel(new BorderLayout());
    private final JProgressBar progress = new JProgressBar();
    private final JLabel progressText = Theme.label(" ", Theme.FONT_BODY, Theme.TEXT_SECONDARY);
    private final JLabel logLabel = new JLabel(" ");
    private final JPanel errorHolder = new JPanel(new BorderLayout());
    private JButton btnCancel, btnBack, btnNext;

    // thành phần theo bước
    private JTextField resSearch;
    private DefaultListModel<ResidentLookup> resModel;
    private JList<ResidentLookup> resList;
    private javax.swing.Timer resDebounce;
    private ReaderChip stateChip;
    private IssueSecretBox secretBox;
    private JPanel customFields;
    private JRadioButton rbRandom, rbCustom;
    private JPasswordField secPuk, secPukConfirm;
    private FormField secPukField, secPukConfirmField;
    private List<JButton> simButtons = new ArrayList<>();
    private final CardStateListener cardListener = (s, r) -> SwingUtilities.invokeLater(() -> onCardState(s));

    /** Bắt đầu từ bước 1 (chọn cư dân). */
    public CardIssueWizardDialog(Component parent, CardIssueService service) { this(parent, service, null, null); }

    /**
     * Cấp lại: phiên đã mở bởi {@link CardIssueService#reissue}; wizard bắt đầu ở bước 2 với cư dân đã biết.
     * @param residentLabel nhãn "Họ tên (mã)" để hiển thị
     */
    public CardIssueWizardDialog(Component parent, CardIssueService service, IssueSession existing, String residentLabel) {
        this(parent, service, existing, residentLabel, false);
    }

    private CardIssueWizardDialog(Component parent, CardIssueService service, IssueSession existing, String residentLabel, boolean preview) {
        super(parent instanceof Window ? (Window) parent : CardUi.windowOf(parent), "Cấp phát & cá thể hóa thẻ", ModalityType.APPLICATION_MODAL);
        this.previewMode = preview;
        this.service = service;
        this.session = existing;
        this.fromReissue = existing != null;
        this.residentLabel = existing != null
                ? (residentLabel != null ? residentLabel : existing.residentName() + " (" + existing.residentCode() + ")") : null;
        this.cur = existing != null ? 1 : 0;
        if (existing != null) stepper.setStatus(0, IssueStepper.Status.DONE);
        setUndecorated(true);
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        build();
        renderStep(cur);
        addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) { attemptClose(); }
            @Override public void windowOpened(WindowEvent e) { if (!previewMode) CardManager.get().addListener(cardListener); }
        });
    }

    // ------------------------------------------------------------------ API
    /** Hàm gọi (EDT) khi cấp thẻ thành công. */
    public CardIssueWizardDialog onSuccess(Consumer<IssueResult> c) { this.onSuccess = c == null ? r -> {} : c; return this; }

    /** Hiển thị modal; trả true nếu cấp thẻ thành công. */
    public boolean showWizard() {
        pack();
        setLocationRelativeTo(getOwner());
        setVisible(true);
        return done;
    }

    public IssueResult result() { return result; }

    /** Dựng wizard ở bước {@code step} (0..10) với dữ liệu mẫu, không đụng thẻ/DB — dùng chụp ảnh/kiểm giao diện. */
    public static CardIssueWizardDialog preview(Component parent, int step) {
        CardIssueWizardDialog d = new CardIssueWizardDialog(parent, null, null, null, true);
        d.residentLabel = "Trần Minh Anh (CD-0001)";
        d.previewCard = "SRC-000101";
        d.previewKey = "K-03";
        d.log.add("✓ Bước 3: Applet v2.0, thẻ BLANK, PIN 3 lần, PUK 5 lần");
        d.log.add("✓ Bước 4: Đã tạo hồ sơ thẻ SRC-000101 (PREPARING)");
        for (int i = 0; i < Math.min(step, 10); i++) d.stepper.setStatus(i, IssueStepper.Status.DONE);
        if (step < 10 && step > 0 && step != 1 && step != 4) d.stepper.setStatus(step, IssueStepper.Status.RUNNING);
        d.cur = step;
        if (step == 0) {
            d.residentLabel = null;
            d.renderStep(0);
            try {
                for (ResidentLookup r : d.residents.eligibleForCard(null, 50)) d.resModel.addElement(r);
                if (!d.resModel.isEmpty()) d.resList.setSelectedIndex(0);
            } catch (RuntimeException ignored) { /* không có phiên/DB: để trống */ }
        } else if (step == RESULT) {
            d.done = true;
            // giá trị mẫu, KHÔNG phải bí mật thật
            d.result = new IssueResult(java.util.UUID.randomUUID(), "SRC-000101", java.util.UUID.randomUUID(), "K-03",
                    "9F 2C 41 7A B0 33 E1 5D 08 6C 92 4E A7 11 F3 CB 5A 70 2D 84 19 E6 B2 C0 3F 7D 55 A8 14 9B 60 EE",
                    "CD-0001", "Trần Minh Anh", java.time.LocalDateTime.now(),
                    new InitialSecrets("123456".toCharArray(), "408155739206".toCharArray()),
                    new ResidentAccountService.AccountResult(java.util.UUID.randomUUID(), "cd-0001", "Kq7#mWx2Rb9P".toCharArray(), true, true),
                    java.util.List.of());
            d.renderStep(RESULT);
        } else {
            d.renderStep(step);
            if (step != 1 && step != 4) d.setRunning(running(step));
        }
        d.pack();
        return d;
    }

    private static String running(int i) {
        return switch (i) {
            case 2 -> "Đang chọn applet và đọc thông tin thẻ…";
            case 3 -> "Đang tạo hồ sơ thẻ…";
            case 4 -> "Đang chuẩn bị PIN mặc định và PUK…";
            case 5 -> "Đang nạp khóa Recovery và sinh khóa trong chip (PBKDF2 có thể mất vài giây)…";
            case 6 -> "Đang đăng ký public key và lưu ký quỹ khóa…";
            case 7 -> "Đang ký challenge RSA-PSS và kiểm chữ ký…";
            case 8 -> "Đang ghi thông tin, ảnh lên thẻ và lưu bản sao bản mã…";
            case 9 -> "Đang kích hoạt thẻ và tài khoản cư dân…";
            default -> "Đang xử lý…";
        };
    }

    // ------------------------------------------------------------------ dựng khung
    private void build() {
        JPanel root = new JPanel(new BorderLayout());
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
        titles.add(Theme.label("Cấp phát & cá thể hóa thẻ", Theme.font(17, Font.BOLD), Theme.TEXT));
        titles.add(Box.createVerticalStrut(2));
        titles.add(subtitle);
        header.add(titles, BorderLayout.CENTER);
        JButton close = Buttons.icon("xmark", "Đóng");
        close.addActionListener(e -> attemptClose());
        JPanel cw = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        cw.setOpaque(false);
        cw.add(close);
        header.add(cw, BorderLayout.EAST);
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

        // thân: stepper | nội dung
        JPanel center = new JPanel(new BorderLayout(24, 0));
        center.setBackground(Theme.SURFACE);
        center.setBorder(BorderFactory.createEmptyBorder(20, 20, 16, 24));
        JPanel left = new JPanel(new BorderLayout());
        left.setOpaque(false);
        left.add(stepper, BorderLayout.NORTH);
        center.add(left, BorderLayout.WEST);

        JPanel right = new JPanel(new BorderLayout(0, 12));
        right.setOpaque(false);
        stepTitle.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 0));
        right.add(stepTitle, BorderLayout.NORTH);
        bodyHolder.setOpaque(false);
        right.add(bodyHolder, BorderLayout.CENTER);
        progress.setIndeterminate(true);
        progress.setPreferredSize(new Dimension(100, 4));
        progress.setVisible(false);
        progressText.setVisible(false);
        logLabel.setFont(Theme.FONT_SMALL);
        logLabel.setForeground(Theme.TEXT_SECONDARY);
        errorHolder.setOpaque(false);
        JPanel south = new JPanel();
        south.setOpaque(false);
        south.setLayout(new BoxLayout(south, BoxLayout.Y_AXIS));
        for (JComponent c : new JComponent[]{progressText, progress, errorHolder, logLabel}) c.setAlignmentX(Component.LEFT_ALIGNMENT);
        progress.setMaximumSize(new Dimension(Integer.MAX_VALUE, 4));
        south.add(progressText);
        south.add(Box.createVerticalStrut(4));
        south.add(progress);
        south.add(Box.createVerticalStrut(8));
        south.add(errorHolder);
        south.add(Box.createVerticalStrut(6));
        south.add(logLabel);
        right.add(south, BorderLayout.SOUTH);
        center.add(right, BorderLayout.CENTER);
        root.add(center, BorderLayout.CENTER);

        // footer
        btnCancel = Buttons.secondary("Hủy quy trình");
        btnBack = Buttons.secondary("Quay lại");
        btnNext = Buttons.primary("Tiếp tục");
        btnCancel.addActionListener(e -> attemptClose());
        btnBack.addActionListener(e -> goBack());
        btnNext.addActionListener(e -> onPrimary());
        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        footer.setBackground(Theme.BG);
        footer.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.BORDER),
                BorderFactory.createEmptyBorder(12, 20, 12, 20)));
        footer.add(btnCancel);
        footer.add(btnBack);
        footer.add(btnNext);
        root.add(footer, BorderLayout.SOUTH);

        setContentPane(root);
        root.setPreferredSize(new Dimension(900, 590));
        getRootPane().setDefaultButton(btnNext);
        getRootPane().registerKeyboardAction(e -> attemptClose(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW);
        updateSubtitle();
    }

    private void updateSubtitle() {
        subtitle.setText("FR-06" + (residentLabel == null ? "" : " • Cư dân: " + residentLabel));
    }

    // ------------------------------------------------------------------ dựng nội dung từng bước
    private String cardNumber() {
        if (session != null && session.cardNumber() != null) return session.cardNumber();
        return previewCard;
    }

    private String keyLabel() {
        if (session != null && session.keyLabel() != null) return session.keyLabel();
        return previewKey;
    }

    private void renderStep(int i) {
        cur = i;
        simButtons = new ArrayList<>();
        stateChip = null;
        stepper.setCurrent(i);
        stepTitle.setText(i >= RESULT ? "Hoàn tất cấp thẻ" : "Bước " + (i + 1) + ": " + TITLES[i]);
        wipeSecretsIfLeaving(i);
        bodyHolder.removeAll();
        if (i >= RESULT) {
            JScrollPane sp = new JScrollPane(buildBody(i), ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
            sp.setBorder(BorderFactory.createEmptyBorder());
            sp.setOpaque(false);
            sp.getViewport().setOpaque(false);
            sp.getVerticalScrollBar().setUnitIncrement(16);
            bodyHolder.add(sp, BorderLayout.CENTER);
        } else {
            bodyHolder.add(buildBody(i), BorderLayout.NORTH);
        }
        setRunning(null);
        refreshLog();
        updateButtons();
        bodyHolder.revalidate();
        bodyHolder.repaint();
        updateSubtitle();
    }

    private void wipeSecretsIfLeaving(int next) {
        if (next != RESULT && secretBox != null) { secretBox.wipe(); secretBox = null; }
    }

    private JComponent buildBody(int i) {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        switch (i) {
            case 0 -> buildPickResident(p);
            case 1 -> buildConnect(p);
            case 2 -> {
                banner(p, Theme.Tone.INFO, "Chọn applet theo AID và đọc thông tin thẻ. Thẻ phải ở trạng thái BLANK (chưa cá thể hóa).");
                field(p, "AID applet", PublicKeys.format(Apdu.AID), true);
                if (!previewMode) addSimControls(p);
            }
            case 3 -> {
                banner(p, Theme.Tone.INFO, "Tạo hồ sơ thẻ ở trạng thái PREPARING trong cơ sở dữ liệu; số thẻ do hệ thống cấp.");
                field(p, "Số thẻ", cardNumber() == null ? "(hệ thống sẽ cấp ở bước này)" : cardNumber(), false);
            }
            case 4 -> buildSecrets(p);
            case 5 -> {
                banner(p, Theme.Tone.INFO, "Nạp khóa công khai Recovery của tổ chức vào thẻ, rồi thẻ tự sinh khóa RSA xác thực, Master Key và khóa dữ liệu; khóa riêng RSA "
                        + "được mã hóa bằng Master Key (chỉ dùng được sau khi nhập PIN). Khóa riêng RSA và các khóa mã hóa KHÔNG bao giờ rời khỏi thẻ.");
                field(p, "Số thẻ", cardNumber(), false);
                banner(p, Theme.Tone.WARNING, "Nếu lỗi cá thể hóa, thẻ được đánh dấu PERSONALIZATION_FAILED và không được kích hoạt. "
                        + "Chưa có khóa Recovery đang hoạt động thì không cấp được thẻ (Quản trị viên tạo ở mục Khôi phục thẻ).");
            }
            case 6 -> {
                banner(p, Theme.Tone.INFO, "Đọc public key, fingerprint và bản mã khóa (ký quỹ W_recovery) từ thẻ, đối chiếu rồi lưu vào hệ thống "
                        + "(khóa REGISTERED + ký quỹ ACTIVE).");
                field(p, "Số thẻ", cardNumber(), false);
                field(p, "key_id", keyLabel() == null ? "(chờ đăng ký)" : keyLabel(), false);
            }
            case 7 -> {
                banner(p, Theme.Tone.INFO, "Nhập PIN mặc định để thẻ mở khóa riêng RSA, kích hoạt thẻ trên chip rồi thẻ ký một challenge ngẫu nhiên dùng một lần bằng RSA-PSS; "
                        + "chữ ký được kiểm bằng public key đã đăng ký. Bước này chứng minh THẺ nắm khóa riêng.");
                field(p, "Số thẻ", cardNumber(), false);
                field(p, "key_id", keyLabel(), false);
            }
            case 8 -> {
                banner(p, Theme.Tone.INFO, "Ghi thông tin cư dân và ảnh chân dung lên thẻ (mã hóa AES-256-GCM trong chip) và lưu bản sao BẢN MÃ ở hệ thống để "
                        + "khôi phục khi mất thẻ. Thẻ cho ghi dữ liệu bằng phiên PIN mặc định (đã mở ở bước trước) nhưng chặn đọc cho tới khi cư dân đổi PIN.");
                field(p, "Số thẻ", cardNumber(), false);
            }
            case 9 -> {
                banner(p, Theme.Tone.INFO, "Ghi nhận kích hoạt: thẻ và khóa chuyển sang ACTIVE, tạo/cấp quyền tài khoản RESIDENT cho cư dân (mật khẩu tạm), ghi audit.");
                field(p, "Số thẻ", cardNumber(), false);
                field(p, "key_id", keyLabel(), false);
            }
            default -> buildResult(p);
        }
        return p;
    }

    private void banner(JPanel p, Theme.Tone tone, String text) {
        Banner b = new Banner(tone, text, 410);
        b.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(b);
        p.add(Box.createVerticalStrut(12));
    }

    private void field(JPanel p, String label, String value, boolean mono) {
        JTextField t = new JTextField(value == null ? "" : value);
        t.setEditable(false);
        t.setFocusable(false);
        t.setForeground(Theme.TEXT_SECONDARY);
        t.setBackground(Theme.BG);
        if (mono) t.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        t.setPreferredSize(new Dimension(300, Theme.CONTROL_HEIGHT));
        FormField f = new FormField(label, t);
        f.setAlignmentX(Component.LEFT_ALIGNMENT);
        f.setMaximumSize(new Dimension(360, 80));
        p.add(f);
        p.add(Box.createVerticalStrut(10));
    }

    // ---- bước 1
    private void buildPickResident(JPanel p) {
        banner(p, Theme.Tone.INFO, "Chọn cư dân cần cấp thẻ. Chỉ hiển thị cư dân đang ACTIVE và chưa có thẻ còn hiệu lực.");
        resSearch = new JTextField();
        resSearch.putClientProperty("JTextField.placeholderText", "Tìm theo mã, họ tên hoặc căn hộ…");
        resSearch.putClientProperty("JTextField.leadingIcon", Icons.get("magnifying-glass", 14, Theme.TEXT_DISABLED));
        resSearch.putClientProperty("JTextField.showClearButton", true);
        resSearch.setPreferredSize(new Dimension(400, Theme.CONTROL_HEIGHT));
        FormField f = new FormField("Cư dân", resSearch);
        f.setAlignmentX(Component.LEFT_ALIGNMENT);
        f.setMaximumSize(new Dimension(520, 80));
        p.add(f);
        p.add(Box.createVerticalStrut(8));
        resModel = new DefaultListModel<>();
        resList = new JList<>(resModel);
        resList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        resList.setFixedCellHeight(34);
        resList.setCellRenderer((list, v, idx, sel, foc) -> {
            JLabel l = new JLabel(v.label());
            l.setOpaque(true);
            l.setFont(Theme.FONT_LABEL);
            l.setBorder(BorderFactory.createEmptyBorder(0, 12, 0, 12));
            l.setBackground(sel ? Theme.TABLE_SELECTION : Theme.SURFACE);
            l.setForeground(Theme.TEXT);
            return l;
        });
        resList.addListSelectionListener(e -> { if (!e.getValueIsAdjusting()) updateButtons(); });
        resList.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) { if (e.getClickCount() == 2 && resList.getSelectedValue() != null) onPrimary(); }
        });
        JScrollPane sp = new JScrollPane(resList);
        sp.setBorder(BorderFactory.createLineBorder(Theme.BORDER));
        sp.setAlignmentX(Component.LEFT_ALIGNMENT);
        sp.setPreferredSize(new Dimension(520, 200));
        sp.setMaximumSize(new Dimension(520, 200));
        p.add(sp);
        resDebounce = new javax.swing.Timer(300, e -> loadResidents());
        resDebounce.setRepeats(false);
        resSearch.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { resDebounce.restart(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { resDebounce.restart(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { resDebounce.restart(); }
        });
        if (!previewMode) loadResidents();
    }

    private void loadResidents() {
        String q = resSearch == null ? null : resSearch.getText().trim();
        Async.run(() -> residents.eligibleForCard(q, 50), items -> {
            if (cur != 0 || resModel == null) return;
            ResidentLookup keep = resList.getSelectedValue();
            resModel.clear();
            for (ResidentLookup r : items) resModel.addElement(r);
            if (keep != null) for (int i = 0; i < resModel.size(); i++) if (resModel.get(i).id().equals(keep.id())) resList.setSelectedIndex(i);
            if (items.isEmpty()) showInfoLine("Không có cư dân nào đủ điều kiện cấp thẻ với từ khóa này.");
            else hideError();
            updateButtons();
        }, e -> showError(e.userMessage()));
    }

    // ---- bước 2
    private void buildConnect(JPanel p) {
        banner(p, Theme.Tone.INFO, "Đặt thẻ TRỐNG (chưa cá thể hóa) vào đầu đọc, sau đó bấm Tiếp tục để kết nối.");
        field(p, "Đầu đọc", CardManager.get().selectedReader() == null ? "(chưa chọn reader)" : CardManager.get().selectedReader(), false);
        JLabel l = Theme.label("Trạng thái", Theme.FONT_LABEL, Theme.TEXT);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        l.setBorder(BorderFactory.createEmptyBorder(0, 0, 6, 0));
        p.add(l);
        stateChip = new ReaderChip();
        JPanel chipRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        chipRow.setOpaque(false);
        chipRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        chipRow.add(stateChip);
        p.add(chipRow);
        onCardState(CardManager.get().state());
        addSimControls(p);
    }

    /** Điều khiển thẻ ảo (chỉ khi đang chọn reader ảo): để đổi thẻ khi bước 2/3 báo lỗi. */
    private void addSimControls(JPanel p) {
        if (!CardManager.SIMULATOR_READER.equals(CardManager.get().selectedReader())) return;
        p.add(Box.createVerticalStrut(14));
        JPanel sim = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        sim.setOpaque(false);
        sim.setAlignmentX(Component.LEFT_ALIGNMENT);
        sim.add(Theme.label("Thẻ ảo:", Theme.FONT_LABEL, Theme.TEXT_SECONDARY));
        sim.add(simBtn("Đưa thẻ trắng vào", "sim-card", () -> CardManager.get().simulator().insertBlankCard()));
        sim.add(simBtn("Rút thẻ", "arrow-right-from-bracket", () -> CardManager.get().simulator().removeCard()));
        p.add(sim);
    }

    private JButton simBtn(String text, String icon, Runnable r) {
        JButton b = Buttons.secondary(text, icon);
        b.addActionListener(e -> Async.runVoid(r, () -> onCardState(CardManager.get().state()), err -> Dialogs.error(this, err)));
        simButtons.add(b);
        return b;
    }

    private void onCardState(CardState s) {
        if (stateChip != null && cur == 1) {
            stateChip.setStatus(ReaderChip.toneOf(s), s.name());
            stateChip.setToolTipText(s.label());
        }
    }

    // ---- bước 5 (PUK)
    private void buildSecrets(JPanel p) {
        banner(p, Theme.Tone.INFO, "Thẻ được cấp với PIN MẶC ĐỊNH do ban quản lý cấu hình (hằng số công khai) — nhân viên không chọn PIN cho cư dân. "
                + "Cư dân đăng nhập tài khoản RESIDENT và BẮT BUỘC đổi PIN ở lần đăng nhập đầu; tới lúc đó thẻ không dùng được cho giao dịch "
                + "và không đọc được dữ liệu.");
        banner(p, Theme.Tone.WARNING, "Chọn cách đặt PUK (mã mở khóa PIN do Ban quản lý giữ, 5 lần thử). PUK chỉ hiển thị MỘT lần ở bước hoàn tất.");
        rbRandom = new JRadioButton("Sinh ngẫu nhiên 12 chữ số (khuyến nghị)", true);
        rbCustom = new JRadioButton("Tự nhập PUK (8–16 chữ số)");
        ButtonGroup bg = new ButtonGroup();
        for (JRadioButton rb : new JRadioButton[]{rbRandom, rbCustom}) {
            rb.setOpaque(false);
            rb.setFont(Theme.FONT_LABEL);
            rb.setAlignmentX(Component.LEFT_ALIGNMENT);
            bg.add(rb);
            p.add(rb);
        }
        p.add(Box.createVerticalStrut(10));
        customFields = new JPanel(new GridLayout(1, 2, 14, 0));
        customFields.setOpaque(false);
        customFields.setAlignmentX(Component.LEFT_ALIGNMENT);
        customFields.setMaximumSize(new Dimension(520, 90));
        secPuk = new JPasswordField();
        secPukConfirm = new JPasswordField();
        String[] labels = {"PUK (8–16 chữ số)", "Nhập lại PUK"};
        String[] holders = {"8–16 chữ số", "Nhập lại PUK"};
        JPasswordField[] pf = {secPuk, secPukConfirm};
        FormField[] ff = new FormField[2];
        for (int i = 0; i < 2; i++) {
            pf[i].putClientProperty("JPasswordField.showRevealButton", true);
            pf[i].putClientProperty("JTextField.placeholderText", holders[i]);
            pf[i].setPreferredSize(new Dimension(220, Theme.CONTROL_HEIGHT));
            ff[i] = new FormField(labels[i], pf[i]);
            customFields.add(ff[i]);
        }
        secPukField = ff[0];
        secPukConfirmField = ff[1];
        customFields.setVisible(false);
        p.add(customFields);
        java.awt.event.ActionListener toggle = e -> {
            customFields.setVisible(rbCustom.isSelected());
            if (rbCustom.isSelected()) secPuk.requestFocusInWindow();
            Window w = SwingUtilities.getWindowAncestor(customFields);
            if (w != null) w.pack();
        };
        rbRandom.addActionListener(toggle);
        rbCustom.addActionListener(toggle);
    }

    /** Rút gọn thông báo của PinPolicy cho vừa chiều rộng ô nhập. */
    private static String brief(String m) {
        return m == null ? null : m.replace(": không dùng dãy số lặp hoặc liên tiếp.", " (dãy lặp/liên tiếp)");
    }

    /** Bước 5: kiểm PUK tự nhập (nếu có) rồi gọi service; xong chạy tiếp các bước 6–10. PUK không hiển thị ở đây (xem bước hoàn tất). */
    private void doPrepareSecrets() {
        char[] cu = null;
        if (rbCustom != null && rbCustom.isSelected()) {
            char[] c = secPuk.getPassword(), d = secPukConfirm.getPassword();
            secPukField.clearError(); secPukConfirmField.clearError();
            boolean bad = false;
            try {
                try { PinPolicy.validatePuk(c); } catch (AppException e) { secPukField.setError(brief(e.getMessage())); bad = true; }
                if (!bad && !Arrays.equals(c, d)) { secPukConfirmField.setError("PUK nhập lại không khớp"); bad = true; }
            } finally {
                Arrays.fill(d, '\0');
                if (bad) Arrays.fill(c, '\0');
            }
            if (bad) return;
            secPuk.setText(""); secPukConfirm.setText("");
            cu = c;
        }
        final char[] fu = cu;
        runStep(4, running(4), () -> {
            try {
                InitialSecrets sec = session.prepareInitialSecrets(fu);
                sec.wipe();   // bản sao này không dùng: bí mật hiển thị một lần ở IssueResult cuối quy trình
                return null;
            } finally {
                if (fu != null) Arrays.fill(fu, '\0');
            }
        }, res -> {
            note("✓ Bước 5: PIN mặc định + PUK " + (fu == null ? "ngẫu nhiên 12 số" : "nhập tay") + " đã sẵn sàng (PUK hiển thị ở bước cuối)");
            runChain(5);
        });
    }

    /** Xuất ra file CHỈ PUK và thông tin tài khoản cư dân (PIN mặc định là hằng số công khai nên không ghi như bí mật). */
    private void exportSecrets() {
        if (secretBox == null || secretBox.isWiped() || result == null) return;
        String number = result.cardNumber();
        char[] puk = secretBox.copyOf(0);
        char[] user = result.account() == null ? null : result.account().username().toCharArray();
        char[] tmp = secretBox.copyOf(2);
        boolean ok = SecretExport.export(this, "Xuất PUK và tài khoản cư dân ra file", "PUK-TaiKhoan_" + number + ".txt",
                "SMART RESIDENT CARD - PUK VÀ TÀI KHOẢN CƯ DÂN",
                new String[]{"Số thẻ", "Cư dân", "PUK", "Tài khoản", "Mật khẩu tạm"},
                new char[][]{number.toCharArray(), (result.residentName() + " (" + result.residentCode() + ")").toCharArray(), puk, user, tmp},
                "LƯU Ý: PUK dùng để mở khóa PIN - giao cho Ban quản lý giữ.",
                "Mật khẩu tạm chỉ dùng một lần: cư dân phải đổi ngay khi đăng nhập lần đầu.",
                "Thẻ được cấp với PIN mặc định (công khai); cư dân phải đổi PIN ở lần đăng nhập đầu - PIN không được ghi trong file này.",
                "File chứa thông tin mật dạng chữ rõ: cất nơi an toàn và xóa file ngay sau khi đã lưu vào nơi bảo mật.");
        if (ok && !previewMode && session != null) {
            Async.runVoid(() -> session.auditSecretsExported(), () -> { }, e -> { /* audit lỗi không chặn người dùng */ });
        }
    }

    // ---- kết quả
    private void buildResult(JPanel p) {
        JPanel head = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 0));
        head.setOpaque(false);
        head.setAlignmentX(Component.LEFT_ALIGNMENT);
        head.add(new JLabel(Icons.get("circle-check", 36, Theme.SUCCESS)));
        head.add(Theme.label("Cấp thẻ thành công — thẻ đã ở trạng thái ACTIVE", Theme.font(15, Font.BOLD), Theme.TEXT));
        p.add(head);
        p.add(Box.createVerticalStrut(10));
        IssueResult r = result;
        if (r == null) return;
        banner(p, Theme.Tone.WARNING, "Ghi lại ngay PUK" + (r.account() != null && r.account().temporaryPassword() != null ? " và mật khẩu tạm" : "")
                + " bên dưới: chỉ hiển thị MỘT lần, không được lưu và sẽ bị xóa khi bấm \"Đã ghi lại — Đóng\".");
        ResidentAccountService.AccountResult acc = r.account();
        boolean hasTemp = acc != null && acc.temporaryPassword() != null;
        if (r.secrets() != null) {
            if (acc != null) {
                char[] none = "(giữ nguyên mật khẩu cũ)".toCharArray();
                secretBox = new IssueSecretBox(new String[]{"PUK (mã mở khóa PIN)", "Tài khoản cư dân", "Mật khẩu tạm"},
                        new char[][]{r.secrets().puk(), acc.username().toCharArray(), hasTemp ? acc.temporaryPassword() : none},
                        new boolean[]{false, true, !hasTemp});
            } else {
                secretBox = new IssueSecretBox(new String[]{"PUK (mã mở khóa PIN)"}, new char[][]{r.secrets().puk()}, null);
            }
            secretBox.setAlignmentX(Component.LEFT_ALIGNMENT);
            p.add(secretBox);
            p.add(Box.createVerticalStrut(8));
            JButton export = Buttons.secondary("Xuất file PUK và tài khoản (.txt)", "file-export");
            export.addActionListener(e -> exportSecrets());
            JPanel ex = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            ex.setOpaque(false);
            ex.setAlignmentX(Component.LEFT_ALIGNMENT);
            ex.add(export);
            p.add(ex);
            p.add(Box.createVerticalStrut(4));
            p.add(RecoveryDialogs.wrapped("File xuất ra chỉ chứa PUK và thông tin tài khoản dạng chữ rõ (cất nơi an toàn, xóa sau khi dùng). "
                    + "Không có PIN trong file: PIN mặc định là hằng số công khai. Việc xuất file được ghi audit (không ghi giá trị).", 440));
        } else if (acc != null) {
            banner(p, Theme.Tone.DANGER, "Không còn PUK để hiển thị (đã bị xóa). Hãy kiểm tra với quản trị viên.");
        }
        if (acc == null) {
            banner(p, Theme.Tone.WARNING, "Chưa tạo/gán được tài khoản RESIDENT cho cư dân nên cư dân chưa đăng nhập đổi PIN được. "
                    + "Dùng màn Người dùng & phân quyền hoặc cấp lại thẻ để tạo tài khoản.");
        } else {
            JPanel box = new JPanel();
            box.setOpaque(false);
            box.setLayout(new BoxLayout(box, BoxLayout.Y_AXIS));
            box.setAlignmentX(Component.LEFT_ALIGNMENT);
            box.setBorder(BorderFactory.createEmptyBorder(10, 0, 0, 0));
            p.add(box);
            Banner b = new Banner(Theme.Tone.INFO, "Thẻ được cấp với PIN mặc định (công khai). Cư dân đăng nhập bằng tài khoản trên"
                    + (hasTemp ? ", đổi mật khẩu tạm" : "") + ", rồi vào \"Thẻ của tôi\" để đổi PIN. Tới khi đổi PIN, thẻ bị chặn đọc dữ liệu và "
                    + "ký giao dịch.", 440);
            b.setAlignmentX(Component.LEFT_ALIGNMENT);
            box.add(b);
        }
        p.add(Box.createVerticalStrut(12));
        resultRow(p, "Số thẻ", r.cardNumber(), false);
        resultRow(p, "Cư dân", r.residentName() + " (" + r.residentCode() + ")", false);
        resultRow(p, "key_id", (r.keyLabel() == null ? "" : r.keyLabel() + "  •  ") + CardUi.shortId(r.keyId()) + "…", false);
        resultRow(p, "Fingerprint SHA-256 (public key)", r.fingerprint(), true);
        resultRow(p, "Kích hoạt lúc", CardUi.dateTime(r.activatedAt()), false);

        for (String w : r.warnings()) {
            p.add(Box.createVerticalStrut(8));
            Banner wb = new Banner(Theme.Tone.WARNING, w, 440);
            wb.setAlignmentX(Component.LEFT_ALIGNMENT);
            p.add(wb);
        }
    }

    private void resultRow(JPanel p, String label, String value, boolean mono) {
        p.add(CardUi.fieldLabel(label));
        p.add(mono ? CardUi.mono(value, 380) : CardUi.fieldValue(value, 380));
    }

    // ------------------------------------------------------------------ điều khiển
    private void updateButtons() {
        boolean closeOnly = done || fatal;
        btnCancel.setVisible(!closeOnly);
        btnBack.setVisible(!closeOnly && cur == 1 && !fromReissue);
        btnCancel.setEnabled(!busy);
        btnBack.setEnabled(!busy);
        String text = closeOnly ? (done ? "Đã ghi lại — Đóng" : "Đóng") : failedAt >= 0 ? "Thử lại" : cur == 4 ? "Tạo PUK và tiếp tục" : "Tiếp tục";
        btnNext.setText(text);
        boolean ok = !busy;
        if (!closeOnly && cur == 0 && failedAt < 0) ok = ok && resList != null && resList.getSelectedValue() != null;
        btnNext.setEnabled(ok);
        for (JButton b : simButtons) b.setEnabled(!busy);
        if (resSearch != null && cur == 0) { resSearch.setEnabled(!busy); resList.setEnabled(!busy); }
        if (secPuk != null && cur == 4) { secPuk.setEnabled(!busy); secPukConfirm.setEnabled(!busy); rbRandom.setEnabled(!busy); rbCustom.setEnabled(!busy); }
    }

    private void setRunning(String text) {
        progress.setVisible(text != null);
        progressText.setVisible(text != null);
        progressText.setText(text == null ? " " : text);
    }

    private void showError(String message) {
        errorHolder.removeAll();
        Banner b = new Banner(Theme.Tone.DANGER, message, 420);
        errorHolder.add(b, BorderLayout.CENTER);
        errorHolder.revalidate();
        errorHolder.repaint();
    }

    private void showInfoLine(String message) {
        errorHolder.removeAll();
        errorHolder.add(new Banner(Theme.Tone.WARNING, message, 420), BorderLayout.CENTER);
        errorHolder.revalidate();
        errorHolder.repaint();
    }

    private void hideError() {
        errorHolder.removeAll();
        errorHolder.revalidate();
        errorHolder.repaint();
    }

    private void note(String line) {
        log.add(line);
        refreshLog();
    }

    private void refreshLog() {
        int from = Math.max(0, log.size() - 3);
        StringBuilder sb = new StringBuilder("<html>");
        for (int i = from; i < log.size(); i++) sb.append(Html.esc(log.get(i))).append("<br>");
        logLabel.setText(log.isEmpty() ? " " : sb.append("</html>").toString());
    }

    private void setBusy(boolean b) { busy = b; updateButtons(); }

    // ---- nút chính
    private void onPrimary() {
        if (busy) return;
        if (done || fatal) { dispose(); return; }
        int f = failedAt;
        failedAt = -1;
        hideError();
        if (f >= 0) {
            if (f == 0) doBegin();
            else if (f == 4) doPrepareSecrets();
            else runChain(f);
            return;
        }
        switch (cur) {
            case 0 -> doBegin();
            case 1 -> runChain(1);
            case 4 -> doPrepareSecrets();
            default -> { }
        }
    }

    private void goBack() {
        if (busy || cur != 1 || fromReissue) return;
        session = null;
        residentLabel = null;
        failedAt = -1;
        hideError();
        stepper.setStatus(0, IssueStepper.Status.PENDING);
        renderStep(0);
    }

    // ---- bước 1
    private void doBegin() {
        ResidentLookup r = resList == null ? null : resList.getSelectedValue();
        if (r == null) return;
        setBusy(true);
        setRunning("Đang kiểm tra điều kiện cấp thẻ…");
        stepper.setStatus(0, IssueStepper.Status.RUNNING);
        Async.run(() -> service.begin(r.id()), s -> {
            session = s;
            residentLabel = r.fullName() + " (" + r.code() + ")";
            stepper.setStatus(0, IssueStepper.Status.DONE);
            note("✓ Bước 1: Cư dân " + residentLabel + " đủ điều kiện");
            busy = false;
            renderStep(1);
        }, e -> fail(0, e));
    }

    // ---- chuỗi bước tự động
    private void runChain(int i) {
        switch (i) {
            case 1 -> runStep(1, "Đang kết nối đầu đọc và thẻ…", () -> session.connectCard(),
                    res -> { note("✓ Bước 2: Đã kết nối reader " + res); runChain(2); });
            case 2 -> runStep(2, running(2), () -> session.confirmApplet(), res -> {
                CardInfo ci = (CardInfo) res;
                note("✓ Bước 3: Applet v" + ci.appletVersion() + ", thẻ " + ci.stateName() + ", PIN " + ci.pinTriesLeft() + " lần, PUK " + ci.pukTriesLeft() + " lần");
                runChain(3);
            });
            case 3 -> runStep(3, running(3), () -> session.createRecord(), res -> {
                note("✓ Bước 4: Đã tạo hồ sơ thẻ " + res + " (PREPARING)");
                busy = false;
                renderStep(4);   // dừng: nhân viên chọn PUK ngẫu nhiên hoặc tự nhập
            });
            case 5 -> runStep(5, running(5), () -> { session.generateKey(); return null; }, res -> {
                note("✓ Bước 6: Đã nạp khóa Recovery, chip sinh khóa RSA-2048 + Master Key + khóa dữ liệu");
                runChain(6);
            });
            case 6 -> runStep(6, running(6), () -> session.registerPublicKey(), res -> {
                PublicKeyInfo k = (PublicKeyInfo) res;
                note("✓ Bước 7: Đã đăng ký public key " + k.keyLabel() + " và lưu ký quỹ khóa");
                runChain(7);
            });
            case 7 -> runStep(7, running(7), () -> { session.verifyKeyOwnership(); return null; }, res -> {
                note("✓ Bước 8: PIN mặc định mở khóa riêng RSA, chữ ký challenge RSA-PSS hợp lệ");
                runChain(8);
            });
            case 8 -> runStep(8, running(8), () -> session.writeCardData(), res -> {
                DataWriteResult w = (DataWriteResult) res;
                note("✓ Bước 9: Đã ghi thông tin" + (w.photoWritten() ? " + ảnh" : "") + " lên thẻ"
                        + (w.backupSaved() ? ", đã lưu bản sao bản mã" : ""));
                runChain(9);
            });
            case 9 -> runStep(9, running(9), () -> session.activate(), res -> finishSuccess((IssueResult) res));
            default -> { }
        }
    }

    /** Chạy một bước: Stepper hiện "đang chạy", Async, rồi onOk (EDT). Lỗi -> {@link #fail}. */
    private void runStep(int i, String runningText, Callable<Object> work, Consumer<Object> onOk) {
        failedAt = -1;
        hideError();
        busy = true;
        if (cur != i) renderStep(i);
        stepper.setStatus(i, IssueStepper.Status.RUNNING);
        setRunning(runningText);
        updateButtons();
        Async.run(work, res -> {
            stepper.setStatus(i, IssueStepper.Status.DONE);
            onOk.accept(res);   // bước kế tiếp tự đặt lại busy; điểm dừng đặt busy=false
        }, e -> fail(i, e));
    }

    private void fail(int i, AppException e) {
        busy = false;
        setRunning(null);
        boolean dead = session != null && session.state() != IssueSession.State.IN_PROGRESS;
        if (dead) {
            fatal = true;
            if (secretBox != null) { secretBox.wipe(); secretBox = null; }
            stepper.setStatus(i, IssueStepper.Status.ERROR);
            String extra = session.failureMessage() == null ? "" : "\n" + session.failureMessage();
            showError(e.userMessage() + extra + "\nPhiên cấp thẻ đã kết thúc (thẻ được đánh dấu PERSONALIZATION_FAILED nếu đã tạo hồ sơ). "
                    + "Hãy đóng và bắt đầu lại với thẻ trống.");
        } else {
            failedAt = i;
            stepper.setStatus(i, IssueStepper.Status.PENDING);
            showError(withHint(e));
        }
        updateButtons();
    }

    /** Lỗi thiếu khóa Recovery / cấu hình KDF: thêm hướng dẫn hành động cụ thể cho nhân viên. */
    private static String withHint(AppException e) {
        String m = e.userMessage();
        String low = e.getMessage() == null ? "" : e.getMessage().toLowerCase();
        if (e.code() == ErrorCode.INVALID_STATE && low.contains("recovery")) {
            m += "\nCách xử lý: đăng nhập tài khoản ADMIN → mục \"Khôi phục thẻ\" → tab \"Khóa Recovery\" → \"Tạo khóa Recovery đầu tiên\""
                    + (Guard.can(Permission.RECOVERY_KEY_MANAGE) ? " (bạn có quyền này)." : ", rồi quay lại bấm Thử lại.");
        } else if (e.code() == ErrorCode.INVALID_STATE && low.contains("kdf")) {
            m += "\nCách xử lý: Quản trị viên chỉnh card.kdf_iterations trong màn Cấu hình (không hạ ngưỡng tối thiểu để chạy demo).";
        }
        return m;
    }

    private void finishSuccess(IssueResult r) {
        result = r;
        done = true;
        busy = false;
        for (int i = 0; i < 10; i++) stepper.setStatus(i, IssueStepper.Status.DONE);
        note("✓ Bước 10: Thẻ " + r.cardNumber() + " đã ACTIVE");
        renderStep(RESULT);
        try { onSuccess.accept(r); } catch (RuntimeException ignored) { /* callback của màn hình không được làm hỏng wizard */ }
    }

    // ------------------------------------------------------------------ đóng / hủy
    private void attemptClose() {
        if (busy) return;
        if (done || fatal || previewMode || session == null) { dispose(); return; }
        boolean hasRecord = session.cardNumber() != null;
        boolean ok = hasRecord
                ? Dialogs.confirm(this, "Hủy quy trình cấp thẻ",
                "Hủy cấp thẻ " + session.cardNumber() + "? Hồ sơ thẻ sẽ bị đánh dấu PERSONALIZATION_FAILED, khóa đã đăng ký bị thu hồi "
                        + "và chip (nếu đã cá thể hóa) sẽ bị khóa. Thao tác này không hoàn tác.", true, "Hủy quy trình", "Tiếp tục cấp thẻ")
                : Dialogs.confirm(this, "Thoát quy trình cấp thẻ", "Thoát quy trình cấp thẻ? Chưa có dữ liệu nào được ghi.", false,
                "Thoát", "Ở lại");
        if (!ok) return;
        setBusy(true);
        setRunning("Đang hủy phiên cấp thẻ…");
        Async.runVoid(() -> session.cancel("Nhân viên hủy quy trình cấp thẻ"), () -> { setBusy(false); dispose(); }, e -> {
            setBusy(false);
            setRunning(null);
            Dialogs.error(this, e);
            dispose();
        });
    }

    @Override public void dispose() {
        if (secretBox != null) { secretBox.wipe(); secretBox = null; }
        if (secPuk != null) { secPuk.setText(""); secPukConfirm.setText(""); }
        if (result != null && !previewMode) result.wipe();   // PUK + mật khẩu tạm không được nằm lại trong bộ nhớ
        if (!previewMode) CardManager.get().removeListener(cardListener);
        super.dispose();
    }
}
