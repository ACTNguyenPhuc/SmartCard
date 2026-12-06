package com.smartresident.ui.screens;

import com.smartresident.admin.AuditFilter;
import com.smartresident.admin.AuditQueryService;
import com.smartresident.admin.ConfigService;
import com.smartresident.admin.ConfigService.Setting;
import com.smartresident.admin.UserService;
import com.smartresident.card.CardManager;
import com.smartresident.db.Db;
import com.smartresident.error.AppException;
import com.smartresident.ui.components.Banner;
import com.smartresident.ui.components.Buttons;
import com.smartresident.ui.components.Dialogs;
import com.smartresident.ui.components.FormField;
import com.smartresident.ui.components.Panels;
import com.smartresident.ui.components.ReaderChip;
import com.smartresident.ui.components.StateView;
import com.smartresident.ui.components.Toaster;
import com.smartresident.ui.login.DbConfigDialog;
import com.smartresident.ui.shell.ScreenPanel;
import com.smartresident.ui.shell.StatusBar;
import com.smartresident.ui.theme.Theme;
import com.smartresident.ui.util.Async;

import javax.swing.*;
import java.awt.*;
import java.net.InetAddress;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * UI-15 — Cấu hình hệ thống. Form dựng ĐỘNG từ {@link ConfigService#list()} (bảng app_setting), nhóm theo thẻ/tab giống Figma
 * (Cơ sở dữ liệu / Đầu đọc / Applet &amp; bảo mật / Chính sách). Kiểu và khoảng giá trị do {@link ConfigService#set} kiểm; lỗi hiện cạnh trường.
 * Mật khẩu DB không bao giờ được hiển thị. Audit CONFIG_CHANGED do service ghi.
 */
public class SettingsScreen extends ScreenPanel {
    private static final Pattern AID = Pattern.compile("(?i)[0-9a-f]{10,32}");

    private enum Kind { TEXT, BOOL, ENUM }

    /** Mô tả trình bày của một khóa đã biết. */
    private record Meta(String tab, String card, String label, Kind kind, String[] options, boolean readOnly, String hint) {}

    private static final Map<String, Meta> META = new LinkedHashMap<>();
    private static final String T_READER = "Đầu đọc", T_APPLET = "Applet & bảo mật", T_POLICY = "Chính sách";
    static {
        m("card.apdu_timeout_ms", T_READER, "Đầu đọc & APDU", "Timeout mỗi lệnh APDU (ms)", Kind.TEXT, null, false, null);
        m("card.aid", T_APPLET, "Applet", "AID applet (hex)", Kind.TEXT, null, false, "5–16 byte dạng hex, khớp docs/APDU_SPEC.md");
        m("card.algorithm_profile", T_APPLET, "Applet", "Profile thuật toán chữ ký", Kind.TEXT, null, true,
                "Chỉ đọc • cố định theo APDU_SPEC; đổi cần kiểm thử capability của thẻ");
        m("auth.max_failed", T_APPLET, "Tài khoản đăng nhập", "Số lần đăng nhập sai tối đa", Kind.TEXT, null, false, null);
        m("auth.lock_minutes", T_APPLET, "Tài khoản đăng nhập", "Thời gian khóa tự động (phút)", Kind.TEXT, null, false, null);
        m("auth.idle_lock_minutes", T_APPLET, "Tài khoản đăng nhập", "Tự khóa sau không hoạt động (phút)", Kind.TEXT, null, false, "0 = tắt");
        m("card.pin_min_len", T_POLICY, "Chính sách PIN & challenge", "Độ dài PIN tối thiểu", Kind.TEXT, null, false, null);
        m("card.pin_max_len", T_POLICY, "Chính sách PIN & challenge", "Độ dài PIN tối đa", Kind.TEXT, null, false, null);
        m("card.pin_retry_limit", T_POLICY, "Chính sách PIN & challenge", "Số lần nhập PIN sai tối đa", Kind.TEXT, null, false, "Bộ đếm nằm trên thẻ");
        m("card.puk_retry_limit", T_POLICY, "Chính sách PIN & challenge", "Số lần nhập PUK sai tối đa", Kind.TEXT, null, false, null);
        m("card.challenge_ttl_seconds", T_POLICY, "Chính sách PIN & challenge", "Hạn challenge (giây)", Kind.TEXT, null, false, "Mỗi challenge chỉ dùng một lần");
        m("card.authenticated_ttl_seconds", T_POLICY, "Chính sách PIN & challenge", "Hiệu lực CARD_AUTHENTICATED (giây)", Kind.TEXT, null, false, null);
        m("booking.requires_pin", T_POLICY, "Booking", "Yêu cầu xác thực thẻ/PIN khi đặt chỗ", Kind.BOOL, null, false, null);
        m("booking.default_status", T_POLICY, "Booking", "Trạng thái booking mới", Kind.ENUM, new String[]{"PENDING", "CONFIRMED"}, false, null);
        m("booking.checkin_early_minutes", T_POLICY, "Booking", "Cho phép check-in sớm (phút)", Kind.TEXT, null, false, null);
        m("wallet.currency", T_POLICY, "Ví & thanh toán", "Tiền tệ mặc định", Kind.TEXT, null, false, null);
        m("wallet.max_topup_amount", T_POLICY, "Ví & thanh toán", "Hạn mức nạp tối đa mỗi giao dịch", Kind.TEXT, null, false, null);
        m("wallet.payment_requires_signature", T_POLICY, "Ví & thanh toán", "Thanh toán bắt buộc chữ ký số của thẻ", Kind.BOOL, null, false, null);
        m("parcel.duplicate_tracking_policy", T_POLICY, "Bưu phẩm", "Mã vận đơn trùng", Kind.ENUM, new String[]{"WARN", "REJECT"}, false, null);
        m("parcel.handover_requires_signature", T_POLICY, "Bưu phẩm", "Bàn giao yêu cầu chữ ký số", Kind.BOOL, null, false, null);
        m("report.max_range_days", T_POLICY, "Báo cáo", "Khoảng thời gian tối đa của báo cáo (ngày)", Kind.TEXT, null, false, null);
    }

    private static void m(String key, String tab, String card, String label, Kind k, String[] opts, boolean ro, String hint) {
        META.put(key, new Meta(tab, card, label, k, opts, ro, hint));
    }

    /** Một trường cấu hình trên form. */
    private final class Field {
        final String key;
        final Kind kind;
        final boolean readOnly;
        final JComponent control;
        final FormField form;
        final CardBox card;
        String original;

        Field(Setting s, Meta meta, CardBox card) {
            this.key = s.key();
            this.kind = meta.kind();
            this.readOnly = meta.readOnly();
            this.card = card;
            this.original = s.value() == null ? "" : s.value();
            switch (kind) {
                case BOOL -> {
                    JCheckBox cb = new JCheckBox("Bật");
                    cb.setOpaque(false);
                    cb.setSelected("true".equalsIgnoreCase(original));
                    cb.addActionListener(e -> card.refresh());
                    control = cb;
                }
                case ENUM -> {
                    JComboBox<String> c = new JComboBox<>(meta.options());
                    c.setSelectedItem(original.toUpperCase());
                    c.addActionListener(e -> card.refresh());
                    control = c;
                }
                default -> {
                    JTextField t = new JTextField(original);
                    t.setEditable(!readOnly);
                    t.setEnabled(!readOnly);
                    t.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
                        public void insertUpdate(javax.swing.event.DocumentEvent e) { card.refresh(); }
                        public void removeUpdate(javax.swing.event.DocumentEvent e) { card.refresh(); }
                        public void changedUpdate(javax.swing.event.DocumentEvent e) { card.refresh(); }
                    });
                    control = t;
                }
            }
            control.setPreferredSize(new Dimension(220, Theme.CONTROL_HEIGHT));
            form = new FormField(meta.label(), control);
            String hint = meta.hint() != null ? meta.hint() : s.description();
            if (hint != null && !hint.isBlank()) form.setHelper(hint);
            control.setToolTipText(s.key() + (s.description() == null ? "" : " — " + s.description()));
        }

        String value() {
            return switch (kind) {
                case BOOL -> ((JCheckBox) control).isSelected() ? "true" : "false";
                case ENUM -> String.valueOf(((JComboBox<?>) control).getSelectedItem());
                default -> ((JTextField) control).getText().trim();
            };
        }

        void setValue(String v) {
            original = v == null ? "" : v;
            switch (kind) {
                case BOOL -> ((JCheckBox) control).setSelected("true".equalsIgnoreCase(original));
                case ENUM -> ((JComboBox<?>) control).setSelectedItem(original.toUpperCase());
                default -> ((JTextField) control).setText(original);
            }
        }

        boolean dirty() { return !readOnly && !value().equals(original); }
    }

    /** Thẻ (card) gồm tiêu đề, nút Lưu nhóm và lưới trường. */
    private final class CardBox extends JPanel {
        final String title;
        final List<Field> fields = new ArrayList<>();
        final JLabel dirtyLabel = Theme.label("• Có thay đổi chưa lưu", Theme.FONT_SMALL, Theme.WARNING);
        final JButton save = Buttons.primary("Lưu nhóm");
        final JPanel grid = new JPanel(new GridLayout(0, 2, 24, 10));

        CardBox(String title) {
            super(new BorderLayout(0, 12));
            this.title = title;
            setOpaque(false);
            JPanel card = Panels.card(new BorderLayout(0, 12));
            JPanel head = new JPanel(new BorderLayout(12, 0));
            head.setOpaque(false);
            head.add(Panels.section(title), BorderLayout.WEST);
            JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 0));
            right.setOpaque(false);
            dirtyLabel.setVisible(false);
            right.add(dirtyLabel);
            right.add(save);
            head.add(right, BorderLayout.EAST);
            save.setEnabled(false);
            save.addActionListener(e -> saveFields(fields.stream().filter(Field::dirty).toList()));
            grid.setOpaque(false);
            card.add(head, BorderLayout.NORTH);
            card.add(grid, BorderLayout.CENTER);
            add(card, BorderLayout.CENTER);
        }

        void add(Field f) {
            fields.add(f);
            grid.add(f.form);
        }

        void refresh() {
            boolean d = fields.stream().anyMatch(Field::dirty);
            dirtyLabel.setVisible(d);
            save.setEnabled(d);
            updateGlobal();
        }
    }

    private final ConfigService svc = new ConfigService();
    private final JTabbedPane tabs = new JTabbedPane();
    private final JPanel formHolder = new JPanel(new BorderLayout());
    private final StateView state = new StateView(formHolder);
    private final List<Field> fields = new ArrayList<>();
    private final List<CardBox> cardBoxes = new ArrayList<>();
    private JButton saveAll, restore;
    private final ReaderChip dbChip = new ReaderChip("DB: …", Theme.Tone.NEUTRAL);
    private final JLabel dbResult = Theme.label(" ", Theme.FONT_BODY, Theme.TEXT_SECONDARY);
    private final JTextField dbUrl = new JTextField(), dbUser = new JTextField();
    private final JComboBox<String> readerCombo = new JComboBox<>();
    private boolean fillingReaders;
    private final JPanel sysInfo = new JPanel(new GridLayout(1, 0, 16, 0));
    private int loadSeq;

    public SettingsScreen() {
        tabs.putClientProperty("JTabbedPane.tabType", "underlined");
        tabs.putClientProperty("JTabbedPane.tabHeight", 40);
        tabs.putClientProperty("JTabbedPane.tabInsets", new Insets(0, 16, 0, 16));
        tabs.putClientProperty("JTabbedPane.tabAreaInsets", new Insets(0, 0, 0, 0));
        tabs.putClientProperty("FlatLaf.style", "underlineColor:" + Theme.hex(Theme.PRIMARY) + ";selectedForeground:" + Theme.hex(Theme.PRIMARY)
                + ";hoverColor:" + Theme.hex(Theme.HOVER_BG) + ";tabSelectionHeight:2");
        tabs.setFont(Theme.FONT_LABEL.deriveFont(Font.PLAIN, 14f));
        tabs.setBackground(Theme.BG);
        formHolder.setOpaque(false);
        formHolder.add(tabs, BorderLayout.CENTER);

        saveAll = Buttons.primary("Lưu tất cả", "floppy-disk");
        saveAll.setEnabled(false);
        saveAll.addActionListener(e -> saveFields(fields.stream().filter(Field::dirty).toList()));
        restore = Buttons.secondary("Khôi phục", "rotate-left");
        restore.addActionListener(e -> { reload(); Toaster.info(this, "Đã nạp lại cấu hình từ cơ sở dữ liệu"); });
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        bar.setOpaque(false);
        bar.add(restore);
        bar.add(saveAll);

        JPanel sysCard = Panels.card(new BorderLayout(0, 8));
        sysCard.add(Panels.section("Thông tin hệ thống"), BorderLayout.NORTH);
        sysInfo.setOpaque(false);
        sysCard.add(sysInfo, BorderLayout.CENTER);

        JPanel south = new JPanel(new BorderLayout(0, 12));
        south.setOpaque(false);
        south.add(bar, BorderLayout.NORTH);
        south.add(sysCard, BorderLayout.CENTER);

        JPanel root = new JPanel(new BorderLayout(0, 12));
        root.setOpaque(false);
        root.add(state, BorderLayout.CENTER);
        root.add(south, BorderLayout.SOUTH);
        add(root, BorderLayout.CENTER);
        showSysInfo(null);
    }

    @Override public String title() { return "Cấu hình"; }

    @Override public void onShow() {
        reload();
        refreshReaders();
        loadSysInfo();
        refreshDb(false);
    }

    // ------------------------------------------------------------------------------------------ nạp

    private void reload() {
        int my = ++loadSeq;
        state.showLoading("Đang tải cấu hình…");
        Async.run(svc::list, list -> { if (my == loadSeq) build(list); },
                e -> { if (my == loadSeq) state.showError(e, this::reload); });
    }

    private void build(List<Setting> list) {
        fields.clear();
        cardBoxes.clear();
        tabs.removeAll();
        Map<String, Map<String, CardBox>> byTab = new LinkedHashMap<>();
        for (String t : new String[]{T_READER, T_APPLET, T_POLICY}) byTab.put(t, new LinkedHashMap<>());
        List<Setting> sorted = new ArrayList<>(list);
        List<String> order = new ArrayList<>(META.keySet());
        sorted.sort(java.util.Comparator.comparingInt(s -> order.contains(s.key()) ? order.indexOf(s.key()) : 999));
        for (Setting s : sorted) {
            Meta meta = META.get(s.key());
            if (meta == null) meta = new Meta(T_POLICY, "Khác (" + (s.category() == null ? "GENERAL" : s.category()) + ")", s.key(),
                    isBool(s.value()) ? Kind.BOOL : Kind.TEXT, null, false, null);
            CardBox box = byTab.get(meta.tab()).computeIfAbsent(meta.card(), t -> { CardBox b = new CardBox(t); cardBoxes.add(b); return b; });
            Field f = new Field(s, meta, box);
            box.add(f);
            fields.add(f);
        }
        tabs.addTab("Cơ sở dữ liệu", tabScroll(List.of(dbCard())));
        for (Map.Entry<String, Map<String, CardBox>> e : byTab.entrySet()) {
            List<JComponent> cs = new ArrayList<>();
            if (e.getKey().equals(T_READER)) cs.add(readerCard(byTab.get(T_READER)));
            for (CardBox b : e.getValue().values()) if (!e.getKey().equals(T_READER)) cs.add(b);
            if (!cs.isEmpty()) tabs.addTab(e.getKey(), tabScroll(cs));
        }
        updateGlobal();
        state.showContent();
    }

    private static boolean isBool(String v) { return "true".equalsIgnoreCase(v) || "false".equalsIgnoreCase(v); }

    private JComponent tabScroll(List<? extends JComponent> cards) {
        JPanel col = new JPanel();
        col.setOpaque(false);
        col.setLayout(new BoxLayout(col, BoxLayout.Y_AXIS));
        col.setBorder(BorderFactory.createEmptyBorder(16, 0, 8, 0));
        for (JComponent c : cards) {
            c.setAlignmentX(Component.LEFT_ALIGNMENT);
            col.add(c);
            col.add(Box.createVerticalStrut(16));
        }
        JPanel wrap = new TrackWidth(new BorderLayout());
        wrap.setOpaque(false);
        wrap.add(col, BorderLayout.NORTH);
        JScrollPane sp = new JScrollPane(wrap, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        sp.setBorder(BorderFactory.createEmptyBorder());
        sp.setOpaque(false);
        sp.getViewport().setOpaque(false);
        sp.getVerticalScrollBar().setUnitIncrement(16);
        sp.setPreferredSize(new Dimension(600, 330));
        return sp;
    }

    private void updateGlobal() {
        if (saveAll != null) saveAll.setEnabled(fields.stream().anyMatch(Field::dirty));
    }

    // ------------------------------------------------------------------------------------------ thẻ đặc biệt: DB, Reader

    private JComponent dbCard() {
        JPanel card = Panels.card(new BorderLayout(0, 12));
        JPanel head = new JPanel(new BorderLayout());
        head.setOpaque(false);
        head.add(Panels.section("Kết nối PostgreSQL"), BorderLayout.WEST);
        JPanel chipWrap = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        chipWrap.setOpaque(false);
        chipWrap.add(dbChip);
        head.add(chipWrap, BorderLayout.EAST);
        card.add(head, BorderLayout.NORTH);

        dbUrl.setEditable(false);
        dbUser.setEditable(false);
        JTextField pw = new JTextField("••••••••  (không hiển thị)");
        pw.setEditable(false);
        pw.setEnabled(false);
        JPanel grid = new JPanel(new GridLayout(0, 2, 24, 10));
        grid.setOpaque(false);
        dbUrl.setPreferredSize(new Dimension(220, Theme.CONTROL_HEIGHT));
        grid.add(new FormField("JDBC URL", dbUrl));
        grid.add(new FormField("Tên đăng nhập DB", dbUser));
        grid.add(new FormField("Mật khẩu DB", pw));
        grid.add(new JPanel() {{ setOpaque(false); }});
        JPanel body = new JPanel(new BorderLayout(0, 8));
        body.setOpaque(false);
        body.add(grid, BorderLayout.CENTER);

        JButton cfg = Buttons.secondary("Cấu hình kết nối…", "gear");
        cfg.addActionListener(e -> {
            if (new DbConfigDialog(this).showDialog()) {
                Toaster.success(this, "Đã lưu cấu hình kết nối");
                refreshDb(true);
            }
        });
        JButton test = Buttons.secondary("Thử kết nối", "plug");
        test.addActionListener(e -> refreshDb(true));
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        actions.setOpaque(false);
        actions.add(cfg);
        actions.add(test);
        actions.add(dbResult);
        body.add(actions, BorderLayout.SOUTH);
        card.add(body, BorderLayout.CENTER);
        return card;
    }

    private static String maskUrl(String url) { return url == null ? "" : url.replaceAll("(?i)(password=)[^&;]*", "$1***"); }

    private void refreshDb(boolean toast) {
        dbUrl.setText(maskUrl(Db.config().url()));
        dbUser.setText(Db.config().user());
        dbChip.setStatus(Theme.Tone.NEUTRAL, "DB: …");
        long t0 = System.nanoTime();
        Async.run(() -> {
            try (Connection c = Db.open()) {
                return c.getMetaData().getDatabaseProductName() + " " + c.getMetaData().getDatabaseProductVersion().split(" ")[0]
                        + "|" + (System.nanoTime() - t0) / 1_000_000;
            }
        }, r -> {
            String[] p = r.split("\\|");
            dbChip.setStatus(Theme.Tone.SUCCESS, "DB: Online");
            dbResult.setForeground(Theme.SUCCESS);
            dbResult.setText("Kết nối thành công • " + p[0] + " • " + p[1] + " ms");
            if (toast) Toaster.success(this, "Kết nối cơ sở dữ liệu thành công");
        }, (AppException e) -> {
            dbChip.setStatus(Theme.Tone.DANGER, "DB: Offline");
            dbResult.setForeground(Theme.DANGER);
            dbResult.setText(e.userMessage());
        });
    }

    private JComponent readerCard(Map<String, CardBox> cards) {
        JPanel card = Panels.card(new BorderLayout(0, 12));
        card.add(Panels.section("Đầu đọc & Applet"), BorderLayout.NORTH);
        JPanel grid = new JPanel(new GridLayout(0, 2, 24, 10));
        grid.setOpaque(false);
        readerCombo.setPreferredSize(new Dimension(220, Theme.CONTROL_HEIGHT));
        readerCombo.addActionListener(e -> {
            if (fillingReaders || readerCombo.getSelectedItem() == null) return;
            String name = readerCombo.getSelectedItem().toString();
            Async.run(() -> { CardManager.get().select(name); return name; }, n -> Toaster.success(this, "Đã chọn đầu đọc: " + n),
                    (AppException ex) -> Dialogs.error(this, ex));
        });
        FormField fr = new FormField("Đầu đọc đang dùng", readerCombo).setHelper("Áp dụng cho phiên làm việc hiện tại (không lưu vào CSDL)");
        grid.add(fr);
        List<CardBox> boxes = new ArrayList<>(cards.values());
        for (CardBox b : boxes) for (Field f : b.fields) { b.grid.remove(f.form); grid.add(f.form); }
        card.add(grid, BorderLayout.CENTER);
        JPanel south = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        south.setOpaque(false);
        JButton rescan = Buttons.secondary("Dò lại đầu đọc", "arrows-rotate");
        rescan.addActionListener(e -> refreshReaders());
        south.add(rescan);
        for (CardBox b : boxes) { b.save.setText("Lưu"); south.add(b.dirtyLabel); south.add(b.save); }
        card.add(south, BorderLayout.SOUTH);
        return card;
    }

    private void refreshReaders() {
        Async.run(() -> {
            CardManager cm = CardManager.get();
            cm.refresh();
            return new Object[]{new ArrayList<>(cm.readers()), cm.selectedReader()};
        }, r -> {
            fillingReaders = true;
            readerCombo.removeAllItems();
            for (Object o : (List<?>) r[0]) readerCombo.addItem(o.toString());
            if (r[1] != null) readerCombo.setSelectedItem(r[1].toString());
            fillingReaders = false;
        }, (AppException e) -> { /* không có đầu đọc: để trống */ });
    }

    // ------------------------------------------------------------------------------------------ lưu

    private void saveFields(List<Field> toSave) {
        if (toSave.isEmpty()) return;
        List<Field> bad = new ArrayList<>();
        for (Field f : toSave) {
            f.form.clearError();
            if (f.key.equals("card.aid") && !AID.matcher(f.value()).matches()) {
                f.form.setError("AID gồm 10–32 ký tự hex");
                bad.add(f);
            }
        }
        if (!bad.isEmpty()) return;
        saveAll.setEnabled(false);
        Async.run(() -> {
            Map<Field, Object> res = new LinkedHashMap<>();
            for (Field f : toSave) {
                try { res.put(f, svc.set(f.key, f.value())); }
                catch (AppException e) { res.put(f, e); }
            }
            return res;
        }, res -> {
            int ok = 0, fail = 0;
            for (Map.Entry<Field, Object> e : res.entrySet()) {
                if (e.getValue() instanceof Setting s) { e.getKey().setValue(s.value()); e.getKey().form.clearError(); ok++; }
                else { e.getKey().form.setError(shorten(((AppException) e.getValue()).getMessage())); fail++; }
            }
            for (CardBox b : cardBoxes) b.refresh();
            if (fail == 0) Toaster.success(this, "Đã lưu " + ok + " cấu hình");
            else Toaster.error(this, "Lưu được " + ok + ", lỗi " + fail + " cấu hình — xem thông báo cạnh trường");
            loadSysInfo();
        }, (AppException e) -> { updateGlobal(); Dialogs.error(this, e); });
    }

    private static String shorten(String m) {
        if (m == null) return "Giá trị không hợp lệ";
        int i = m.indexOf(": ");
        String s = i > 0 && m.startsWith("Giá trị cấu hình") ? m.substring(i + 2) : m;
        return s.length() > 60 ? s.substring(0, 59) + "…" : s;
    }

    // ------------------------------------------------------------------------------------------ thông tin hệ thống

    private void loadSysInfo() {
        Async.run(() -> {
            String pg;
            try (Connection c = Db.open()) { pg = c.getMetaData().getDatabaseProductVersion().split(" ")[0]; }
            int users = new UserService().list(null, null, null, 1, 1).total();
            int audit = new AuditQueryService().search(AuditFilter.none(), 1, 1).total();
            return new String[]{pg, String.valueOf(users), String.valueOf(audit), String.valueOf(svc.list().size())};
        }, this::showSysInfo, (AppException e) -> showSysInfo(null));
    }

    private void showSysInfo(String[] db) {
        sysInfo.removeAll();
        String host;
        try { host = InetAddress.getLocalHost().getHostName(); } catch (Exception e) { host = "localhost"; }
        sysInfo.add(kv("Phiên bản ứng dụng", "Smart Resident Card " + StatusBar.VERSION));
        sysInfo.add(kv("Java", System.getProperty("java.version") + " (" + System.getProperty("java.vendor", "") + ")"));
        sysInfo.add(kv("Hệ điều hành / máy trạm", System.getProperty("os.name") + " • " + host));
        sysInfo.add(kv("PostgreSQL", db == null ? "—" : db[0]));
        sysInfo.add(kv("Tài khoản • Audit • Cấu hình", db == null ? "—" : db[1] + " • " + db[2] + " • " + db[3] + " bản ghi"));
        sysInfo.revalidate();
        sysInfo.repaint();
    }

    private static JComponent kv(String label, String value) {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        JLabel l = Theme.label(label, Theme.FONT_SMALL, Theme.TEXT_SECONDARY);
        JLabel v = Theme.label(value, Theme.FONT_BODY, Theme.TEXT);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        v.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(l);
        p.add(Box.createVerticalStrut(2));
        p.add(v);
        return p;
    }

    // ------------------------------------------------------------------------------------------ chụp ảnh (DemoMain)

    /** Biến thể: {@code db} | {@code reader} | {@code applet} | {@code policy} (chọn tab) | {@code invalid} (nhập sai giá trị rồi Lưu). */
    public Object shotVariant(String v) {
        switch (v) {
            case "db" -> tabs.setSelectedIndex(0);
            case "reader" -> tabs.setSelectedIndex(1);
            case "applet" -> tabs.setSelectedIndex(2);
            case "policy" -> tabs.setSelectedIndex(3);
            case "invalid" -> {
                tabs.setSelectedIndex(2);
                for (Field f : fields) {
                    if (f.key.equals("auth.max_failed")) ((JTextField) f.control).setText("abc");
                    if (f.key.equals("card.pin_min_len")) ((JTextField) f.control).setText("99");
                }
                saveFields(fields.stream().filter(Field::dirty).toList());
            }
            default -> { }
        }
        return null;
    }

    /** Panel bám đúng chiều rộng viewport (chỉ cuộn dọc). */
    private static final class TrackWidth extends JPanel implements Scrollable {
        TrackWidth(LayoutManager lm) { super(lm); setOpaque(false); }
        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle r, int o, int d) { return 16; }
        @Override public int getScrollableBlockIncrement(Rectangle r, int o, int d) { return 64; }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }
}
