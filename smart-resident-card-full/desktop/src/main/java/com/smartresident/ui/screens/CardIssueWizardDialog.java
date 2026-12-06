package com.smartresident.ui.screens;

import com.smartresident.card.Apdu;
import com.smartresident.card.CardInfo;
import com.smartresident.card.CardManager;
import com.smartresident.card.CardState;
import com.smartresident.card.CardStateListener;
import com.smartresident.cards.model.InitialSecrets;
import com.smartresident.cards.model.IssueResult;
import com.smartresident.cards.model.PublicKeyInfo;
import com.smartresident.cards.service.CardIssueService;
import com.smartresident.cards.service.IssueSession;
import com.smartresident.cards.service.PinPolicy;
import com.smartresident.crypto.PublicKeys;
import com.smartresident.error.AppException;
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
 * Wizard "Cấp phát &amp; cá thể hóa thẻ" (FR-06, 10 bước, Figma): Stepper dọc bên trái, nội dung bước bên phải, chân trang
 * [Hủy quy trình] [Quay lại] [Tiếp tục]. Điều phối {@link IssueSession}: mọi lệnh thẻ/DB chạy trong {@link Async}.
 *
 * <p>Điểm dừng chờ người dùng: bước 1 (chọn cư dân), bước 2 (đặt thẻ trống), bước 5 (ghi lại PIN/PUK — hiển thị MỘT lần rồi xóa),
 * bước 8 (cư dân nhập PIN mới). Các bước còn lại chạy nối tiếp tự động, mỗi bước hiện tiến trình và trạng thái trên Stepper.
 * Lỗi tạm thời (không có thẻ/reader...) giữ nguyên bước và đổi nút thành "Thử lại"; lỗi chết (phiên FAILED) khóa wizard,
 * chỉ còn "Đóng". Không đóng được giữa chừng nếu chưa xác nhận hủy (nút X/Esc cũng hỏi).
 */
public class CardIssueWizardDialog extends JDialog {
    private static final String[] LABELS = {
            "1. Chọn cư dân", "2. Kết nối thẻ trống", "3. Xác nhận applet/AID", "4. Khởi tạo card_id / card_number",
            "5. PIN ban đầu", "6. Sinh cặp khóa trên thẻ", "7. Đăng ký public key", "8. Đổi PIN lần đầu",
            "9. Challenge xác minh", "10. Kích hoạt thẻ"};
    private static final String[] TITLES = {
            "Chọn cư dân", "Kết nối thẻ trống", "Xác nhận applet/AID", "Khởi tạo card_id / card_number", "PIN ban đầu",
            "Sinh cặp khóa trên thẻ", "Đăng ký public key", "Đổi PIN lần đầu", "Challenge xác minh", "Kích hoạt thẻ"};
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
    private JPanel choicePanel, revealPanel, customFields;
    private JRadioButton rbRandom, rbCustom;
    private JPasswordField secPin, secPinConfirm, secPuk, secPukConfirm;
    private FormField secPinField, secPinConfirmField, secPukField, secPukConfirmField;
    private JPasswordField pinNew, pinConfirm;
    private FormField pinNewField, pinConfirmField;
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
        d.log.add("✓ Bước 3: Applet v1.0, thẻ BLANK, PIN 3 lần, PUK 5 lần");
        d.log.add("✓ Bước 4: Đã tạo hồ sơ thẻ SRC-000101 (PREPARING)");
        for (int i = 0; i < Math.min(step, 10); i++) d.stepper.setStatus(i, IssueStepper.Status.DONE);
        if (step < 10 && step > 0 && step != 1 && step != 4 && step != 7) d.stepper.setStatus(step, IssueStepper.Status.RUNNING);
        d.cur = step;
        if (step == 0) {
            d.residentLabel = null;
            d.renderStep(0);
            try {
                for (ResidentLookup r : d.residents.eligibleForCard(null, 50)) d.resModel.addElement(r);
                if (!d.resModel.isEmpty()) d.resList.setSelectedIndex(0);
            } catch (RuntimeException ignored) { /* không có phiên/DB: để trống */ }
        } else if (step == 4) {
            d.renderStep(4);
            d.showSecrets("482916".toCharArray(), "73049518".toCharArray());   // giá trị mẫu, không phải bí mật thật
        } else if (step == RESULT) {
            d.done = true;
            d.result = new IssueResult(java.util.UUID.randomUUID(), "SRC-000101", java.util.UUID.randomUUID(), "K-03",
                    "9F 2C 41 7A B0 33 E1 5D 08 6C 92 4E A7 11 F3 CB 5A 70 2D 84 19 E6 B2 C0 3F 7D 55 A8 14 9B 60 EE",
                    "CD-0001", "Trần Minh Anh", java.time.LocalDateTime.now());
            d.renderStep(RESULT);
        } else {
            d.renderStep(step);
            if (step != 1 && step != 7) d.setRunning(running(step));
        }
        d.pack();
        return d;
    }

    private static String running(int i) {
        return switch (i) {
            case 2 -> "Đang chọn applet và đọc thông tin thẻ…";
            case 3 -> "Đang tạo hồ sơ thẻ…";
            case 5 -> "Đang sinh khóa trong chip…";
            case 6 -> "Đang đăng ký public key…";
            case 8 -> "Đang kiểm tra chữ ký challenge…";
            case 9 -> "Đang kích hoạt thẻ…";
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
        bodyHolder.add(buildBody(i), BorderLayout.NORTH);
        setRunning(null);
        refreshLog();
        updateButtons();
        bodyHolder.revalidate();
        bodyHolder.repaint();
        updateSubtitle();
    }

    private void wipeSecretsIfLeaving(int next) {
        if (next != 4 && secretBox != null) { secretBox.wipe(); secretBox = null; }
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
                banner(p, Theme.Tone.INFO, "Đang sinh khóa trong chip... Private key không bao giờ rời khỏi thẻ.");
                field(p, "Số thẻ", cardNumber(), false);
                field(p, "key_id", keyLabel() == null ? "(chờ đăng ký)" : keyLabel(), false);
                banner(p, Theme.Tone.WARNING, "Nếu lỗi sinh khóa, thẻ được đánh dấu PERSONALIZATION_FAILED và không được kích hoạt.");
            }
            case 6 -> {
                banner(p, Theme.Tone.INFO, "Đọc public key và fingerprint từ thẻ, đối chiếu rồi lưu vào hệ thống (trạng thái REGISTERED).");
                field(p, "Số thẻ", cardNumber(), false);
                field(p, "key_id", keyLabel() == null ? "(chờ đăng ký)" : keyLabel(), false);
            }
            case 7 -> buildPinInput(p);
            case 8 -> {
                banner(p, Theme.Tone.INFO, "Kích hoạt thẻ trên chip rồi ký một challenge ngẫu nhiên; chữ ký được kiểm bằng public key đã đăng ký.");
                field(p, "Số thẻ", cardNumber(), false);
                field(p, "key_id", keyLabel(), false);
            }
            case 9 -> {
                banner(p, Theme.Tone.INFO, "Ghi nhận kích hoạt trong hệ thống: thẻ và khóa chuyển sang ACTIVE, ghi audit.");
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

    // ---- bước 5
    private void buildSecrets(JPanel p) {
        // --- pha 1: chọn cách đặt PIN/PUK
        choicePanel = new JPanel();
        choicePanel.setOpaque(false);
        choicePanel.setLayout(new BoxLayout(choicePanel, BoxLayout.Y_AXIS));
        choicePanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        banner(choicePanel, Theme.Tone.INFO, "Chọn cách đặt PIN ban đầu và PUK cho thẻ. PIN ban đầu chỉ dùng một lần "
                + "(cư dân sẽ tự đặt PIN mới ở bước 8); PUK do Ban quản lý giữ để mở khóa PIN khi cần.");
        rbRandom = new JRadioButton("Sinh ngẫu nhiên (khuyến nghị)", true);
        rbCustom = new JRadioButton("Tự nhập PIN và PUK");
        ButtonGroup bg = new ButtonGroup();
        for (JRadioButton rb : new JRadioButton[]{rbRandom, rbCustom}) {
            rb.setOpaque(false);
            rb.setFont(Theme.FONT_LABEL);
            rb.setAlignmentX(Component.LEFT_ALIGNMENT);
            bg.add(rb);
            choicePanel.add(rb);
        }
        choicePanel.add(Box.createVerticalStrut(10));

        customFields = new JPanel(new GridLayout(2, 2, 14, 0));
        customFields.setOpaque(false);
        customFields.setAlignmentX(Component.LEFT_ALIGNMENT);
        customFields.setMaximumSize(new Dimension(520, 170));
        JPasswordField[] pf = new JPasswordField[4];
        String[] labels = {"PIN ban đầu", "Nhập lại PIN", "PUK (8 chữ số)", "Nhập lại PUK"};
        String[] holders = {"6–8 chữ số", "Nhập lại PIN", "8 chữ số", "Nhập lại PUK"};
        FormField[] ff = new FormField[4];
        for (int i = 0; i < 4; i++) {
            pf[i] = new JPasswordField();
            pf[i].putClientProperty("JPasswordField.showRevealButton", true);
            pf[i].putClientProperty("JTextField.placeholderText", holders[i]);
            pf[i].setPreferredSize(new Dimension(220, Theme.CONTROL_HEIGHT));
            ff[i] = new FormField(labels[i], pf[i]);
            customFields.add(ff[i]);
        }
        secPin = pf[0]; secPinConfirm = pf[1]; secPuk = pf[2]; secPukConfirm = pf[3];
        secPinField = ff[0]; secPinConfirmField = ff[1]; secPukField = ff[2]; secPukConfirmField = ff[3];
        customFields.setVisible(false);
        choicePanel.add(customFields);
        java.awt.event.ActionListener toggle = e -> {
            customFields.setVisible(rbCustom.isSelected());
            if (rbCustom.isSelected()) secPin.requestFocusInWindow();
            choicePanel.revalidate();
            Window w = SwingUtilities.getWindowAncestor(choicePanel);
            if (w != null) w.pack();
        };
        rbRandom.addActionListener(toggle);
        rbCustom.addActionListener(toggle);
        p.add(choicePanel);

        // --- pha 2: hiển thị MỘT lần + xuất file
        revealPanel = new JPanel();
        revealPanel.setOpaque(false);
        revealPanel.setLayout(new BoxLayout(revealPanel, BoxLayout.Y_AXIS));
        revealPanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        revealPanel.setVisible(false);
        banner(revealPanel, Theme.Tone.WARNING, "Ghi lại PIN ban đầu và PUK ngay bây giờ. Thông tin này chỉ hiển thị MỘT lần, không được lưu trữ "
                + "và sẽ không hiển thị lại sau khi bấm \"Đã ghi lại\".");
        JComponent holder = new JPanel(new BorderLayout());
        holder.setOpaque(false);
        holder.setAlignmentX(Component.LEFT_ALIGNMENT);
        holder.setMaximumSize(new Dimension(520, 104));
        holder.putClientProperty("src.secretHolder", Boolean.TRUE);
        revealPanel.add(holder);
        revealPanel.add(Box.createVerticalStrut(10));
        JPanel exportRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        exportRow.setOpaque(false);
        exportRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        JButton export = Buttons.secondary("Xuất file PIN/PUK (.txt)", "file-export");
        export.addActionListener(e -> exportSecrets());
        exportRow.add(export);
        revealPanel.add(exportRow);
        revealPanel.add(Box.createVerticalStrut(6));
        JLabel note = new JLabel(Html.wrap("File xuất ra chứa PIN/PUK dạng chữ rõ: chỉ giao cho người có thẩm quyền, cất nơi an toàn "
                + "và xóa sau khi dùng. Hệ thống ghi audit việc xuất file (không ghi giá trị).", 410));
        note.setFont(Theme.FONT_SMALL);
        note.setForeground(Theme.TEXT_SECONDARY);
        note.setAlignmentX(Component.LEFT_ALIGNMENT);
        revealPanel.add(note);
        p.add(revealPanel);
    }

    /** Rút gọn thông báo của PinPolicy cho vừa chiều rộng ô nhập. */
    private static String brief(String m) {
        return m == null ? null : m.replace(": không dùng dãy số lặp hoặc liên tiếp.", " (dãy lặp/liên tiếp)");
    }

    /** Pha 1 -> tạo PIN/PUK (ngẫu nhiên hoặc tự nhập đã kiểm tra) rồi chuyển sang pha hiển thị. */
    private void doPrepareSecrets() {
        char[] cp = null, cu = null;
        if (rbCustom != null && rbCustom.isSelected()) {
            char[] a = secPin.getPassword(), b = secPinConfirm.getPassword();
            char[] c = secPuk.getPassword(), d = secPukConfirm.getPassword();
            secPinField.clearError(); secPinConfirmField.clearError(); secPukField.clearError(); secPukConfirmField.clearError();
            boolean bad = false;
            try {
                try { PinPolicy.validate(a); } catch (AppException e) { secPinField.setError(brief(e.getMessage())); bad = true; }
                if (!bad && !Arrays.equals(a, b)) { secPinConfirmField.setError("PIN nhập lại không khớp"); bad = true; }
                boolean pukBad = false;
                try { PinPolicy.validatePuk(c); } catch (AppException e) { secPukField.setError(brief(e.getMessage())); pukBad = true; }
                if (!pukBad && !Arrays.equals(c, d)) { secPukConfirmField.setError("PUK nhập lại không khớp"); pukBad = true; }
                bad |= pukBad;
                if (!bad && Arrays.equals(a, c)) { secPukField.setError("PUK phải khác PIN"); bad = true; }
            } finally {
                Arrays.fill(b, '\0'); Arrays.fill(d, '\0');
                if (bad) { Arrays.fill(a, '\0'); Arrays.fill(c, '\0'); }
            }
            if (bad) return;
            secPin.setText(""); secPinConfirm.setText(""); secPuk.setText(""); secPukConfirm.setText("");
            cp = a; cu = c;
        }
        final char[] fp = cp, fu = cu;
        runStep(4, "Đang tạo PIN ban đầu và PUK…", () -> {
            try {
                return session.prepareInitialSecrets(fp, fu);
            } finally {
                if (fp != null) Arrays.fill(fp, '\0');
                if (fu != null) Arrays.fill(fu, '\0');
            }
        }, res -> {
            InitialSecrets sec = (InitialSecrets) res;
            try {
                stepper.setStatus(4, IssueStepper.Status.PENDING);   // chờ nhân viên ghi lại
                busy = false;
                showSecrets(sec.pin().clone(), sec.puk().clone());
            } finally {
                sec.wipe();
            }
            note("• Bước 5: PIN/PUK đã hiển thị một lần");
        });
    }

    /** Ghi PIN/PUK ra file văn bản (UTF-8) do nhân viên chọn; ghi audit sự kiện (không kèm giá trị). */
    private void exportSecrets() {
        if (secretBox == null || secretBox.isWiped()) return;
        String number = previewMode ? previewCard : (session == null ? null : session.cardNumber());
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("Xuất PIN/PUK ra file");
        fc.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("Tệp văn bản (*.txt)", "txt"));
        fc.setSelectedFile(new java.io.File("PIN-PUK_" + (number == null ? "the" : number) + ".txt"));
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        java.io.File f = fc.getSelectedFile();
        if (!f.getName().toLowerCase().endsWith(".txt")) f = new java.io.File(f.getParentFile(), f.getName() + ".txt");
        if (f.exists() && !Dialogs.confirm(this, "Ghi đè file", "File \"" + f.getName() + "\" đã tồn tại. Ghi đè?", true, "Ghi đè", "Hủy")) return;
        char[] pin = secretBox.pinCopy(), puk = secretBox.pukCopy();
        if (pin == null || puk == null) return;
        String nl = System.lineSeparator();
        try (java.io.BufferedWriter w = java.nio.file.Files.newBufferedWriter(f.toPath(), java.nio.charset.StandardCharsets.UTF_8)) {
            w.write('﻿');   // BOM để Notepad đời cũ đọc đúng tiếng Việt
            w.write("SMART RESIDENT CARD - PIN/PUK BAN ĐẦU" + nl);
            w.write("==================================" + nl);
            w.write("Số thẻ     : " + (number == null ? "—" : number) + nl);
            w.write("Cư dân     : " + (residentLabel == null ? "—" : residentLabel) + nl);
            w.write("Thời điểm  : " + java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")) + nl);
            w.write(nl);
            w.write("PIN ban đầu: "); w.write(pin); w.write(nl);
            w.write("PUK        : "); w.write(puk); w.write(nl);
            w.write(nl);
            w.write("LƯU Ý: PIN ban đầu chỉ dùng một lần, cư dân phải đặt PIN mới khi nhận thẻ (bước 8)." + nl);
            w.write("PUK dùng để mở khóa PIN - giao cho Ban quản lý giữ. File chứa thông tin mật dạng chữ rõ:" + nl);
            w.write("cất nơi an toàn và xóa file ngay sau khi đã lưu vào nơi bảo mật." + nl);
        } catch (java.io.IOException | RuntimeException e) {
            Dialogs.error(this, new AppException(com.smartresident.error.ErrorCode.INTERNAL_ERROR, "Không ghi được file: " + e.getMessage()));
            return;
        } finally {
            Arrays.fill(pin, '\0');
            Arrays.fill(puk, '\0');
        }
        Toaster.success(this, "Đã xuất file " + f.getName());
        if (!previewMode && session != null) {
            Async.runVoid(() -> session.auditSecretsExported(), () -> { }, e -> { /* audit lỗi không chặn người dùng */ });
        }
    }

    /** Hiển thị PIN/PUK (bản sao) trong khung nổi bật; mảng truyền vào bị xóa ngay. */
    private void showSecrets(char[] pin, char[] puk) {
        try {
            secretBox = new IssueSecretBox(pin, puk);
        } finally {
            Arrays.fill(pin, '\0');
            Arrays.fill(puk, '\0');
        }
        if (choicePanel != null) choicePanel.setVisible(false);
        if (revealPanel != null) revealPanel.setVisible(true);
        setRunning(null);
        updateButtons();
        JComponent holder = findHolder(bodyHolder);
        if (holder != null) {
            holder.removeAll();
            holder.add(secretBox, BorderLayout.CENTER);
            holder.revalidate();
            holder.repaint();
        }
        bodyHolder.revalidate();
        bodyHolder.repaint();
        pack();
    }

    private static JComponent findHolder(Container c) {
        for (Component ch : c.getComponents()) {
            if (ch instanceof JComponent jc) {
                if (Boolean.TRUE.equals(jc.getClientProperty("src.secretHolder"))) return jc;
                if (ch instanceof Container cc) {
                    JComponent r = findHolder(cc);
                    if (r != null) return r;
                }
            }
        }
        return null;
    }

    // ---- bước 8
    private void buildPinInput(JPanel p) {
        banner(p, Theme.Tone.INFO, "Mời CƯ DÂN tự đặt PIN mới (nhân viên không được biết PIN này). PIN gồm 6–8 chữ số, "
                + "không dùng dãy lặp hoặc liên tiếp (111111, 123456).");
        pinNew = new JPasswordField();
        pinConfirm = new JPasswordField();
        for (JPasswordField f : new JPasswordField[]{pinNew, pinConfirm}) {
            f.putClientProperty("JPasswordField.showRevealButton", false);
            f.putClientProperty("JTextField.placeholderText", "6–8 chữ số");
            f.setPreferredSize(new Dimension(260, Theme.CONTROL_HEIGHT));
        }
        pinNewField = new FormField("PIN mới", pinNew);
        pinConfirmField = new FormField("Nhập lại PIN mới", pinConfirm);
        for (FormField f : new FormField[]{pinNewField, pinConfirmField}) {
            f.setAlignmentX(Component.LEFT_ALIGNMENT);
            f.setMaximumSize(new Dimension(320, 100));
            p.add(f);
            p.add(Box.createVerticalStrut(10));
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
        p.add(Box.createVerticalStrut(14));
        IssueResult r = result;
        if (r == null) return;
        resultRow(p, "Số thẻ", r.cardNumber(), false);
        resultRow(p, "Cư dân", r.residentName() + " (" + r.residentCode() + ")", false);
        resultRow(p, "key_id", (r.keyLabel() == null ? "" : r.keyLabel() + "  •  ") + CardUi.shortId(r.keyId()) + "…", false);
        resultRow(p, "Fingerprint SHA-256 (public key)", r.fingerprint(), true);
        resultRow(p, "Kích hoạt lúc", CardUi.dateTime(r.activatedAt()), false);
        JLabel note = new JLabel(Html.wrap("Hãy hướng dẫn cư dân ghi nhớ PIN vừa đặt. Có thể dùng màn \"Xác thực thẻ\" để kiểm tra thẻ.", 410));
        note.setFont(Theme.FONT_SMALL);
        note.setForeground(Theme.TEXT_SECONDARY);
        note.setAlignmentX(Component.LEFT_ALIGNMENT);
        note.setBorder(BorderFactory.createEmptyBorder(12, 0, 0, 0));
        p.add(note);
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
        String text = closeOnly ? "Đóng" : failedAt >= 0 ? "Thử lại" : cur == 4 ? (secretBox == null ? "Tạo PIN/PUK" : "Đã ghi lại") : "Tiếp tục";
        btnNext.setText(text);
        boolean ok = !busy;
        if (!closeOnly && cur == 0 && failedAt < 0) ok = ok && resList != null && resList.getSelectedValue() != null;
        btnNext.setEnabled(ok);
        for (JButton b : simButtons) b.setEnabled(!busy);
        if (resSearch != null && cur == 0) { resSearch.setEnabled(!busy); resList.setEnabled(!busy); }
        if (pinNew != null && cur == 7) { pinNew.setEnabled(!busy); pinConfirm.setEnabled(!busy); }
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
            else if (f == 4) { if (secretBox == null) doPrepareSecrets(); else acknowledgeSecrets(); }
            else if (f == 7) doChangePin();
            else runChain(f);
            return;
        }
        switch (cur) {
            case 0 -> doBegin();
            case 1 -> runChain(1);
            case 4 -> { if (secretBox == null) doPrepareSecrets(); else acknowledgeSecrets(); }
            case 7 -> doChangePin();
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
                renderStep(4);   // dừng: nhân viên chọn sinh ngẫu nhiên hoặc tự nhập PIN/PUK
            });
            case 5 -> runStep(5, running(5), () -> { session.generateKey(); return null; }, res -> {
                note("✓ Bước 6: Chip đã sinh cặp khóa ECDSA P-256");
                runChain(6);
            });
            case 6 -> runStep(6, running(6), () -> session.registerPublicKey(), res -> {
                PublicKeyInfo k = (PublicKeyInfo) res;
                note("✓ Bước 7: Đã đăng ký public key " + k.keyLabel());
                busy = false;
                renderStep(7);   // dừng: cư dân nhập PIN mới
            });
            case 8 -> runStep(8, running(8), () -> { session.verifyKeyOwnership(); return null; }, res -> {
                note("✓ Bước 9: Chữ ký challenge hợp lệ");
                runChain(9);
            });
            case 9 -> runStep(9, running(9), () -> session.activate(), res -> finishSuccess((IssueResult) res));
            default -> { }
        }
    }

    private void doChangePin() {
        char[] a = pinNew.getPassword(), b = pinConfirm.getPassword();
        pinNewField.clearError();
        pinConfirmField.clearError();
        try {
            try {
                PinPolicy.validate(a);
            } catch (AppException e) {
                pinNewField.setError(e.getMessage());
                return;
            }
            if (!Arrays.equals(a, b)) {
                pinConfirmField.setError("PIN nhập lại không khớp");
                return;
            }
        } finally {
            if (pinNewField.hasError() || pinConfirmField.hasError()) { Arrays.fill(a, '\0'); Arrays.fill(b, '\0'); }
        }
        pinNew.setText("");
        pinConfirm.setText("");
        final char[] pa = a, pb = b;
        runStep(7, "Đang đặt PIN mới trên thẻ…", () -> {
            try {
                session.changeInitialPin(pa);
            } finally {
                Arrays.fill(pa, '\0');
                Arrays.fill(pb, '\0');
            }
            return null;
        }, res -> {
            note("✓ Bước 8: Cư dân đã đặt PIN mới");
            runChain(8);
        });
    }

    private void acknowledgeSecrets() {
        if (secretBox != null) { secretBox.wipe(); secretBox = null; }
        stepper.setStatus(4, IssueStepper.Status.DONE);
        note("✓ Bước 5: Đã ghi lại PIN/PUK (đã xóa khỏi màn hình)");
        runChain(5);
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
            showError(e.userMessage());
        }
        updateButtons();
    }

    private void finishSuccess(IssueResult r) {
        result = r;
        done = true;
        busy = false;
        for (int i = 0; i < 10; i++) stepper.setStatus(i, IssueStepper.Status.DONE);
        note("✓ Bước 10: Thẻ " + r.cardNumber() + " đã ACTIVE");
        renderStep(RESULT);
        syncPhotoAfterIssue();
        try { onSuccess.accept(r); } catch (RuntimeException ignored) { /* callback của màn hình không được làm hỏng wizard */ }
    }

    /**
     * Thẻ vừa cấp xong (PIN chủ thẻ vừa đặt, phiên PIN còn hiệu lực): nếu cư dân đã có ảnh trong CSDL thì ghi luôn lên thẻ.
     * Best-effort — thất bại không ảnh hưởng việc cấp thẻ; nhân viên có thể ghi lại ở chi tiết cư dân.
     */
    private void syncPhotoAfterIssue() {
        if (previewMode || session == null) return;
        final java.util.UUID rid = session.residentId();
        final com.smartresident.photo.CardPhotoService cps = new com.smartresident.photo.CardPhotoService();
        Async.run(() -> {
            com.smartresident.photo.ResidentPhoto.Meta m = new com.smartresident.photo.ResidentPhotoService().meta(rid);
            return m == null ? null : cps.syncToCard(rid, null);
        }, res -> {
            if (res != null) {
                note("✓ Đã ghi ảnh chân dung lên thẻ (" + res.photoBytes() + " byte)");
                Toaster.success(this, "Đã ghi ảnh chân dung lên thẻ");
            }
        }, e -> Toaster.warn(this, "Thẻ đã cấp nhưng chưa ghi được ảnh: " + e.getMessage()
                + " Có thể ghi lại ở chi tiết cư dân (\"Ghi ảnh lên thẻ\")."));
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
        if (pinNew != null) { pinNew.setText(""); pinConfirm.setText(""); }
        if (!previewMode) CardManager.get().removeListener(cardListener);
        super.dispose();
    }
}
